#!/usr/bin/env bash
# 실험 D7. 원본(db-1)을 잃었을 때 복제본(db-2)을 원본으로 올리고 앱이 db-2에 쓰게 한다. 사용자 PC에서 실행한다.
#
#   infra/deploy/promote-replica.sh
#
# 1. db-2가 이미 받은 변경(relay log)을 다 적용할 때까지 기다린다
# 2. db-2의 복제를 끊고(RESET REPLICA ALL) 쓰기 금지(read_only, super_read_only)를 푼다. 다시 떠도 유지되게 PERSIST로 저장한다
# 3. servers.env의 DB_PRIMARY_HOST, DB_REPLICA_HOST를 db-2로 바꾸고 앱을 다시 배포한다. 앱 서버가 하나씩 다시 뜬다
# 단계마다 시각을 찍는다. 원본이 죽은 시각(chaos.log)부터 마지막 앱 서버가 뜬 시각까지가 쓰기 복구 시간이다.
#
# 되돌리기는 없다. 옛 원본(db-1)은 db-2와 어긋났을 수 있어 다시 복제본으로 붙이려면 새로 만들어야 한다.
# 본 가동의 마지막 날, 백업을 받은 뒤에만 한다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
ENV_FILE=${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}
set -a; . "$ENV_FILE"; set +a

# 밀리초까지 찍는다. date의 %3N은 coreutils 구현마다 다르게 다뤄(Ubuntu 26.04에서 9자리 나노초가 나왔다) 쓰지 않는다
say() { echo "$(python3 -c 'import datetime as d; print(d.datetime.now(d.timezone.utc).strftime("%H:%M:%S.%f")[:-3])') $*"; }
replica_mysql() {
  ssh db-2 "cd /opt/serial/db-replica && docker compose exec -T -e MYSQL_PWD='$DB_ROOT_PASSWORD' mysql mysql -uroot $*"
}

say "1/3 db-2가 받은 변경을 마저 적용하기를 기다린다"
for _ in $(seq 1 60); do
  state=$(replica_mysql "-e 'SHOW REPLICA STATUS\G'" < /dev/null | sed -n 's/.*Replica_SQL_Running_State: //p')
  [[ $state == *"has read all relay log"* || -z $state ]] && break
  sleep 1
done
replica_mysql "-N -e 'SELECT @@global.gtid_executed'" < /dev/null | sed 's/\\n//g; s/^/    적용한 GTID: /'

say "2/3 db-2를 원본으로 올린다"
replica_mysql <<'SQL'
STOP REPLICA;
RESET REPLICA ALL;
SET PERSIST super_read_only = OFF;
SET PERSIST read_only = OFF;
SQL
replica_mysql "-N -e 'SELECT @@global.read_only, @@global.super_read_only'" < /dev/null | sed 's/^/    read_only, super_read_only: /'

say "3/3 앱이 db-2에 쓰게 다시 배포한다"
for key in DB_PRIMARY_HOST DB_REPLICA_HOST; do
  if grep -q "^$key=" "$ENV_FILE"; then sed -i "s/^$key=.*/$key=10.10.1.22/" "$ENV_FILE"; else echo "$key=10.10.1.22" >> "$ENV_FILE"; fi
done
"$ROOT/infra/deploy/deploy.sh" app
say "끝. 앱이 db-2를 원본이자 읽기 대상으로 쓴다. servers.env의 DB_PRIMARY_HOST, DB_REPLICA_HOST가 바뀌어 있다"
