#!/usr/bin/env bash
# 서버에 역할별 Compose를 올리고 띄운다. 사용자 PC에서 실행한다.
#
#   infra/deploy/deploy.sh mid | db-primary | db-replica | app | edge | agent
#
# ssh 접속은 terraform output -raw ssh_config로 만든 ~/.ssh/config의 호스트 이름(edge-1, app-1, db-1...)을 쓴다.
# 처음 띄울 때 순서: mid → db-primary → db-replica → setup-replication.sh → app → load-data.sh → edge → agent
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
# SERVERS_ENV로 다른 설정 파일을 줄 수 있다 (예: 예행용과 본 가동용을 나눌 때)
ENV_FILE=${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}
[[ -f "$ENV_FILE" ]] || { echo "servers.env가 없다. gen-secrets.sh를 먼저 실행한다" >&2; exit 1; }
set -a; . "$ENV_FILE"; set +a
# macOS의 tar(bsdtar)는 확장 속성을 ._파일명으로 함께 묶는다. 서버에 가면 MySQL 초기화 폴더의 ._*.sh가
# 실행되고 nginx 템플릿 폴더의 ._*가 설정으로 렌더링되어 둘 다 뜨지 못한다. GNU tar는 이 변수를 무시한다.
export COPYFILE_DISABLE=1

# 로컬 디렉터리를 서버의 /opt/serial/<role>로 옮기고, 그 역할에 필요한 변수만 .env로 쓴다
push() {
  local host=$1 role=$2; shift 2
  tar -C "$ROOT/infra/compose/$role" --exclude="._*" --exclude=.DS_Store -cf - . | ssh "$host" "mkdir -p /opt/serial/$role && tar -C /opt/serial/$role -xf -"
  printf '%s\n' "$@" | ssh "$host" "umask 077 && cat > /opt/serial/$role/.env"
}

# servers.env의 APP_ENV_이름=값을 앱 컨테이너의 이름=값으로 한 줄씩 낸다. 실험에서 바꾸는 설정을 코드 수정 없이 넘긴다.
# (docs/experiment-plan.md, infra/deploy/README.md 4)
app_env() {
  local name
  for name in $(compgen -v APP_ENV_ || true); do printf '%s=%s\n' "${name#APP_ENV_}" "${!name}"; done
}

# 버전을 고정한 이미지는 서버에 없을 때만 받는다. 사설 서버는 NAT Gateway의 IP 하나로 Docker Hub에 가므로
# 배포마다 전부 다시 확인하면 익명 요청 한도에 걸린다. 앱 이미지만 latest라 매번 받는다.
# --wait: healthcheck가 있는 서비스(MySQL, 앱)는 통과할 때까지 기다린다. 다음 단계가 준비되지 않은 서버에
# 붙지 않게 하기 위해서다(2026-11-24 예행에서 db-2를 띄운 직후 복제 연결이 실패했다).
up() {
  local host=$1 role=$2 pull=""
  [[ $role == app ]] && pull="docker compose pull -q app && "
  ssh "$host" "cd /opt/serial/$role && ${pull}docker compose up -d --wait --pull missing --remove-orphans" < /dev/null
}

# 지금 떠 있는 서버를 "이름 IP"로 한 줄씩. 고정 IP는 infra/terraform/servers.tf와 같다.
servers() {
  printf '%s\n' "edge-1 10.10.0.11" "mid-1 10.10.1.31" "db-1 10.10.1.21" "db-2 10.10.1.22"
  local index=1 ip
  for ip in $APP_SERVERS; do
    echo "app-$index $ip"
    index=$((index + 1))
  done
  if [[ "${LOAD_SERVER:-false}" == true ]]; then echo "load-1 10.10.1.41"; fi
}

# Prometheus file_sd 형식의 수집 대상: targets app | node
targets() {
  local name ip
  while read -r name ip; do
    if [[ $1 == node ]]; then
      printf -- '- targets: ["%s:9100"]\n  labels: { host: %s }\n' "$ip" "$name"
    elif [[ $name == app-* ]]; then
      printf -- '- targets: ["%s:8080"]\n  labels: { host: %s }\n' "$ip" "$name"
    fi
  done < <(servers)
}

