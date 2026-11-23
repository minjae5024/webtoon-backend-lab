#!/usr/bin/env bash
# 생성 결과를 MySQL에 적재하고 무결성을 점검한다.
#
#   DB_ROOT_PASSWORD=... tools/datagen/load.sh <생성 결과 폴더>
#
# DB_HOST(기본 127.0.0.1), DB_PORT(기본 3306), DB_NAME(기본 serial)로 대상을 바꾼다.
# mysql 클라이언트는 mysql:8.4 컨테이너를 쓰므로 Docker만 있으면 된다.
set -euo pipefail

if [[ $# -ne 1 || ! -f "$1/member.tsv" ]]; then
  echo "사용법: DB_ROOT_PASSWORD=... $0 <생성 결과 폴더>" >&2
  exit 1
fi
: "${DB_ROOT_PASSWORD:?DB_ROOT_PASSWORD를 설정하세요}"

OUT_DIR=$(cd "$1" && pwd)
SQL_DIR=$(cd "$(dirname "$0")/sql" && pwd)
DB_HOST=${DB_HOST:-127.0.0.1}
DB_PORT=${DB_PORT:-3306}
DB_NAME=${DB_NAME:-serial}

mysql_cli() {
  docker run --rm -i --network host -e MYSQL_PWD="$DB_ROOT_PASSWORD" \
    -v "$OUT_DIR":/data:ro -v "$SQL_DIR":/sql:ro mysql:8.4 \
    mysql --default-character-set=utf8mb4 --local-infile=1 -h "$DB_HOST" -P "$DB_PORT" -uroot "$@"
}

# LOAD DATA LOCAL은 서버 설정 local_infile이 켜져 있어야 한다. 적재가 끝나거나 실패하면 다시 끈다.
mysql_cli -e "SET GLOBAL local_infile = 1"
trap 'mysql_cli -e "SET GLOBAL local_infile = 0" || true' EXIT

started=$(date +%s)
mysql_cli "$DB_NAME" < "$SQL_DIR/load.sql" > /dev/null
echo "적재 완료: $(( $(date +%s) - started ))초"

echo "무결성 점검:"
mysql_cli -N -B "$DB_NAME" < "$SQL_DIR/verify.sql" | awk -F'\t' '
  { printf "  %-32s %s\n", $1, $2; if ($2 != 0) bad = 1 }
  END { if (bad) { print "점검 실패: 0이 아닌 항목이 있다"; exit 1 } print "점검 통과" }'
