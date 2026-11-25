#!/usr/bin/env bash
# 서버를 만들기 전에 배포 스크립트를 이 장비의 Docker에서 그대로 돌려 본다. 비용이 들지 않는다.
#
#   infra/deploy/rehearsal/run.sh up      # 서버 5대를 컨테이너로 흉내 내고 deploy.sh로 전부 띄운다
#   infra/deploy/rehearsal/run.sh smoke   # load-data.sh로 작은 데이터를 적재하고 복제, 경로 제한, 지표·로그 수집을 확인한다
#   infra/deploy/rehearsal/run.sh down    # 전부 지운다
#
# 서버마다 고정 사설 IP를 그대로 쓰도록 10.10.0.0/16 Docker 네트워크를 만들고, 각 역할의 Compose에
# override/<역할>.yml을 덧붙인다. ssh는 fakebin/ssh가 가로채 이 장비에서 실행한다.
# 외부 사용자 위치는 172.31.250.0/24 네트워크로 흉내 낸다(관리자 PC는 172.31.250.99).
# Linux의 Docker Engine 기준이다. APP_IMAGE를 주면 그 이미지를 쓰고, 없으면 app/Dockerfile로 빌드한다.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=$HERE/.work
REGISTRY_IMAGE=localhost:5000/serial-app:rehearsal
export SERVERS_ENV=$WORK/servers.env PATH=$HERE/fakebin:$PATH

curl_from() {  # curl_from <네트워크> <IP> <ROLE> <edge 주소>
  docker run --rm --network "$1" --ip "$2" -e ROLE="$3" -v "$HERE/smoke.sh:/smoke.sh:ro" \
    curlimages/curl:8.11.1 /smoke.sh "$4"
}

wait_healthy() {
  for _ in $(seq 1 100); do
    [[ "$(docker inspect -f '{{.State.Health.Status}}' "$1" 2>/dev/null)" == healthy ]] && return 0
    sleep 3
  done
  echo "$1 이(가) 준비되지 않았다" >&2; docker logs --tail 30 "$1" >&2; return 1
}

mysql_root() {  # mysql_root <컨테이너> <SQL>
  docker exec -e MYSQL_PWD="$(grep ^DB_ROOT_PASSWORD "$SERVERS_ENV" | cut -d= -f2)" "$1" mysql -uroot -N serial -e "$2"
}

case ${1:-} in
up)
  mkdir -p "$WORK/opt"
  docker network inspect serialnet >/dev/null 2>&1 || docker network create --subnet 10.10.0.0/16 --gateway 10.10.0.1 serialnet >/dev/null
  docker network inspect outside >/dev/null 2>&1 || docker network create --subnet 172.31.250.0/24 outside >/dev/null
  docker inspect rehearsal-registry >/dev/null 2>&1 || docker run -d --name rehearsal-registry -p 127.0.0.1:5000:5000 registry:2 >/dev/null
  if [[ -n "${APP_IMAGE:-}" ]]; then docker tag "$APP_IMAGE" "$REGISTRY_IMAGE"; else docker build -t "$REGISTRY_IMAGE" "$ROOT/app"; fi
  docker push -q "$REGISTRY_IMAGE" >/dev/null

  "$ROOT/infra/deploy/gen-secrets.sh" >/dev/null
  # 예행용 값: 로컬 이미지, 외부 위치의 관리자 주소, 작은 메모리
  sed -i -e "s#^APP_IMAGE=.*#APP_IMAGE=$REGISTRY_IMAGE#" -e "s#^ADMIN_CIDRS=.*#ADMIN_CIDRS=172.31.250.99/32#" \
    -e "s#^MYSQL_BUFFER_POOL=.*#MYSQL_BUFFER_POOL=256M#" -e "s#^REDIS_\(CACHE\|COUNTER\)_MAXMEMORY=.*#REDIS_\1_MAXMEMORY=128mb#" \
    -e "s#^GHCR_TOKEN=.*#GHCR_TOKEN=#" "$SERVERS_ENV"
  # 예행의 Grafana는 nginx와 같은 네트워크 공간(10.10.0.11)에서 듣는다
  grep -q '^GRAFANA_URL=' "$SERVERS_ENV" || echo 'GRAFANA_URL=http://10.10.0.11:3000' >> "$SERVERS_ENV"

  deploy=$ROOT/infra/deploy/deploy.sh
  "$deploy" mid && "$deploy" db-primary && "$deploy" db-replica
  wait_healthy db-primary-mysql-1 && wait_healthy db-replica-mysql-1
  "$ROOT/infra/deploy/setup-replication.sh"
  "$deploy" app && wait_healthy app-app-1
  "$deploy" edge && "$deploy" agent
  echo "예행 환경 준비 완료. 다음: $0 smoke"
  ;;
smoke)
  "$ROOT/infra/deploy/load-data.sh" small
  sleep 3
  echo "복제: 원본 회원 $(mysql_root db-primary-mysql-1 'SELECT COUNT(*) FROM member'), 복제본 회원 $(mysql_root db-replica-mysql-1 'SELECT COUNT(*) FROM member')"
  echo "복제본 쓰기 차단: $(mysql_root db-replica-mysql-1 'SELECT @@super_read_only')"
  fail=0
  echo "외부 사용자"; curl_from outside 172.31.250.50 outsider http://172.31.250.11 || fail=1
  echo "관리자 PC";   curl_from outside 172.31.250.99 admin http://172.31.250.11 || fail=1
  echo "VPC 안";      curl_from serialnet 10.10.1.41 vpc http://10.10.0.11 || fail=1
  echo "모니터링"
  python3 "$HERE/check-monitoring.py" "$(grep ^GRAFANA_ADMIN_PASSWORD "$SERVERS_ENV" | cut -d= -f2)" \
    "$ROOT/infra/compose/edge/grafana/dashboards/serial-overview.json" || fail=1
  exit $fail
  ;;
down)
  # 작업 폴더의 Compose 파일이 지금 저장소와 다를 수 있으므로 파일 없이 프로젝트 이름으로 지운다
  for role in agent edge app db-replica db-primary mid kafka-1 kafka-2 kafka-3; do
    docker compose -p "$role" down -v --remove-orphans
  done
  docker rm -f rehearsal-registry >/dev/null 2>&1 || true
  docker network rm serialnet outside >/dev/null 2>&1 || true
  rm -rf "$WORK"
  ;;
*)
  echo "사용법: $0 up | smoke | down" >&2; exit 1
  ;;
esac
