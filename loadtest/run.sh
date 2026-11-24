#!/usr/bin/env bash
# 부하 시나리오를 부하 발생기(load-1)에서 실행하고 결과를 results/로 가져온다. 사용자 PC에서 실행한다.
#
#   loadtest/run.sh ids                          # 대상 ID를 복제본에서 뽑는다(시나리오 전에 한 번, 데이터를 다시 넣으면 다시)
#   loadtest/run.sh <시나리오> [이름=값 ...]     # 예: loadtest/run.sh purchase MODE=contention RATE=300
#   loadtest/run.sh verify-purchases             # 구매 측정 뒤 잔액·원장 정합성 점검
#   loadtest/run.sh views-total                  # 원본의 조회수 합계. 조회 시나리오 전후에 재서 반영률을 본다
#
# 결과는 results/<시각>-<시나리오>.json(k6 요약)과 .md(측정 조건과 주요 수치, Grafana 구간 링크)다.
# k6 측정값은 edge-1의 Prometheus로도 보내므로 Grafana에서 서버 지표와 같은 시간축으로 본다.
# NOTE=로 서버 사양 등 측정 조건을 한 줄 덧붙인다. 예: NOTE="본 가동, app 3대, db s4-g3"
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a
K6_IMAGE=grafana/k6:2.4.0
REMOTE=/opt/serial/loadtest
# macOS의 tar(bsdtar)는 확장 속성을 ._파일명으로 함께 묶는다. 서버에 가면 MySQL 초기화 폴더의 ._*.sh가
# 실행되고 nginx 템플릿 폴더의 ._*가 설정으로 렌더링되어 둘 다 뜨지 못한다. GNU tar는 이 변수를 무시한다.
export COPYFILE_DISABLE=1

sync() {
  tar -C "$ROOT/loadtest" --exclude=results --exclude=data --exclude="._*" --exclude=.DS_Store -cf - . \
    | ssh load-1 "mkdir -p $REMOTE/data $REMOTE/results && tar -C $REMOTE -xf -"
}

mysql_on() {  # mysql_on <DB 주소> [mysql 옵션...] < SQL
  local host=$1; shift
  ssh load-1 "docker run --rm -i --network host -e MYSQL_PWD='$DB_PASSWORD' mysql:8.4 mysql -h $host -userial $* serial"
}

case ${1:?시나리오를 지정한다: ids | verify-purchases | views-total | $(cd "$ROOT/loadtest/scenarios" && ls *.js | sed 's/\.js$//' | paste -sd'|' -)} in
ids)
  sync
  mysql_on 10.10.1.22 -N -B --raw < "$ROOT/loadtest/bin/fetch-ids.sql" | ssh load-1 "cat > $REMOTE/data/ids.json"
  ssh load-1 "cat $REMOTE/data/ids.json" | python3 -c '
import json, sys
d = json.load(sys.stdin)
print("회원 최대 번호", d["memberMax"], "| 작품", len(d["series"]), "| 무료 회차", len(d["freeEpisodes"] or []),
      "| 유료 회차", len(d["paidEpisodes"] or []), "| 다음 공개", d["upcomingAt"], len(d["upcomingEpisodes"] or []), "개")'
  ;;
verify-purchases)
  mysql_on 10.10.1.21 -t < "$ROOT/loadtest/bin/verify-purchases.sql"
  ;;
views-total)
  # 집계용 Redis의 분 단위 버킷은 분이 끝난 뒤 배치가 반영한다. 시나리오가 끝나고 2분쯤 지나 잰다
  echo "SELECT SUM(view_count) FROM episode_stat" | mysql_on 10.10.1.21 -N -B
  ;;
*)
  scenario=$1; shift
  [[ -f "$ROOT/loadtest/scenarios/$scenario.js" ]] || { echo "시나리오가 없다: $scenario" >&2; exit 1; }
  testid="$(date -u +%Y%m%dT%H%M%SZ)-$scenario"
  envs=""
  for kv in "$@"; do envs+=" -e $(printf '%q' "$kv")"; done
  sync
  started=$(date -u +%s)
  # 실패한 검사가 있어도 결과는 가져온다
  ssh load-1 "docker run --rm --network host -u 0 -v $REMOTE:/work -w /work/scenarios \
    -e BASE_URL=http://10.10.0.11 \
    -e K6_PROMETHEUS_RW_SERVER_URL=http://10.10.0.11:9090/api/v1/write \
    -e K6_PROMETHEUS_RW_TREND_STATS='p(95),p(99),avg,max' \
    $envs $K6_IMAGE run -o experimental-prometheus-rw --tag testid=$testid \
    --summary-trend-stats='avg,med,p(90),p(95),p(99),max' --summary-export /work/results/$testid.json \
    $scenario.js" || status=$?
  ended=$(date -u +%s)
  mkdir -p "$ROOT/loadtest/results"
  ssh load-1 "cat $REMOTE/results/$testid.json" > "$ROOT/loadtest/results/$testid.json"
  python3 "$ROOT/loadtest/bin/summarize.py" "$ROOT/loadtest/results/$testid.json" "$testid" "$started" "$ended" "$*" \
    > "$ROOT/loadtest/results/$testid.md"
  cat "$ROOT/loadtest/results/$testid.md"
  exit "${status:-0}"
  ;;
esac
