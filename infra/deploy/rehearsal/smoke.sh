#!/bin/sh
# 사용: ROLE=outsider|admin|vpc smoke.sh <edge 주소>. 위치마다 기대 상태 코드와 실제 코드를 비교한다.
E=$1; fail=0
check() {
  exp=$1; shift
  got=$(curl -s -o /dev/null -w '%{http_code}' "$@")
  if [ "$got" = "$exp" ]; then r=ok; else r=FAIL; fail=1; fi
  echo "  $r $got (기대 $exp) $*"
}
case "$ROLE" in
outsider)
  # 공개 경로는 GET만 통과한다
  check 200 "$E/series"
  check 200 "$E/series/1"
  check 200 "$E/series/1/episodes"
  check 200 "$E/updates/today"
  check 200 "$E/rankings/realtime"
  check 200 "$E/search/mood?q=%EB%B9%84%20%EC%98%A4%EB%8A%94%20%EB%B0%A4"
  check 200 "$E/episodes/1/comments"
  check 403 "$E/episodes/1" -H 'X-Member-Id: 1'
  check 403 -X POST "$E/episodes/1/comments" -H 'X-Member-Id: 1' -H 'Content-Type: application/json' -d '{"body":"x"}'
  check 403 -X POST "$E/episodes/1/purchase" -H 'X-Member-Id: 1'
  check 403 -X POST "$E/episodes/1/like" -H 'X-Member-Id: 1'
  check 403 -X POST "$E/series"
  check 403 -X DELETE "$E/series/1"
  check 403 "$E/members/me/wallet" -H 'X-Member-Id: 1'
  check 403 "$E/admin/search/reindex"
  check 403 "$E/actuator/health"
  check 403 "$E/actuator/prometheus"
  # 공개 경로를 앞에 붙여 내부 경로로 빠지려는 요청
  check 403 "$E/series/1/../../admin/search/reindex" --path-as-is
  check 403 "$E/series/1/%2e%2e/%2e%2e/admin/search/reindex" --path-as-is
  check 403 "$E/series/1/episodes;x=1"
  ;;
admin)
  check 200 "$E/episodes/1" -H 'X-Member-Id: 1'
  check 200 "$E/admin/search/reindex"
  check 403 "$E/actuator/health"
  ;;
vpc)
  check 200 "$E/members/me/wallet" -H 'X-Member-Id: 1'
  check 200 "$E/admin/search/reindex"
  ;;
esac
exit $fail
