#!/usr/bin/env bash
# 실험 H1. 원본 MySQL이 갑자기 죽을 때, 클라이언트가 커밋 성공을 받은 행 중 복제본에 없는 것이 몇 개인가. 사용자 PC에서 실행한다.
# 비동기 복제와 반동기 복제(loadtest/sql/h1-semisync.sql)를 각각 켜고 돌려 비교한다.
#
#   loadtest/mysql-h1.sh [쓰는 연결 수 (기본 8)] [죽이기 전 초 (기본 20)]
#
# 1. 원본에 exp.h1 표를 새로 만든다(앱 스키마 밖)
# 2. 연결마다 겹치지 않는 번호로 한 행씩 INSERT(자동 커밋)하고, 성공한 번호를 바로 찍는다
# 3. 도중에 원본 MySQL을 SIGKILL로 죽인다. 연결이 끊기면 그 클라이언트는 멈춘다
# 4. 복제본이 받은 것을 다 적용할 때까지 기다린 뒤, 성공을 받았는데 복제본에 없는 번호를 센다(이때 복제본으로 넘어가면 잃는 양)
# 5. 원본을 다시 띄우고 복제가 따라온 뒤 다시 센다
#
# 결과는 results/<시각>-mysql-h1/ 에 남는다. 원본이 죽어 앱의 쓰기도 실패하므로 다른 측정과 겹치지 않게 한다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a
writers=${1:-8}
kill_after=${2:-20}
out=$ROOT/loadtest/results/$(date -u +%Y%m%dT%H%M%SZ)-mysql-h1
mkdir -p "$out"

mysql_root() {  # mysql_root <주소> [옵션...] < SQL
  local addr=$1; shift
  ssh load-1 "docker run --rm -i --network host -e MYSQL_PWD='$DB_ROOT_PASSWORD' mysql:8.4 mysql -h $addr -uroot $*"
}
say() { echo "$(date -u +%T) $*" | tee -a "$out/summary.txt"; }

semisync=$(echo "SHOW GLOBAL STATUS LIKE 'Rpl_semi_sync_source_status'" | mysql_root 10.10.1.21 -N -B 2> /dev/null | cut -f2)
say "원본의 반동기 상태: ${semisync:-꺼짐(플러그인 없음)}, 쓰는 연결 $writers개, ${kill_after}초 뒤 원본을 죽인다"
mysql_root 10.10.1.21 <<'SQL'
CREATE DATABASE IF NOT EXISTS exp;
DROP TABLE IF EXISTS exp.h1;
CREATE TABLE exp.h1 (id BIGINT PRIMARY KEY, written_at DATETIME(6) NOT NULL);
SQL
sleep 2

# 연결 하나가 성공을 받을 때마다 번호를 찍는다. INSERT가 실패하면 클라이언트가 멈추므로 뒤의 SELECT가 찍히지 않는다.
# 문장은 load-1 안에서 만들고 번호도 load-1의 파일에 찍는다. PC에서 문장을 흘려 보내면 PC 회선(Tailscale 중계면
# 초당 1MB 안팎, 문장 하나가 약 65바이트)이 초당 쓰기 수를 묶어 비동기와 반동기의 쓰기 비용을 비교할 수 없다
remote=/tmp/serial-h1-$(basename "$out")
ssh load-1 "mkdir -p $remote && cat > $remote/writer.sh" <<'SH'
# writer.sh <첫 번호> <이름>: 한 행씩 자동 커밋으로 넣고 성공을 받은 번호를 <이름>.txt에 찍는다
seq "$1" $(($1 + 1999999)) | awk '{ print "INSERT INTO exp.h1 VALUES (" $1 ", NOW(6)); SELECT " $1 ";" }' \
  | docker run --rm -i --name "h1-$2" --network host -e MYSQL_PWD mysql:8.4 \
      mysql -h 10.10.1.21 -uroot -N -B --skip-reconnect > "$(dirname "$0")/$2.txt" 2> /dev/null
SH
pids=()
for w in $(seq 1 "$writers"); do
  ssh load-1 "MYSQL_PWD='$DB_ROOT_PASSWORD' bash $remote/writer.sh $((w * 100000000 + 1)) acked-$w" < /dev/null &
  pids+=($!)
done

sleep "$kill_after"
say "원본 MySQL을 SIGKILL"
ssh db-1 "cd /opt/serial/db-primary && docker compose kill -s SIGKILL mysql" < /dev/null > /dev/null 2>&1
# 연결이 끊기면 클라이언트는 스스로 끝난다. 10초 안에 끝나지 않은 것은 컨테이너를 지워 멈춘다.
# 남겨 두면 원본이 다시 뜬 뒤 다시 쓰기 시작해 두 번째 대조를 흐린다
for _ in $(seq 1 10); do
  alive=0
  for pid in "${pids[@]}"; do kill -0 "$pid" 2> /dev/null && alive=1; done
  (( alive )) || break
  sleep 1
done
ssh load-1 "docker rm -f $(for w in $(seq 1 "$writers"); do printf 'h1-acked-%s ' "$w"; done) > /dev/null 2>&1 || true" < /dev/null
wait 2> /dev/null || true
ssh load-1 "tar -C $remote -czf - --exclude writer.sh . && rm -rf $remote" < /dev/null | tar -C "$out" -xzf -
sleep 2

count_lost() {  # count_lost <제목>
  mysql_root 10.10.1.22 -N -B <<< "SELECT id FROM exp.h1" > "$out/replica.txt"
  python3 - "$out" "$1" "$kill_after" <<'PY' | tee -a "$out/summary.txt"
import glob, sys
out, title, seconds = sys.argv[1], sys.argv[2], int(sys.argv[3])
acked = set()
for f in glob.glob(f"{out}/acked-*.txt"):
    acked |= {l.strip() for l in open(f) if l.strip().isdigit()}
replica = {l.strip() for l in open(f"{out}/replica.txt") if l.strip()}
lost = acked - replica
print(f"[{title}] 성공을 받은 행 {len(acked):,}개(초당 약 {len(acked) / seconds:,.0f}), 복제본에 있는 행 {len(replica):,}개, "
      f"성공을 받았는데 복제본에 없는 행 {len(lost):,}개, 성공을 못 받았는데 복제본에 있는 행 {len(replica - acked):,}개")
PY
}

# 복제본은 이미 받은 것(relay log)을 마저 적용한다. 받는 스레드는 원본이 없어 끊긴 상태다
for _ in $(seq 1 30); do
  behind=$(mysql_root 10.10.1.22 -e "'SHOW REPLICA STATUS\G'" < /dev/null | sed -n 's/.*Replica_SQL_Running_State: //p')
  [[ $behind == *"has read all relay log"* || $behind == *"Waiting for"*"event"* ]] && break
  sleep 1
done
count_lost "원본이 죽은 직후"

say "원본을 다시 띄운다"
ssh db-1 "cd /opt/serial/db-primary && docker compose up -d --wait mysql" < /dev/null > /dev/null 2>&1
# 복제본은 SOURCE_CONNECT_RETRY(기본 60초)마다 다시 붙는다
for _ in $(seq 1 30); do
  io=$(mysql_root 10.10.1.22 -e "'SHOW REPLICA STATUS\G'" < /dev/null | sed -n 's/.*Replica_IO_Running: //p')
  [[ $io == Yes ]] && break
  sleep 5
done
sleep 5
count_lost "원본이 돌아와 복제가 따라온 뒤"
say "결과: $out (실험이 끝나면 h1-semisync.sql을 mode=off로 되돌린다)"
