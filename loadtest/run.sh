#!/usr/bin/env bash
# 부하 시나리오를 부하 발생기(load-1)에서 실행하고 결과를 results/로 가져온다. 사용자 PC에서 실행한다.
#
#   loadtest/run.sh ids                          # 대상 ID를 복제본에서 뽑는다(시나리오 전에 한 번, 데이터를 다시 넣으면 다시)
#   loadtest/run.sh <시나리오> [이름=값 ...]     # 예: loadtest/run.sh purchase MODE=contention RATE=300
#   loadtest/run.sh start <시나리오> [이름=값 ...]  # load-1에서 떼어 놓고 돌린다. PC를 꺼도 계속 돈다
#   loadtest/run.sh collect <testid>             # start로 띄운 시나리오가 끝나기를 기다려 결과를 가져온다
#   loadtest/run.sh running                      # load-1에서 돌고 있는 시나리오
#   loadtest/run.sh schedule-publish [COUNT=100] [AT=<ISO>] [SPREAD_MIN=0] [PRICE=300]
#                                                # 다음 정각(또는 AT)에 공개할 회차를 등록하고 ids를 다시 뽑는다.
#                                                # SPREAD_MIN=N이면 N분 동안 1분 간격으로 흩어 등록한다
#   loadtest/run.sh verify-purchases             # 구매 측정 뒤 잔액·원장 정합성 점검
#   loadtest/run.sh views-total                  # 원본의 조회수 합계. 조회 시나리오 전후에 재서 반영률을 본다
#   loadtest/run.sh skip-notifications           # 알림 소비가 멈춘 동안 쌓인 공개 이벤트를 건너뛴다(알림 실험 전)
#   loadtest/run.sh stats <testid> [폴더]        # 결과의 구간별 서버 지표를 Prometheus에서 다시 뽑는다(실행기 결과는 results/runner)
#
# edge-1의 실행기(infra/deploy/runner.sh)가 도는 동안에는 running, collect, views-total, verify-purchases만 PC에서 된다.
#
# 결과는 results/<시각>-<시나리오>.json(k6 요약)과 .md(측정 조건, 주요 수치, 구간별 서버 지표, Grafana 구간 링크)다.
# k6 측정값은 edge-1의 Prometheus로도 보내므로 Grafana에서 서버 지표와 같은 시간축으로 본다.
# NOTE=로 서버 사양 등 측정 조건을 한 줄 덧붙인다. 예: NOTE="본 가동, app 3대, db s4-g3"
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a
K6_IMAGE=grafana/k6:2.4.0
REMOTE=/opt/serial/loadtest
RESULTS=$ROOT/loadtest/results
# macOS의 tar(bsdtar)는 확장 속성을 ._파일명으로 함께 묶는다. 서버에 가면 MySQL 초기화 폴더의 ._*.sh가
# 실행되고 nginx 템플릿 폴더의 ._*가 설정으로 렌더링되어 둘 다 뜨지 못한다. GNU tar는 이 변수를 무시한다.
export COPYFILE_DISABLE=1

sync() {
  tar -C "$ROOT/loadtest" --exclude=results --exclude=data --exclude="._*" --exclude=.DS_Store -cf - . \
    | ssh load-1 "mkdir -p $REMOTE/data $REMOTE/results && tar -C $REMOTE -xf -"
}

mysql_on() {  # mysql_on <DB 주소> [mysql 옵션...] < SQL
  local host=$1; shift
  ssh load-1 "docker run --rm -i --network host -e MYSQL_PWD='$DB_PASSWORD' mysql:8.4 mysql -h $host -userial --default-character-set=utf8mb4 $* serial"
}

# k6를 띄우는 docker run 명령. k6_run <testid> <작업 폴더> <스크립트> <docker run 옵션> [이름=값 ...]
k6_run() {
  local testid=$1 dir=$2 script=$3 mode=$4 envs="" kv; shift 4
  for kv in "$@"; do envs+=" -e $(printf '%q' "$kv")"; done
  echo "docker run $mode --network host -u 0 -v $REMOTE:/work -w /work/$dir \
    -e BASE_URL=http://10.10.0.11 \
    -e K6_PROMETHEUS_RW_SERVER_URL=http://10.10.0.11:9090/api/v1/write \
    -e K6_PROMETHEUS_RW_TREND_STATS='p(95),p(99),avg,max' \
    $envs $K6_IMAGE run -o experimental-prometheus-rw --tag testid=$testid \
    --summary-trend-stats='avg,med,p(90),p(95),p(99),max' --summary-export /work/results/$testid.json $script"
}

