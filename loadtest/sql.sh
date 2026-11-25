#!/usr/bin/env bash
# 실험용 SQL을 load-1에서 MySQL 원본이나 복제본에 실행한다. 사용자 PC에서 실행한다. (loadtest/sql/README.md)
#
#   loadtest/sql.sh <db-1 | db-2> [--root] <파일> [이름=값 ...]
#   loadtest/sql.sh db-1 - <<< "SELECT ..."      # 한두 줄은 표준 입력으로
#
# 이름=값은 SQL 앞에 SET @이름 = 값; 으로 들어간다(숫자가 아니면 따옴표로 감싼다). 값에 빈칸을 넣지 않는다(시각은 2026-11-27T13:00:00). 전역 설정(SET GLOBAL)과 복제 제어는 --root로 실행한다.
# 출력은 표 모양 그대로 화면과 results/<시각>-sql-<파일 이름>.txt에 남는다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a

case ${1:?db-1 또는 db-2} in db-1) addr=10.10.1.21 ;; db-2) addr=10.10.1.22 ;; *) echo "db-1 또는 db-2" >&2; exit 1 ;; esac
shift
user=serial password=$DB_PASSWORD
if [[ ${1:-} == --root ]]; then user=root password=$DB_ROOT_PASSWORD; shift; fi
file=${1:?SQL 파일. -면 표준 입력에서 읽는다}; shift
if [[ $file == - ]]; then
  file=$(mktemp) && cat > "$file" && trap 'rm -f "$file"' EXIT
else
  [[ -f $file ]] || file=$ROOT/loadtest/sql/$file
  [[ -f $file ]] || { echo "SQL 파일이 없다: $file" >&2; exit 1; }
fi

name=$(basename "$file" .sql)
[[ $name == tmp.* ]] && name=stdin
out=$ROOT/loadtest/results/$(date -u +%Y%m%dT%H%M%SZ)-sql-$name.txt
mkdir -p "$(dirname "$out")"
{
  # 숫자는 숫자로 넘긴다. 문자열로 넘기면 SET GLOBAL과 SET SESSION이 받지 않는다
  for kv in "$@"; do
    if [[ ${kv#*=} =~ ^-?[0-9]+$ ]]; then printf "SET @%s = %s;\n" "${kv%%=*}" "${kv#*=}"
    else printf "SET @%s = '%s';\n" "${kv%%=*}" "${kv#*=}"; fi
  done
  cat "$file"
# 클라이언트 문자 집합을 정한다. 컨테이너에 로캘이 없어 기본이 latin1이 되고, SQL 속 한글이 두 번 인코딩되어
# 앱이 쓴 한글과 맞지 않는다(a1-cleanup.sql의 제목 조건이 하나도 맞지 않았다)
} | ssh load-1 "docker run --rm -i --network host -e MYSQL_PWD='$password' mysql:8.4 \
    mysql -h $addr -u$user --default-character-set=utf8mb4 --table --comments -vvv serial" | tee "$out" || status=$?
# SQL_SAVE=false면 파일을 남기지 않는다(queue.sh의 poll이 끝날 때까지 되풀이하는 확인)
if [[ ${SQL_SAVE:-true} == false ]]; then rm -f "$out"; else echo "결과: $out"; fi
exit "${status:-0}"
