#!/usr/bin/env bash
# 본 가동의 측정 자료를 PC로 내려받는다. 서버를 반납하면 사라지는 것만 모은다. 사용자 PC에서 실행한다.
#
#   infra/deploy/backup.sh [이름]        # 예: infra/deploy/backup.sh day2
#   LOGS=true infra/deploy/backup.sh final   # Loki 로그까지 (크다. 마지막 백업에서만)
#   STEPS="loki" infra/deploy/backup.sh final-retry   # 고른 단계만 (prometheus annotations results servers loki)
#
# 큰 파일(prometheus.tar.gz, loki.tar.gz)은 ssh 한 연결로 오래 흘려 받는다. 받은 뒤 gzip -t로 잘리지 않았는지 보고,
# 잘렸으면 나머지 단계를 마저 받은 뒤 다시 받을 단계를 알려 주고 1로 끝난다.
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
# LOGS가 true가 아니면 [[ ]]가 1을 돌려주므로, 명령 치환 안에서 그 값을 삼켜야 set -e에 걸리지 않는다
STEPS=${STEPS:-prometheus annotations results servers$([[ ${LOGS:-false} == true ]] && echo " loki" || true)}
mkdir -p "$OUT"
echo "백업 위치: $OUT (단계: $STEPS)"
step() { [[ " $STEPS " == *" $1 "* ]]; }
# 회선이 끊긴 채 멈춰 있지 않게, 응답이 1분 없으면 ssh를 끝낸다
LONG_SSH=(ssh -o ServerAliveInterval=15 -o ServerAliveCountMax=4)
failed=""
check_archive() {  # check_archive <단계> <파일> <받은 결과>: 잘린 파일이면 다시 받을 단계에 넣는다
  if [[ $3 == 0 ]] && gzip -t "$2" 2> /dev/null; then
    echo "    $(du -h "$2" | cut -f1), 압축 확인 통과"
  else
    echo "    잘렸다: $(du -h "$2" | cut -f1)" >&2
    failed+=" $1"
  fi
}

if step prometheus; then
  echo "1/5 Prometheus 스냅샷"
  name=$(ssh edge-1 "curl -sf -X POST $PROM/api/v1/admin/tsdb/snapshot" < /dev/null \
    | python3 -c 'import json, sys; print(json.load(sys.stdin)["data"]["name"])')
  # 스냅샷은 블록 파일의 하드 링크라 서버 디스크를 거의 쓰지 않는다. 내려받은 뒤(실패해도) 지운다
  got=0
  "${LONG_SSH[@]}" edge-1 "cd /opt/serial/edge && docker compose exec -T prometheus tar -C /prometheus/snapshots -czf - $name" \
    < /dev/null > "$OUT/prometheus.tar.gz" || got=$?
  ssh edge-1 "cd /opt/serial/edge && docker compose exec -T prometheus rm -rf /prometheus/snapshots/$name" < /dev/null \
    || echo "    스냅샷을 지우지 못했다: /prometheus/snapshots/$name" >&2
  check_archive prometheus "$OUT/prometheus.tar.gz" "$got"
fi

if step annotations; then
  echo "2/5 Grafana 주석"
  ssh edge-1 "curl -sf -u 'admin:$GRAFANA_ADMIN_PASSWORD' '${GRAFANA_URL:-http://127.0.0.1:3000}/api/annotations?limit=10000'" \
    < /dev/null > "$OUT/annotations.json"
  echo "    $(python3 -c 'import json, sys; print(len(json.load(open(sys.argv[1]))))' "$OUT/annotations.json")개"
fi

if step results; then
  echo "3/5 부하 결과"
  mkdir -p "$OUT/loadtest-results"
  if [[ "${LOAD_SERVER:-false}" == true ]]; then
    ssh load-1 "tar -C /opt/serial/loadtest -cf - results" < /dev/null | tar -C "$OUT/loadtest-results" -xf -
    mv "$OUT/loadtest-results/results" "$OUT/loadtest-results/load-1"
  fi
  if [[ -d "$ROOT/loadtest/results" ]]; then cp -r "$ROOT/loadtest/results" "$OUT/loadtest-results/pc"; fi
fi

if step servers; then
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
fi

if step loki; then
  echo "5/5 Loki 로그"
  # 쓰는 중인 볼륨을 그대로 묶는다. 마지막 몇 초는 빠질 수 있다
  got=0
  "${LONG_SSH[@]}" edge-1 "docker run --rm -v edge_loki-data:/data:ro busybox:1.36 tar -C /data -czf - ." \
    < /dev/null > "$OUT/loki.tar.gz" || got=$?
  check_archive loki "$OUT/loki.tar.gz" "$got"
else
  echo "5/5 Loki 로그: 건너뜀 (LOGS=true 또는 STEPS에 loki)"
fi

if [[ -n $failed ]]; then
  echo "잘린 파일이 있다:$failed. 그 단계만 다시 받아 이 폴더의 파일과 바꾼다:" >&2
  echo "  STEPS=\"${failed# }\" infra/deploy/backup.sh ${1:-backup}-retry" >&2
  exit 1
fi
echo "끝. 반납 뒤 그래프 보기: infra/deploy/replay.sh $OUT"