# 측정 당시의 조건을 남긴다. start와 collect 사이에 servers.env가 바뀌어도 결과에는 시작할 때의 값이 들어간다.
save_meta() {  # save_meta <testid> <시작 epoch> <인자>
  mkdir -p "$RESULTS"
  {
    printf 'started=%q\nargs=%q\n' "$2" "$3"
    for v in APP_SERVERS CACHE_STRATEGY PURCHASE_LOCK VIEW_COUNT_MODE NOTE; do printf '%s=%q\n' "$v" "${!v:-}"; done
    for v in $(compgen -v APP_ENV_ || true); do printf '%s=%q\n' "$v" "${!v}"; done
  } > "$RESULTS/$1.meta"
}

# k6 요약을 가져와 Markdown을 만든다. report <testid> <끝 epoch>
report() {
  local testid=$1 ended=$2 v
  # 지금 servers.env의 실험 설정이 아니라 시작할 때의 값만 남긴다
  for v in $(compgen -v APP_ENV_ || true); do unset "$v"; done
  # shellcheck disable=SC1090
  set -a; . "$RESULTS/$testid.meta"; set +a
  ssh load-1 "cat $REMOTE/results/$testid.json" > "$RESULTS/$testid.json"
  {
    python3 "$ROOT/loadtest/bin/summarize.py" "$RESULTS/$testid.json" "$testid" "$started" "$ended" "$args"
    python3 "$ROOT/loadtest/bin/server_stats.py" "$testid" "$started" "$ended" "$args" || echo "(서버 지표를 가져오지 못했다)"
  } > "$RESULTS/$testid.md"
  cat "$RESULTS/$testid.md"
}

scenarios=$(cd "$ROOT/loadtest/scenarios" && ls *.js | sed 's/\.js$//' | paste -sd'|' -)
command=${1:?"시나리오나 명령을 지정한다: ids | start | collect | running | schedule-publish | verify-purchases | views-total | skip-notifications | $scenarios"}
. "$ROOT/infra/deploy/runner-guard.sh"
case $command in running | collect | views-total | verify-purchases | stats) ;; *) runner_guard ;; esac
case $command in
ids)
  sync
  mysql_on 10.10.1.22 -N -B --raw < "$ROOT/loadtest/bin/fetch-ids.sql" | ssh load-1 "cat > $REMOTE/data/ids.json"
  ssh load-1 "cat $REMOTE/data/ids.json" | python3 -c '
import json, sys
d = json.load(sys.stdin)
print("회원 최대 번호", d["memberMax"], "| 작품", len(d["series"]), "| 무료 회차", len(d["freeEpisodes"] or []),
      "| 유료 회차", len(d["paidEpisodes"] or []), "| 다음 공개", d["upcomingAt"], len(d["upcomingEpisodes"] or []), "개")'
  ;;
schedule-publish)
  # 22:00 말고도 정시 공개를 재현한다(실험 A1). 회차는 원본에 바로 들어가므로 복제가 따라온 뒤 ids를 다시 뽑는다
  shift
  sync
  ssh load-1 "$(k6_run "$(date -u +%Y%m%dT%H%M%SZ)-schedule-publish" tools schedule-publish.js --rm "$@")" < /dev/null
  sleep 3
  "$0" ids
  ;;
verify-purchases)
  mysql_on 10.10.1.21 -t < "$ROOT/loadtest/bin/verify-purchases.sql"
  ;;
views-total)
  # 집계용 Redis의 분 단위 버킷은 분이 끝난 뒤 배치가 반영한다. 시나리오가 끝나고 2분쯤 지나 잰다
  echo "SELECT SUM(view_count) FROM episode_stat" | mysql_on 10.10.1.21 -N -B
  ;;
