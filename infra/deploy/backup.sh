#!/usr/bin/env bash
# 본 가동의 측정 자료를 PC로 내려받는다. 서버를 반납하면 사라지는 것만 모은다. 사용자 PC에서 실행한다.
#
#   infra/deploy/backup.sh [이름]        # 예: infra/deploy/backup.sh day2
#   LOGS=true infra/deploy/backup.sh final   # Loki 로그까지 (크다. 마지막 백업에서만)
#
# backup/<시각>-<이름>/ 에 남는 것
#   prometheus.tar.gz   Prometheus 스냅샷. replay.sh로 반납 뒤에도 Grafana를 다시 띄운다
#   annotations.json    Grafana 주석(장애 주입 시각)
#   loadtest-results/   load-1의 k6 결과와 PC의 results/
#   servers.txt         서버마다 컨테이너, 디스크, 메모리 상태
#   loki.tar.gz         LOGS=true일 때만
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a
OUT=$ROOT/backup/$(date +%Y%m%d-%H%M)-${1:-backup}
PROM=http://10.10.0.11:9090
mkdir -p "$OUT/loadtest-results"
echo "백업 위치: $OUT"

echo "1/5 Prometheus 스냅샷"
name=$(ssh edge-1 "curl -sf -X POST $PROM/api/v1/admin/tsdb/snapshot" < /dev/null \
  | python3 -c 'import json, sys; print(json.load(sys.stdin)["data"]["name"])')
# 스냅샷은 블록 파일의 하드 링크라 서버 디스크를 거의 쓰지 않는다. 내려받은 뒤 지운다
ssh edge-1 "cd /opt/serial/edge && docker compose exec -T prometheus tar -C /prometheus/snapshots -czf - $name" \
  < /dev/null > "$OUT/prometheus.tar.gz"
ssh edge-1 "cd /opt/serial/edge && docker compose exec -T prometheus rm -rf /prometheus/snapshots/$name" < /dev/null
echo "    $(du -h "$OUT/prometheus.tar.gz" | cut -f1)"

echo "2/5 Grafana 주석"
ssh edge-1 "curl -sf -u 'admin:$GRAFANA_ADMIN_PASSWORD' '${GRAFANA_URL:-http://127.0.0.1:3000}/api/annotations?limit=10000'" \
  < /dev/null > "$OUT/annotations.json"
echo "    $(python3 -c 'import json, sys; print(len(json.load(open(sys.argv[1]))))' "$OUT/annotations.json")개"

echo "3/5 부하 결과"
if [[ "${LOAD_SERVER:-false}" == true ]]; then
  ssh load-1 "tar -C /opt/serial/loadtest -cf - results" < /dev/null | tar -C "$OUT/loadtest-results" -xf -
  mv "$OUT/loadtest-results/results" "$OUT/loadtest-results/load-1"
fi
[[ -d "$ROOT/loadtest/results" ]] && cp -r "$ROOT/loadtest/results" "$OUT/loadtest-results/pc"

echo "4/5 서버 상태"
hosts="edge-1 mid-1 db-1 db-2" index=1
for _ in $APP_SERVERS; do hosts+=" app-$index"; index=$((index + 1)); done
[[ "${LOAD_SERVER:-false}" == true ]] && hosts+=" load-1"
for host in $hosts; do
  {
    echo "## $host"
    ssh "$host" "docker ps --format '{{.Names}}\t{{.Status}}'; df -h / | tail -1; free -m | sed -n 2p" < /dev/null
    echo
  } >> "$OUT/servers.txt"
done

if [[ "${LOGS:-false}" == true ]]; then
  echo "5/5 Loki 로그"
  # 쓰는 중인 볼륨을 그대로 묶는다. 마지막 몇 초는 빠질 수 있다
  ssh edge-1 "docker run --rm -v edge_loki-data:/data:ro busybox:1.36 tar -C /data -czf - ." < /dev/null > "$OUT/loki.tar.gz"
  echo "    $(du -h "$OUT/loki.tar.gz" | cut -f1)"
else
  echo "5/5 Loki 로그: 건너뜀 (LOGS=true로 켠다)"
fi
echo "끝. 반납 뒤 그래프 보기: infra/deploy/replay.sh $OUT"
