#!/usr/bin/env bash
# 장애 주입. 사용자 PC에서 실행한다. (docs/design.md 11) edge-1의 실행기가 도는 동안에는 막힌다(runner-guard.sh).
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
#   primary-kill   db-1의 MySQL 원본을 SIGKILL로 죽인다 / 다시 띄운다. 쓰기가 전부 실패한다(실험 D7)
#   app-kill       앱 서버 하나(APP, 기본 2)를 SIGKILL로 죽인다 / 다시 띄운다. APP=1이면 worker가 죽는다
#   counter-kill   집계용 Redis를 SIGKILL로 죽인다(디스크에 쓰지 못한 조회수를 잃는다) / 다시 띄운다
#   counter-aof    집계용 Redis의 AOF 기록을 끈다 / 다시 켠다. counter-kill과 함께 써서 잃는 양을 비교한다
#   slow-app       앱 서버 하나(APP, 기본 3)의 CPU를 CPUS(기본 0.3)개로 묶는다 / 푼다
#   net-delay      서버 하나(TARGET, 기본 db-1)가 내보내는 패킷을 DELAY(기본 100ms)만큼 늦춘다 / 되돌린다
#   net-loss       서버 하나(TARGET, 기본 db-1)가 내보내는 패킷을 LOSS(기본 5%)만큼 버린다 / 되돌린다
#   net-drop       앱 서버들(10.10.1.0/24)에서 TARGET(기본 db-2)의 PORT(기본 3306)로 가는 패킷을 응답 없이 버린다 / 되돌린다.
#                  프로세스가 죽은 것(연결 거부)과 달리 상대가 아무 말도 하지 않는다
#   clock-skew     서버 하나(TARGET, 기본 app-2)의 시계를 SKEW(기본 3)초 앞당긴다 / 되돌린다. 시간 동기화를 멈춘다
#   pause-app      앱 서버 하나(APP, 기본 2)의 컨테이너를 얼린다(docker pause) / 녹인다. GC로 오래 멈춘 상황과 비슷하다
#
# stop은 멈춘 것을 되살리는 데서 끝난다. 앱이 다시 받기 시작할 때까지는 deploy.sh와 같은 healthcheck로 기다린다.
#
# 시각은 results/chaos.log에 남기고, Grafana에 주석(annotation)으로 찍어 그래프에서 주입 구간이 보이게 한다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a
. "$ROOT/infra/deploy/runner-guard.sh"
runner_guard

injection=${1:?주입을 지정한다: cache-redis | counter-redis | consumers | push-delay | llm-delay | llm-fail | replica | primary-kill | app-kill | counter-kill | counter-aof | slow-app | net-delay | net-loss | net-drop | clock-skew | pause-app}
action=${2:?start 또는 stop}
[[ $action == start || $action == stop ]] || { echo "start 또는 stop" >&2; exit 1; }

compose() {  # compose <서버> <역할> <docker compose 인자...>
  local host=$1 role=$2; shift 2
  ssh "$host" "cd /opt/serial/$role && docker compose $*" < /dev/null
}

counter_cli() {  # counter_cli <redis-cli 인자...>: 집계용 Redis. 앱과 같은 주소(10.10.1.31:6380)로 붙는다
  compose mid-1 mid exec -T redis-counter redis-cli -h 10.10.1.31 -p 6380 --no-auth-warning -a "'$REDIS_COUNTER_PASSWORD'" "$@"
}

# 서버의 바깥쪽 네트워크 장치 이름(VPC 안으로 나가는 장치)
NIC='$(ip -o route get 10.10.0.11 | sed -n "s/.* dev \\([^ ]*\\).*/\\1/p")'