stats)
  # 실행기가 남긴 결과(.meta)로 구간별 서버 지표를 다시 낸다. 끝난 시각은 Prometheus의 마지막 k6 표본으로 찾는다(0을 넘긴다)
  testid=${2:?testid}
  dir=${3:-$RESULTS/runner}
  [[ -f "$dir/$testid.meta" ]] || dir=$RESULTS
  [[ -f "$dir/$testid.meta" ]] || { echo "측정 조건 파일이 없다: $dir/$testid.meta" >&2; exit 1; }
  # shellcheck disable=SC1090
  . "$dir/$testid.meta"
  python3 "$ROOT/loadtest/bin/server_stats.py" "$testid" "$started" 0 "$args"
  ;;
skip-notifications)
  # 정시 공개 재현(A1)은 시간마다 회차를 공개하고, 알림 소비를 끈 동안 그 공개 이벤트가 Kafka에 쌓인다.
  # 알림 실험(D3, G5, M3, E2) 앞에서 그 적체를 건너뛰어(소비 그룹의 오프셋을 끝으로) 그 실험의 공개분만 재게 한다.
  # 건너뛴 회차의 알림은 만들지 않는다. 소비자가 멈춰 있어야 한다(돌고 있으면 Kafka가 거절한다).
  status=0
  for group in notification-fanout notification-sender; do
    out=$(ssh mid-1 "cd /opt/serial/mid && docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh \
      --bootstrap-server localhost:9092 --group $group --reset-offsets --to-latest --all-topics --execute" < /dev/null 2>&1)
    echo "$out"
    # 도구는 거절해도 0으로 끝난다(소비자가 돌고 있을 때 등)
    grep -q '^Error' <<< "$out" && status=1
  done
  exit $status
  ;;
running)
  ssh load-1 "docker ps --filter name=k6- --format '{{.Names}}  시작 {{.RunningFor}}  {{.Status}}'"
  ;;
start)
  scenario=${2:?시나리오를 지정한다: $scenarios}; shift 2
  [[ -f "$ROOT/loadtest/scenarios/$scenario.js" ]] || { echo "시나리오가 없다: $scenario" >&2; exit 1; }
  testid="$(date -u +%Y%m%dT%H%M%SZ)-$scenario"
  sync
  save_meta "$testid" "$(date -u +%s)" "$*"
  ssh load-1 "$(k6_run "$testid" scenarios "$scenario.js" "-d --name k6-$testid" "$@") > /dev/null" < /dev/null
  echo "시작: $testid"
  echo "결과: $0 collect $testid  (끝날 때까지 기다린다. 중간에 끊겨도 다시 실행하면 된다)"
  ;;
collect)
  testid=${2:?testid를 지정한다. 모르면: $0 running}
  [[ -f "$RESULTS/$testid.meta" ]] || { echo "측정 조건 파일이 없다: $RESULTS/$testid.meta (start를 이 PC에서 실행했는가)" >&2; exit 1; }
  status=$(ssh load-1 "docker wait k6-$testid" < /dev/null)
  ended=$(ssh load-1 "date -d \"\$(docker inspect -f '{{.State.FinishedAt}}' k6-$testid)\" +%s" < /dev/null)
  ssh load-1 "docker logs k6-$testid" > "$RESULTS/$testid.log" 2>&1 < /dev/null || true
  report "$testid" "$ended"
  ssh load-1 "docker rm k6-$testid > /dev/null" < /dev/null
  exit "$status"
  ;;
*)
  scenario=$command; shift
  [[ -f "$ROOT/loadtest/scenarios/$scenario.js" ]] || { echo "시나리오가 없다: $scenario" >&2; exit 1; }
  testid="$(date -u +%Y%m%dT%H%M%SZ)-$scenario"
  sync
  save_meta "$testid" "$(date -u +%s)" "$*"
  # 실패한 검사가 있어도 결과는 가져온다
  ssh load-1 "$(k6_run "$testid" scenarios "$scenario.js" --rm "$@")" < /dev/null || status=$?
  report "$testid" "$(date -u +%s)"
  exit "${status:-0}"
  ;;
esac
