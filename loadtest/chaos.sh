#!/usr/bin/env bash
# 장애 주입. 사용자 PC에서 실행한다. (docs/design.md 11)
#
#   loadtest/chaos.sh <주입> start|stop
#
#   cache-redis    mid-1의 캐시용 Redis를 멈춘다 / 다시 띄운다
#   counter-redis  mid-1의 집계용 Redis를 멈춘다 / 다시 띄운다
#   consumers      app-1의 알림 소비자를 멈춘다(메시지가 Kafka에 쌓인다) / 다시 시작한다
#   push-delay     가짜 푸시 한 번에 LATENCY_MS(기본 2000)씩 걸리게 한다 / 정상으로
#   llm-delay      가짜 LLM 응답에 LATENCY_MS(기본 5000)씩 걸리게 한다 / 정상으로
#   llm-fail       가짜 LLM이 FAILURE_RATE(기본 1) 비율로 503을 돌려준다 / 정상으로
#   replica        db-2의 MySQL 복제본을 멈춘다 / 다시 띄운다
#
# 시각은 results/chaos.log에 남기고, Grafana에 주석(annotation)으로 찍어 그래프에서 주입 구간이 보이게 한다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a

injection=${1:?주입을 지정한다: cache-redis | counter-redis | consumers | push-delay | llm-delay | llm-fail | replica}
action=${2:?start 또는 stop}
[[ $action == start || $action == stop ]] || { echo "start 또는 stop" >&2; exit 1; }

compose() {  # compose <서버> <역할> <docker compose 인자...>
  local host=$1 role=$2; shift 2
  ssh "$host" "cd /opt/serial/$role && docker compose $*" < /dev/null
}

admin() {  # admin <경로와 쿼리>: worker 인스턴스(app-1)의 관리 API
  ssh app-1 "curl -sf -X POST 'http://10.10.1.11:8080$1'" < /dev/null
  echo
}

case "$injection:$action" in
  cache-redis:start) compose mid-1 mid stop redis-cache ;;
  cache-redis:stop) compose mid-1 mid start redis-cache ;;
  counter-redis:start) compose mid-1 mid stop redis-counter ;;
  counter-redis:stop) compose mid-1 mid start redis-counter ;;
  consumers:start) admin "/admin/notifications/consumers?running=false" ;;
  consumers:stop) admin "/admin/notifications/consumers?running=true" ;;
  push-delay:start) admin "/admin/fake-push?latencyMs=${LATENCY_MS:-2000}" ;;
  push-delay:stop) admin "/admin/fake-push" ;;
  llm-delay:start) admin "/admin/fake-llm?latencyMs=${LATENCY_MS:-5000}" ;;
  llm-delay:stop) admin "/admin/fake-llm" ;;
  llm-fail:start) admin "/admin/fake-llm?failureRate=${FAILURE_RATE:-1}" ;;
  llm-fail:stop) admin "/admin/fake-llm" ;;
  replica:start) compose db-2 db-replica stop mysql ;;
  replica:stop) compose db-2 db-replica start mysql ;;
  *) echo "모르는 주입: $injection" >&2; exit 1 ;;
esac

now=$(date -u +%Y-%m-%dT%H:%M:%SZ)
mkdir -p "$ROOT/loadtest/results"
printf '%s\t%s\t%s\n' "$now" "$injection" "$action" >> "$ROOT/loadtest/results/chaos.log"
# Grafana 주석. 실패해도 주입은 이미 끝났으므로 경고만 낸다
note=$(printf '{"time":%s,"tags":["chaos","%s"],"text":"%s %s"}' "$(( $(date +%s) * 1000 ))" "$injection" "$injection" "$action")
# Grafana는 edge-1의 127.0.0.1에만 열려 있다(로컬 예행은 GRAFANA_URL로 바꾼다)
ssh edge-1 "curl -sf -o /dev/null -u 'admin:$GRAFANA_ADMIN_PASSWORD' -H 'Content-Type: application/json' \
  -d '$note' ${GRAFANA_URL:-http://127.0.0.1:3000}/api/annotations" < /dev/null || echo "경고: Grafana 주석을 남기지 못했다" >&2
echo "$now $injection $action"
