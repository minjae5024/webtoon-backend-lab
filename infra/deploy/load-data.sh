#!/usr/bin/env bash
# 더미 데이터를 db-1에서 만들고 원본에 적재한다. 복제본에는 복제로 따라간다.
# 앱이 한 번 떠서 Flyway가 스키마를 만든 뒤, edge를 열기 전에 실행한다.
#
#   infra/deploy/load-data.sh [규모: full | small | tiny (기본 full)] [기준 날짜 YYYY-MM-DD (기본 오늘, UTC)]
#
# 기준 날짜 00:00 UTC 이전 회차는 공개됨(PUBLISHED), 이후는 공개 예정(SCHEDULED)으로 만든다.
# full(회원 100만, 회차 10만)은 생성 약 40초, 적재 약 1분, TSV 약 300MB다(로컬 측정, tools/datagen/README.md).
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a
scale=${1:-full}
base=${2:-$(date -u +%F)}
# macOS의 tar(bsdtar)는 확장 속성을 ._파일명으로 함께 묶는다. 서버에 가면 MySQL 초기화 폴더의 ._*.sh가
# 실행되고 nginx 템플릿 폴더의 ._*가 설정으로 렌더링되어 둘 다 뜨지 못한다. GNU tar는 이 변수를 무시한다.
export COPYFILE_DISABLE=1

echo "[1/4] 생성기를 db-1로 옮긴다"
tar -C "$ROOT/tools" --exclude=__pycache__ --exclude=out --exclude="._*" --exclude=.DS_Store -cf - datagen \
  | ssh db-1 "rm -rf /opt/serial/datagen && mkdir -p /opt/serial && tar -C /opt/serial -xf -"

echo "[2/4] $scale 규모를 기준 날짜 $base로 만든다"
started=$SECONDS
ssh db-1 "cd /opt/serial/datagen && python3 -m datagen generate --scale $scale --base-date $base --out /opt/serial/data/$scale > /dev/null"
echo "생성 완료: $((SECONDS - started))초"

echo "[3/4] 원본에 적재하고 무결성을 점검한다"
# 원본의 사설 IP로 접속한다. db-1 자신에서는 공개한 3306 포트로 들어간다.
ssh db-1 "cd /opt/serial/datagen && DB_HOST=10.10.1.21 DB_ROOT_PASSWORD='$DB_ROOT_PASSWORD' ./load.sh /opt/serial/data/$scale"

echo "[4/4] 캐시를 비우고 검색 색인을 다시 만든다"
# 적재 전에 사전 적재 작업이 빈 목록을 캐시했을 수 있다
ssh mid-1 "cd /opt/serial/mid && docker compose exec -T redis-cache redis-cli --no-auth-warning -a '$REDIS_CACHE_PASSWORD' FLUSHALL" > /dev/null
if [[ "$SEARCH_EMBEDDING_PROVIDER" == hash ]]; then
  ssh app-1 "curl -sf -X POST 'http://10.10.1.11:8080/admin/search/reindex?onlyMissing=false'" > /dev/null
  echo "검색 색인 시작(해시 임베딩). 진행: ssh app-1 curl -s http://10.10.1.11:8080/admin/search/reindex"
else
  # CLOVA 임베딩은 작품마다 한 번 호출하므로 비용이 든다. 예상 비용을 확인한 뒤 직접 실행한다.
  echo "검색 색인은 건너뛰었다(임베딩 $SEARCH_EMBEDDING_PROVIDER). 비용 확인 뒤:"
  echo "  ssh app-1 \"curl -s -X POST 'http://10.10.1.11:8080/admin/search/reindex?onlyMissing=true'\""
fi
echo "적재 완료"
