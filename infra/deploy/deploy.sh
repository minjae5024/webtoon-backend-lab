#!/usr/bin/env bash
# 서버에 역할별 Compose를 올리고 띄운다. 사용자 PC에서 실행한다.
#
#   infra/deploy/deploy.sh mid | db-primary | db-replica | app | edge
#
# ssh 접속은 terraform output -raw ssh_config로 만든 ~/.ssh/config의 호스트 이름(edge-1, app-1, db-1...)을 쓴다.
# 처음 띄울 때 순서: mid → db-primary → db-replica → setup-replication.sh → app → edge
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
# SERVERS_ENV로 다른 설정 파일을 줄 수 있다 (예: 예행용과 본 가동용을 나눌 때)
ENV_FILE=${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}
[[ -f "$ENV_FILE" ]] || { echo "servers.env가 없다. gen-secrets.sh를 먼저 실행한다" >&2; exit 1; }
set -a; . "$ENV_FILE"; set +a

# 로컬 디렉터리를 서버의 /opt/serial/<role>로 옮기고, 그 역할에 필요한 변수만 .env로 쓴다
push() {
  local host=$1 role=$2; shift 2
  tar -C "$ROOT/infra/compose/$role" -cf - . | ssh "$host" "mkdir -p /opt/serial/$role && tar -C /opt/serial/$role -xf -"
  printf '%s\n' "$@" | ssh "$host" "umask 077 && cat > /opt/serial/$role/.env"
}

up() {
  local host=$1 role=$2
  ssh "$host" "cd /opt/serial/$role && docker compose pull -q && docker compose up -d --remove-orphans"
}

role=${1:?역할을 지정한다: mid | db-primary | db-replica | app | edge}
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
    push db-2 db-replica "DB_ROOT_PASSWORD=$DB_ROOT_PASSWORD" "MYSQL_BUFFER_POOL=$MYSQL_BUFFER_POOL"
    up db-2 db-replica
    ;;
  app)
    # app-1만 worker 역할과 가짜 판별 서버를 맡는다
    index=1
    for _ in $APP_SERVERS; do
      host="app-$index"
      worker=$([[ $index -eq 1 ]] && echo true || echo false)
      # 이미지가 비공개 GHCR에 있으면 읽기 토큰으로 로그인한다. 공개 이미지나 이미 로그인한 서버는 건너뛴다.
      if [[ -n "${GHCR_TOKEN:-}" ]]; then
        echo "$GHCR_TOKEN" | ssh "$host" "docker login ghcr.io -u '$GHCR_USER' --password-stdin > /dev/null"
      fi
      push "$host" app "APP_IMAGE=$APP_IMAGE" "APP_WORKER_ENABLED=$worker" "FAKE_LLM_ENABLED=$worker" \
        "DB_PASSWORD=$DB_PASSWORD" "REDIS_CACHE_PASSWORD=$REDIS_CACHE_PASSWORD" \
        "REDIS_COUNTER_PASSWORD=$REDIS_COUNTER_PASSWORD" "SEARCH_DB_PASSWORD=$SEARCH_DB_PASSWORD" \
        "CACHE_STRATEGY=$CACHE_STRATEGY" "PURCHASE_LOCK=$PURCHASE_LOCK" "VIEW_COUNT_MODE=$VIEW_COUNT_MODE" \
        "MODERATION_BASE_URL=$MODERATION_BASE_URL" "CLOVASTUDIO_API_KEY=$CLOVASTUDIO_API_KEY" \
        "SEARCH_EMBEDDING_PROVIDER=$SEARCH_EMBEDDING_PROVIDER"
      up "$host" app
      index=$((index + 1))
    done
    ;;
  edge)
    upstreams=""
    for ip in $APP_SERVERS; do upstreams+="server $ip:8080 max_fails=3 fail_timeout=5s; "; done
    allow=""
    for cidr in $ADMIN_CIDRS; do allow+="allow $cidr; "; done
    push edge-1 edge "APP_UPSTREAMS=$upstreams" "ADMIN_ALLOW=$allow"
    up edge-1 edge
    ;;
  *)
    echo "모르는 역할: $role" >&2; exit 1
    ;;
esac
echo "$role 배포 완료"
