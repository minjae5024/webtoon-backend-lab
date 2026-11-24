#!/usr/bin/env bash
# 서버에서 지표·로그 수집과 Grafana 대시보드 질의를 확인한다. 사용자 PC에서 실행한다.
#
#   infra/deploy/check-monitoring.sh
#
# 확인 스크립트(rehearsal/check-monitoring.py)와 대시보드를 edge-1에 올려 그 안에서 돌린다.
# 서버의 Grafana는 edge-1의 127.0.0.1에만 열려 있어 PC에서는 닿지 않는다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
set -a; . "${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}"; set +a
export COPYFILE_DISABLE=1

tar -C "$ROOT" -cf - infra/deploy/rehearsal/check-monitoring.py infra/compose/edge/grafana/dashboards/serial-overview.json \
  | ssh edge-1 "rm -rf /tmp/serial-check && mkdir -p /tmp/serial-check && tar -C /tmp/serial-check -xf -"
ssh edge-1 "cd /tmp/serial-check && GRAFANA_URL='${GRAFANA_URL:-http://127.0.0.1:3000}' NODE_HOSTS='${NODE_HOSTS:-all}' \
  python3 infra/deploy/rehearsal/check-monitoring.py '$GRAFANA_ADMIN_PASSWORD' infra/compose/edge/grafana/dashboards/serial-overview.json" < /dev/null
