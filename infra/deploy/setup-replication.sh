#!/usr/bin/env bash
# 비어 있는 db-2를 db-1의 복제본으로 붙인다. 두 DB를 처음 띄운 직후, 앱을 띄우고 데이터를 적재하기 전에 한 번 실행한다.
# GTID 자동 위치(SOURCE_AUTO_POSITION)라 바이너리 로그 파일과 위치를 직접 찾지 않아도 된다.
# 원본의 초기화 문장(복제 계정, exporter 계정 생성)도 GTID로 남아 있어 복제본에 그대로 따라온다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a

replica_mysql() {
  ssh db-2 "cd /opt/serial/db-replica && docker compose exec -T -e MYSQL_PWD='$DB_ROOT_PASSWORD' mysql mysql -uroot $*"
}

replica_mysql <<SQL
STOP REPLICA;
CHANGE REPLICATION SOURCE TO
  SOURCE_HOST = '10.10.1.21',
  SOURCE_PORT = 3306,
  SOURCE_USER = 'repl',
  SOURCE_PASSWORD = '$DB_REPL_PASSWORD',
  SOURCE_AUTO_POSITION = 1,
  GET_SOURCE_PUBLIC_KEY = 1;
START REPLICA;
SQL

for i in $(seq 1 20); do
  status=$(replica_mysql "-e 'SHOW REPLICA STATUS\G'" < /dev/null)
  if grep -q "Replica_IO_Running: Yes" <<<"$status" && grep -q "Replica_SQL_Running: Yes" <<<"$status"; then
    grep -E "Replica_(IO|SQL)_Running:|Seconds_Behind_Source:" <<<"$status"
    echo "복제 연결 완료"
    exit 0
  fi
  sleep 3
done
grep -E "Replica_(IO|SQL)_Running:|Last_(IO|SQL)_Error:" <<<"$status" >&2
echo "복제가 시작되지 않았다" >&2
exit 1
