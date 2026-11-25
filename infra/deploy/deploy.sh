#!/usr/bin/env bash
# 서버에 역할별 Compose를 올리고 띄운다. 사용자 PC에서 실행한다.
#
#   infra/deploy/deploy.sh mid | db-primary | db-replica | app | edge | agent | kafka-cluster
#
# ssh 접속은 terraform output -raw ssh_config로 만든 ~/.ssh/config의 호스트 이름(edge-1, app-1, db-1...)을 쓴다.
# 처음 띄울 때 순서: mid → db-primary → db-replica → setup-replication.sh → app → load-data.sh → edge → agent
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
# SERVERS_ENV로 다른 설정 파일을 줄 수 있다 (예: 예행용과 본 가동용을 나눌 때)
ENV_FILE=${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}
[[ -f "$ENV_FILE" ]] || { echo "servers.env가 없다. gen-secrets.sh를 먼저 실행한다" >&2; exit 1; }
set -a; . "$ENV_FILE"; set +a
# edge-1의 실행기가 계획을 돌리는 동안에는 PC에서 배포하지 않는다(실행기 자신은 SERIAL_RUNNER=1로 돈다)
. "$ROOT/infra/deploy/runner-guard.sh"
runner_guard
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
# FORCE_RECREATE=true면 설정이 그대로여도 컨테이너를 새로 만든다. 같은 이미지로 배포를 재현할 때 쓴다(실험 E1).
up() {
  local host=$1 role=$2 pull="" force=""
  [[ $role == app ]] && pull="docker compose pull -q app && "
  [[ $role == app && ${FORCE_RECREATE:-false} == true ]] && force="--force-recreate"
  ssh "$host" "cd /opt/serial/$role && ${pull}docker compose up -d --wait --pull missing --remove-orphans $force" < /dev/null
}

# 입구(nginx)에서 앱 서버 하나를 빼거나(down) 다시 넣는다(up). 렌더링된 설정만 고치고 다시 읽으므로 nginx는 멈추지 않는다.
# 다음 deploy.sh edge 때는 템플릿에서 새로 만들어지므로 이 표시는 남지 않는다.
edge_mark() {  # edge_mark <IP> down|up
  local from="server $1:8080 max_fails" to="server $1:8080 down max_fails"
  if [[ $2 == up ]]; then local swap=$from; from=$to; to=$swap; fi
  ssh edge-1 "cd /opt/serial/edge && docker compose exec -T nginx sh -c \"sed -i 's/$from/$to/g' /etc/nginx/conf.d/default.conf && nginx -s reload\"" < /dev/null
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
  if [[ "${KAFKA_CLUSTER:-false}" == true ]]; then printf '%s\n' "kafka-1 10.10.1.51" "kafka-2 10.10.1.52" "kafka-3 10.10.1.53"; fi
}

# Prometheus file_sd 형식의 수집 대상: targets app | node | kafka. 대상이 없으면 빈 목록([])이다
targets() {
  local name ip out=""
  while read -r name ip; do
    if [[ $1 == node ]]; then
      out+=$(printf -- '- targets: ["%s:9100"]\n  labels: { host: %s }' "$ip" "$name")$'\n'
    elif [[ $1 == app && $name == app-* ]]; then
      out+=$(printf -- '- targets: ["%s:8080"]\n  labels: { host: %s }' "$ip" "$name")$'\n'
    elif [[ $1 == kafka && $name == kafka-1 ]]; then
      out+=$(printf -- '- targets: ["%s:9308"]\n  labels: { host: %s }' "$ip" "$name")$'\n'
    fi
  done < <(servers)
  printf '%s' "${out:-[]$'\n'}"
}

