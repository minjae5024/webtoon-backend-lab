#!/usr/bin/env bash
# 계획 파일의 측정을 차례로 실행한다. 밤에 사람 없이 돌리는 측정(설정 바꾸기 → 배포 → 시나리오)에 쓴다.
# 사용자 PC에서 실행하고, 끝날 때까지 PC를 켜 둔다. (loadtest/plans/)
#
#   loadtest/queue.sh loadtest/plans/<계획>.txt
#
# 계획 파일은 한 줄에 한 명령이다. #으로 시작하면 주석이다.
#   set 이름=값          servers.env의 값을 바꾼다(없으면 끝에 더한다)
#   unset 이름           servers.env에서 그 줄을 지운다(APP_ENV_*, NGINX_* 실험 설정을 되돌릴 때)
#   deploy <역할>        infra/deploy/deploy.sh <역할>. 실패하면 큐를 멈춘다
#   at HH:MM             다음 HH:MM(UTC)까지 기다린다. 30분 안쪽으로 이미 지났으면 바로 넘어간다
#   sleep <초>
#   run <시나리오 또는 run.sh 명령> [이름=값 ...]   loadtest/run.sh. 실패해도 다음 줄로 간다(k6 기준 초과도 실패로 나온다)
#   chaos <주입> start|stop
#
# 진행은 results/<시각>-queue.log에 남는다. 큐를 멈추면(Ctrl+C) 그때까지 바꾼 servers.env는 그대로이므로 직접 되돌린다.
set -uo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
ENV_FILE=${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}
plan=${1:?계획 파일}
log=$ROOT/loadtest/results/$(date -u +%Y%m%dT%H%M%SZ)-queue.log
mkdir -p "$(dirname "$log")"

say() { echo "$(date -u +%FT%TZ) $*" | tee -a "$log"; }

set_env() {  # set_env 이름 값
  if grep -q "^$1=" "$ENV_FILE"; then
    python3 - "$ENV_FILE" "$1" "$2" <<'PY'
import sys
path, name, value = sys.argv[1:]
lines = open(path, encoding="utf-8").read().splitlines()
open(path, "w", encoding="utf-8").write("\n".join(f"{name}={value}" if l.startswith(name + "=") else l for l in lines) + "\n")
PY
  else
    echo "$1=$2" >> "$ENV_FILE"
  fi
}

wait_until() {  # wait_until HH:MM (UTC)
  local seconds
  seconds=$(python3 -c "
import datetime as d, sys
now = d.datetime.now(d.timezone.utc)
h, m = map(int, sys.argv[1].split(':'))
t = now.replace(hour=h, minute=m, second=0, microsecond=0)
# 앞 단계가 늦게 끝나 시각을 30분 안쪽으로 넘겼으면 기다리지 않는다. 그보다 지났으면 다음 날의 그 시각이다
if t <= now:
    t = now if now - t < d.timedelta(minutes=30) else t + d.timedelta(days=1)
print(int((t - now).total_seconds()))" "$1")
  say "  ${1} UTC까지 ${seconds}초 기다린다"
  sleep "$seconds"
}

say "큐 시작: $plan"
line_no=0
while IFS= read -r line || [[ -n $line ]]; do
  line_no=$((line_no + 1))
  line=${line%%#*}
  read -r cmd rest <<< "$line"
  [[ -z ${cmd:-} ]] && continue
  say "[$line_no] $cmd $rest"
  case $cmd in
    set) set_env "${rest%%=*}" "${rest#*=}" ;;
    unset) sed -i "/^${rest}=/d" "$ENV_FILE" ;;
    deploy)
      if ! "$ROOT/infra/deploy/deploy.sh" $rest >> "$log" 2>&1; then
        say "  배포 실패. 큐를 멈춘다. servers.env는 이 줄까지 바뀐 상태다"
        exit 1
      fi ;;
    at) wait_until "$rest" ;;
    sleep) sleep "$rest" ;;
    run) "$ROOT/loadtest/run.sh" $rest >> "$log" 2>&1 || say "  실패(종료 코드 $?). 다음으로 간다" ;;
    chaos) "$ROOT/loadtest/chaos.sh" $rest >> "$log" 2>&1 || say "  실패(종료 코드 $?). 다음으로 간다" ;;
    *) say "  모르는 명령: $cmd. 큐를 멈춘다"; exit 1 ;;
  esac
done < "$plan"
say "큐 끝"
