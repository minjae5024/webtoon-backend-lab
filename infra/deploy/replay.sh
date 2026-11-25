#!/usr/bin/env bash
# backup.sh로 받은 지표(와 로그)로 Prometheus와 Grafana를 PC에서 다시 띄운다. 서버를 반납한 뒤 그래프를 그릴 때 쓴다.
#
#   infra/deploy/replay.sh backup/<시각>-<이름>     # http://localhost:3000 에 대시보드가 뜬다
#   infra/deploy/replay.sh down                      # 내린다
#
# 장애 주입 시각(Grafana 주석)도 다시 넣는다. 로그를 백업했으면(loki.tar.gz) Loki도 띄운다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
COMPOSE=(docker compose -p replay -f "$ROOT/infra/compose/replay/docker-compose.yml")

if [[ ${1:?백업 폴더나 down} == down ]]; then
  REPLAY_DIR=/nonexistent "${COMPOSE[@]}" --profile logs down
  exit 0
fi
dir=$(cd "$1" && pwd)
export REPLAY_DIR=$dir/replay

# 처음 한 번만 푼다. 다시 띄울 때는 푼 폴더를 그대로 쓴다
if [[ ! -d $REPLAY_DIR/prometheus ]]; then
  mkdir -p "$REPLAY_DIR/prometheus"
  tar -C "$REPLAY_DIR/prometheus" -xzf "$dir/prometheus.tar.gz"
  # 스냅샷은 <이름>/<블록들> 모양이다. 블록을 데이터 폴더 바로 아래로 올린다
  inner=$(find "$REPLAY_DIR/prometheus" -mindepth 1 -maxdepth 1 -type d | head -1)
  mv "$inner"/* "$REPLAY_DIR/prometheus/" && rmdir "$inner"
fi
profile=()
if [[ -f $dir/loki.tar.gz ]]; then
  [[ -d $REPLAY_DIR/loki ]] || { mkdir -p "$REPLAY_DIR/loki"; tar -C "$REPLAY_DIR/loki" -xzf "$dir/loki.tar.gz"; }
  profile=(--profile logs)
fi

"${COMPOSE[@]}" "${profile[@]}" up -d
for _ in $(seq 1 60); do curl -sf http://127.0.0.1:3000/api/health > /dev/null && break; sleep 2; done

# 장애 주입 시각을 다시 찍는다. 이미 넣었으면 같은 주석이 두 번 생기지 않게 건너뛴다
if [[ -f $dir/annotations.json && ! -f $REPLAY_DIR/.annotations-loaded ]]; then
  python3 - "$dir/annotations.json" <<'PY'
import json, sys, urllib.request
for a in json.load(open(sys.argv[1], encoding="utf-8")):
    body = {k: a[k] for k in ("time", "timeEnd", "tags", "text") if k in a}
    req = urllib.request.Request("http://127.0.0.1:3000/api/annotations", json.dumps(body).encode(),
                                 {"Content-Type": "application/json"})
    urllib.request.urlopen(req, timeout=10)
PY
  touch "$REPLAY_DIR/.annotations-loaded"
fi
# 블록의 meta.json에서 백업한 구간을 찾아 대시보드 주소에 넣는다
range=$(python3 - "$REPLAY_DIR/prometheus" <<'PY'
import glob, json, os, sys
metas = [json.load(open(m)) for m in glob.glob(os.path.join(sys.argv[1], "*", "meta.json"))]
if metas:
    print(f"from={min(m['minTime'] for m in metas)}&to={max(m['maxTime'] for m in metas)}")
PY
)
echo "Grafana: http://localhost:3000/d/serial-overview?${range}"
echo "내릴 때: $0 down"