role=${1:?역할을 지정한다: mid | db-primary | db-replica | app | edge | agent | kafka-cluster}
case "$role" in
  mid)
    push mid-1 mid "REDIS_CACHE_PASSWORD=$REDIS_CACHE_PASSWORD" "REDIS_COUNTER_PASSWORD=$REDIS_COUNTER_PASSWORD" \
      "REDIS_CACHE_MAXMEMORY=$REDIS_CACHE_MAXMEMORY" "REDIS_COUNTER_MAXMEMORY=$REDIS_COUNTER_MAXMEMORY" \
      "SEARCH_DB_PASSWORD=$SEARCH_DB_PASSWORD" "RABBITMQ_PASSWORD=$RABBITMQ_PASSWORD"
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
    # worker(스케줄 작업, 알림 소비)는 기본으로 app-1만 맡는다. WORKER_SERVERS로 늘린다(실험 M3).
    # 가짜 판별 서버는 app-1에만 띄운다(MODERATION_BASE_URL이 app-1을 가리킨다).
    # DRAIN=true면 서버마다 입구에서 먼저 빼고, 새 컨테이너가 준비되면 다시 넣는다(실험 E1).
    mapfile -t extra < <(app_env)
    [[ ${#extra[@]} -eq 0 ]] || echo "  실험 설정: ${extra[*]}"
    workers=${WORKER_SERVERS:-${APP_SERVERS%% *}}
    index=1
    for ip in $APP_SERVERS; do
      host="app-$index"
      worker=$([[ " $workers " == *" $ip "* ]] && echo true || echo false)
      consume=$([[ $worker == true && ${NOTIFICATION_CONSUME:-true} == true ]] && echo true || echo false)
      # 이미지가 비공개 GHCR에 있으면 읽기 토큰으로 로그인한다. 공개 이미지나 이미 로그인한 서버는 건너뛴다.
      if [[ -n "${GHCR_TOKEN:-}" ]]; then
        echo "$GHCR_TOKEN" | ssh "$host" "docker login ghcr.io -u '$GHCR_USER' --password-stdin > /dev/null"
      fi
      push "$host" app "APP_IMAGE=$APP_IMAGE" "APP_WORKER_ENABLED=$worker" "APP_NOTIFICATION_CONSUME=$consume" \
        "FAKE_LLM_ENABLED=$([[ $index -eq 1 ]] && echo true || echo false)" \
        "DB_PASSWORD=$DB_PASSWORD" "REDIS_CACHE_PASSWORD=$REDIS_CACHE_PASSWORD" \
        "REDIS_COUNTER_PASSWORD=$REDIS_COUNTER_PASSWORD" "SEARCH_DB_PASSWORD=$SEARCH_DB_PASSWORD" \
        "CACHE_STRATEGY=$CACHE_STRATEGY" "PURCHASE_LOCK=$PURCHASE_LOCK" "VIEW_COUNT_MODE=$VIEW_COUNT_MODE" \
        "MODERATION_BASE_URL=$MODERATION_BASE_URL" "CLOVASTUDIO_API_KEY=$CLOVASTUDIO_API_KEY" \
        "SEARCH_EMBEDDING_PROVIDER=$SEARCH_EMBEDDING_PROVIDER" \
        "NOTIFICATION_SEND_BROKER=${NOTIFICATION_SEND_BROKER:-kafka}" "RABBITMQ_PASSWORD=$RABBITMQ_PASSWORD" \
        "DB_PRIMARY_HOST=${DB_PRIMARY_HOST:-10.10.1.21}" "DB_REPLICA_HOST=${DB_REPLICA_HOST:-10.10.1.22}" "${extra[@]}"
      # .env는 Compose 파일 안의 ${...}를 채우고(DB_POOL_SIZE 등), extra.env는 컨테이너 환경 변수로 그대로 들어간다
      printf '%s\n' "${extra[@]}" | ssh "$host" "umask 077 && cat > /opt/serial/app/extra.env"
      if [[ ${DRAIN:-false} == true ]]; then
        edge_mark "$ip" down
        # 이미 받은 요청이 끝날 시간. 앱의 종료 대기(server.shutdown=graceful)와 별개로 입구에서 새 요청을 끊는다
        sleep "${DRAIN_WAIT:-5}"
      fi
      up "$host" app
      [[ ${DRAIN:-false} == true ]] && edge_mark "$ip" up
      echo "  $host ($([[ $worker == true ]] && echo worker || echo api))"
      index=$((index + 1))
    done
    ;;
  edge)
    # PURCHASE_SERVERS를 주면 구매는 그 서버로만, 나머지 요청은 그 밖의 서버로 보낸다(실험 S1)
    upstreams="" purchase=""
    for ip in $APP_SERVERS; do
      line="server $ip:8080 max_fails=3 fail_timeout=5s; "
      if [[ " ${PURCHASE_SERVERS:-} " == *" $ip "* ]]; then purchase+=$line; else upstreams+=$line; fi
    done
    [[ -n $purchase ]] || purchase=$upstreams
    [[ -n $upstreams ]] || upstreams=$purchase
    allow=""
    for cidr in $ADMIN_CIDRS; do allow+="allow $cidr; "; done
    # 실험용 입구 설정(servers.env의 NGINX_*). nginx 변수($...)가 그대로 가도록 .env에 작은따옴표로 쓴다
    lb="" http="" public="" all=""
    [[ ${NGINX_LB:-} == least_conn ]] && lb="least_conn;"
    if [[ -n ${NGINX_MICROCACHE:-} ]]; then
      http+='proxy_cache_path /var/cache/nginx/micro keys_zone=micro:10m max_size=100m inactive=1m use_temp_path=off; '
      public+="proxy_cache micro; proxy_cache_valid 200 $NGINX_MICROCACHE; proxy_cache_lock on; proxy_cache_use_stale updating; "
      public+='proxy_ignore_headers Cache-Control Expires; add_header X-Cache-Status $upstream_cache_status; '
    fi
    # 요청 제한의 키는 입구 전체가 하나여야 한다. 부하 발생기가 한 대라 주소로 나누면 한 사람만 막는 꼴이 되고,
    # $server_name은 이 서버에서 빈 값이라 세지 않는다. 늘 80인 $server_port를 쓴다
    if [[ -n ${NGINX_RATE_LIMIT:-} ]]; then
      http+="limit_req_zone \$server_port zone=global:1m rate=${NGINX_RATE_LIMIT}r/s; limit_req_status 429; "
      all+="limit_req zone=global burst=${NGINX_RATE_BURST:-200} nodelay; "
    fi
    [[ -z "$lb$http$public$all${PURCHASE_SERVERS:-}" ]] || echo "  입구 실험 설정: LB=${NGINX_LB:-} 캐시=${NGINX_MICROCACHE:-} 제한=${NGINX_RATE_LIMIT:-} 구매 서버=${PURCHASE_SERVERS:-}"
    push edge-1 edge "APP_UPSTREAMS=$upstreams" "ADMIN_ALLOW=$allow" "GRAFANA_ADMIN_PASSWORD=$GRAFANA_ADMIN_PASSWORD" \
      "PURCHASE_UPSTREAMS=$purchase" "NGINX_LB_METHOD=$lb" "NGINX_HTTP_EXTRA='$http'" \
      "NGINX_PUBLIC_EXTRA='$public'" "NGINX_ALL_EXTRA='$all'"
    for kind in app node kafka; do
      targets "$kind" | ssh edge-1 "mkdir -p /opt/serial/edge/prometheus/targets && cat > /opt/serial/edge/prometheus/targets/$kind.yml"
    done
    up edge-1 edge
    # prometheus.yml은 파일만 바뀌어 컨테이너가 다시 만들어지지 않는다. 수집 작업(job)을 더했으면 다시 읽게 한다
    ssh edge-1 "curl -sf -X POST http://10.10.0.11:9090/-/reload" < /dev/null
    ;;
  kafka-cluster)
    # 컨트롤러 셋 중 둘이 떠야 어느 브로커든 준비된다. 그래서 셋을 먼저 다 띄우고 나서 기다린다(--wait를 쓰지 않는다)
    for index in 1 2 3; do
      push "kafka-$index" kafka-cluster "NODE_ID=$index" "NODE_IP=10.10.1.5$index" \
        "COMPOSE_PROFILES=$([[ $index == 1 ]] && echo exporter)"
      ssh "kafka-$index" "cd /opt/serial/kafka-cluster && docker compose up -d --pull missing --remove-orphans kafka" < /dev/null
    done
    for index in 1 2 3; do
      ssh "kafka-$index" "cd /opt/serial/kafka-cluster && docker compose up -d --wait" < /dev/null
      echo "  kafka-$index"
    done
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
