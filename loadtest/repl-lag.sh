#!/usr/bin/env bash
# 복제 지연을 밀리초 단위로 잰다(실험 C1, H1, H2). 사용자 PC에서 실행한다.
# Seconds_Behind_Source는 초 단위라 1초 아래의 지연이 0으로 보이고, 몇 초에 한 번만 갱신된다.
#
#   loadtest/repl-lag.sh <초> [간격 ms (기본 100)]
#
# 원본에 간격마다 지금 시각을 쓰고(exp.heartbeat), 복제본에서 같은 간격으로 읽어 (복제본의 지금 - 읽은 값)을 지연으로 본다.
# 오차: 마지막 쓰기가 최대 간격만큼 지났을 수 있어 값이 그만큼 크게 나올 수 있다. 두 DB 서버의 시계 차이도 더해진다.
# 부하 시나리오와 함께 돌린다. 결과는 results/<시각>-repl-lag.csv(시각, 지연 ms)와 화면의 분포다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a
seconds=${1:?잴 시간(초)}
interval=${2:-100}
count=$((seconds * 1000 / interval))
sleep_s=$(awk "BEGIN { printf \"%.3f\", $interval / 1000 }")
out=$ROOT/loadtest/results/$(date -u +%Y%m%dT%H%M%SZ)-repl-lag.csv
mkdir -p "$(dirname "$out")"

mysql_root() {  # mysql_root <주소> [옵션...] < SQL
  local addr=$1; shift
  ssh load-1 "docker run --rm -i --network host -e MYSQL_PWD='$DB_ROOT_PASSWORD' mysql:8.4 mysql -h $addr -uroot $*"
}

# 표는 원본에 한 번 만들고 복제로 넘어간다. 앱의 스키마(serial)와 섞이지 않게 따로 둔다
mysql_root 10.10.1.21 <<'SQL'
CREATE DATABASE IF NOT EXISTS exp;
CREATE TABLE IF NOT EXISTS exp.heartbeat (id TINYINT PRIMARY KEY, ts DATETIME(6) NOT NULL);
REPLACE INTO exp.heartbeat VALUES (1, NOW(6));
SQL
sleep 2

# 연결 하나로 계속 쓴다. 매번 새로 연결하면 연결 시간이 간격에 섞인다
# 읽는 쪽보다 먼저 시작하므로 넉넉히(30초 더) 쓰고, 읽기가 끝나면 멈춘다. 쓰기가 먼저 끝나면 마지막 값이 낡아 지연으로 잡힌다
for _ in $(seq $((count + 30000 / interval))); do echo "REPLACE INTO exp.heartbeat VALUES (1, NOW(6)); DO SLEEP($sleep_s);"; done \
  | mysql_root 10.10.1.21 > /dev/null &
writer=$!
trap 'kill $writer 2> /dev/null || true' EXIT
# 쓰는 쪽 컨테이너가 뜨는 데 1 ~ 2초 걸린다. 복제본의 값이 새것이 될 때까지 기다린 뒤 재기 시작한다
for _ in $(seq 15); do
  lag=$(echo "SELECT ROUND(TIMESTAMPDIFF(MICROSECOND, ts, NOW(6)) / 1000) FROM exp.heartbeat WHERE id = 1" | mysql_root 10.10.1.22 -N -B)
  [[ ${lag:-99999} -lt 1000 ]] && break
  sleep 1
done

echo "epoch_ms,lag_ms" > "$out"
for _ in $(seq "$count"); do
  echo "SELECT ROUND(UNIX_TIMESTAMP(NOW(3)) * 1000), ROUND(TIMESTAMPDIFF(MICROSECOND, ts, NOW(6)) / 1000) FROM exp.heartbeat WHERE id = 1; DO SLEEP($sleep_s);"
done | mysql_root 10.10.1.22 -N -B | tr '\t' ',' >> "$out"
kill "$writer" 2> /dev/null || true

python3 - "$out" "$interval" <<'PY'
import csv, sys
rows = [int(float(r["lag_ms"])) for r in csv.DictReader(open(sys.argv[1]))]
interval = int(sys.argv[2])
if not rows:
    sys.exit("값이 없다")
rows_sorted = sorted(rows)
q = lambda p: rows_sorted[min(len(rows_sorted) - 1, int(len(rows_sorted) * p))]
print(f"표본 {len(rows)}개 (간격 {interval} ms, 값은 최대 {interval} ms 크게 나올 수 있다)")
print(f"p50 {q(0.5)} ms | p95 {q(0.95)} ms | p99 {q(0.99)} ms | 최대 {rows_sorted[-1]} ms")
print(f"1초 넘은 표본 {sum(r > 1000 for r in rows)}개 ({sum(r > 1000 for r in rows) / len(rows) * 100:.1f}%)")
PY
echo "원본: $out"