# 앱 서버들에서 TARGET의 PORT로 가는 패킷을 버리는 규칙. 컨테이너로 가는 패킷은 주소가 바뀐 뒤
# FORWARD 사슬을 지나므로 Docker가 남겨 둔 DOCKER-USER 사슬에 넣는다
drop_rule() {
  echo "DOCKER-USER -s 10.10.1.0/24 -p tcp --dport ${PORT:-3306} -m comment --comment serial-chaos -j DROP"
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
  # 다시 받을 수 있을 때까지(healthcheck) 기다린다. 바로 뒤에 복제본에 붙는 명령이 실패하지 않게
  replica:stop) compose db-2 db-replica up -d --wait mysql ;;
  primary-kill:start) compose db-1 db-primary kill -s SIGKILL mysql ;;
  primary-kill:stop) compose db-1 db-primary up -d --wait mysql ;;
  app-kill:start) compose "app-${APP:-2}" app kill -s SIGKILL app ;;
  app-kill:stop) compose "app-${APP:-2}" app up -d --wait app ;;
  counter-kill:start) compose mid-1 mid kill -s SIGKILL redis-counter ;;
  counter-kill:stop) compose mid-1 mid up -d --wait redis-counter ;;
  counter-aof:start) counter_cli CONFIG SET appendonly no ;;
  counter-aof:stop) counter_cli CONFIG SET appendonly yes ;;
  # 제한을 지우는 값이 없어(0은 바꾸지 않음으로 본다) 서버의 CPU 수만큼으로 되돌린다
  slow-app:start) ssh "app-${APP:-3}" "docker update --cpus ${CPUS:-0.3} \$(cd /opt/serial/app && docker compose ps -q app)" < /dev/null ;;
  slow-app:stop) ssh "app-${APP:-3}" "docker update --cpus \$(nproc) \$(cd /opt/serial/app && docker compose ps -q app)" < /dev/null ;;
  net-delay:start) ssh "${TARGET:-db-1}" "tc qdisc replace dev $NIC root netem delay ${DELAY:-100ms}" < /dev/null ;;
  net-loss:start) ssh "${TARGET:-db-1}" "tc qdisc replace dev $NIC root netem loss ${LOSS:-5%}" < /dev/null ;;
  net-delay:stop | net-loss:stop) ssh "${TARGET:-db-1}" "tc qdisc del dev $NIC root 2> /dev/null || true" < /dev/null ;;
  net-drop:start) ssh "${TARGET:-db-2}" "iptables -I $(drop_rule)" < /dev/null ;;
  net-drop:stop) ssh "${TARGET:-db-2}" "while iptables -D $(drop_rule) 2> /dev/null; do :; done" < /dev/null ;;
  # 시간 동기화(chrony 또는 systemd-timesyncd)를 멈춰야 바꾼 시각이 되돌아가지 않는다
  clock-skew:start) ssh "${TARGET:-app-2}" "systemctl stop chrony 2> /dev/null; timedatectl set-ntp false 2> /dev/null; date -s '+${SKEW:-3} seconds' > /dev/null && date -u +%T.%N" < /dev/null ;;
  clock-skew:stop) ssh "${TARGET:-app-2}" "date -s '-${SKEW:-3} seconds' > /dev/null; systemctl start chrony 2> /dev/null; timedatectl set-ntp true 2> /dev/null; date -u +%T.%N" < /dev/null ;;
  pause-app:start) compose "app-${APP:-2}" app pause app ;;
  pause-app:stop) compose "app-${APP:-2}" app unpause app ;;
  *) echo "모르는 주입: $injection" >&2; exit 1 ;;
esac

# 대상 서버가 바뀌는 주입은 기록에 서버를 붙인다
case $injection in
  app-kill | pause-app) injection="$injection(app-${APP:-2})" ;;
  slow-app) injection="$injection(app-${APP:-3})" ;;
  net-delay | net-loss) injection="$injection(${TARGET:-db-1})" ;;
  net-drop) injection="$injection(${TARGET:-db-2}:${PORT:-3306})" ;;
  clock-skew) injection="$injection(${TARGET:-app-2})" ;;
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