role=${1:?역할을 지정한다: mid | db-primary | db-replica | app | edge | agent}
case "$role" in
  mid)
    push mid-1 mid "REDIS_CACHE_PASSWORD=$REDIS_CACHE_PASSWORD" "REDIS_COUNTER_PASSWORD=$REDIS_COUNTER_PASSWORD" \
      "REDIS_CACHE_MAXMEMORY=$REDIS_CACHE_MAXMEMORY" "REDIS_COUNTER_MAXMEMORY=$REDIS_COUNTER_MAXMEMORY" \
      "SEARCH_DB_PASSWORD=$SEARCH_DB_PASSWORD"
    up mid-1 mid
    ;;
  db-primary)
    push db-1 db-primary "DB_ROOT_PASSWORD=$DB_ROOT_PASSWORD" "DB_PASSWORD=$DB_PASSWORD" \
      "DB_REPL_PASSWORD=$DB_REPL_PASSWORD" "DB_EXPORTER_PASSWORD=$DB_EXPORTER_PASSWORD" \
      "MYSQL_BUFFER_POOL=$MYSQL_BUFFER_POOL"
    up db-1 db-primary
    ;;
  db-replica)
    push db-2 db-replica "DB_ROOT_PASSWORD=$DB_ROOT_PASSWORD" "DB_EXPORTER_PASSWORD=$DB_EXPORTER_PASSWORD" \
      "MYSQL_BUFFER_POOL=$MYSQL_BUFFER_POOL"
    up db-2 db-replica
    ;;
  app)
    # app-1만 worker 역할과 가짜 판별 서버를 맡는다
    mapfile -t extra < <(app_env)
    [[ ${#extra[@]} -eq 0 ]] || echo "  실험 설정: ${extra[*]}"
    index=1
    for _ in $APP_SERVERS; do
      host="app-$index"
      worker=$([[ $index -eq 1 ]] && echo true || echo false)
      consume=$([[ $worker == true && ${NOTIFICATION_CONSUME:-true} == true ]] && echo true || echo false)
      # 이미지가 비공개 GHCR에 있으면 읽기 토큰으로 로그인한다. 공개 이미지나 이미 로그인한 서버는 건너뛴다.
      if [[ -n "${GHCR_TOKEN:-}" ]]; then
        echo "$GHCR_TOKEN" | ssh "$host" "docker login ghcr.io -u '$GHCR_USER' --password-stdin > /dev/null"
      fi
      push "$host" app "APP_IMAGE=$APP_IMAGE" "APP_WORKER_ENABLED=$worker" "APP_NOTIFICATION_CONSUME=$consume" \
        "FAKE_LLM_ENABLED=$worker" \
        "DB_PASSWORD=$DB_PASSWORD" "REDIS_CACHE_PASSWORD=$REDIS_CACHE_PASSWORD" \
        "REDIS_COUNTER_PASSWORD=$REDIS_COUNTER_PASSWORD" "SEARCH_DB_PASSWORD=$SEARCH_DB_PASSWORD" \
        "CACHE_STRATEGY=$CACHE_STRATEGY" "PURCHASE_LOCK=$PURCHASE_LOCK" "VIEW_COUNT_MODE=$VIEW_COUNT_MODE" \
        "MODERATION_BASE_URL=$MODERATION_BASE_URL" "CLOVASTUDIO_API_KEY=$CLOVASTUDIO_API_KEY" \
        "SEARCH_EMBEDDING_PROVIDER=$SEARCH_EMBEDDING_PROVIDER" "${extra[@]}"
      # .env는 Compose 파일 안의 ${...}를 채우고(DB_POOL_SIZE 등), extra.env는 컨테이너 환경 변수로 그대로 들어간다
      printf '%s\n' "${extra[@]}" | ssh "$host" "umask 077 && cat > /opt/serial/app/extra.env"
      up "$host" app
      index=$((index + 1))
    done
    ;;
  edge)
    upstreams=""
    for ip in $APP_SERVERS; do upstreams+="server $ip:8080 max_fails=3 fail_timeout=5s; "; done
    allow=""
    for cidr in $ADMIN_CIDRS; do allow+="allow $cidr; "; done
    push edge-1 edge "APP_UPSTREAMS=$upstreams" "ADMIN_ALLOW=$allow" "GRAFANA_ADMIN_PASSWORD=$GRAFANA_ADMIN_PASSWORD"
    for kind in app node; do
      targets "$kind" | ssh edge-1 "mkdir -p /opt/serial/edge/prometheus/targets && cat > /opt/serial/edge/prometheus/targets/$kind.yml"
    done
    up edge-1 edge
    ;;
  agent)
    # 서버 지표와 로그 전송은 모든 서버에 띄운다. 서버를 늘리거나 줄인 뒤에는 edge와 함께 다시 실행한다.
    while read -r name _; do
      push "$name" agent "HOST_NAME=$name"
      up "$name" agent
      echo "  $name"
    done < <(servers)
    ;;
  *)
    echo "모르는 역할: $role" >&2; exit 1
    ;;
esac
echo "$role 배포 완료"
