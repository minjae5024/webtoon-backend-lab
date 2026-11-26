#!/usr/bin/env bash
# 계획 파일의 측정을 차례로 실행한다. 사람 없이 돌리는 측정(설정 바꾸기 → 배포 → 시나리오 → 되돌리기)에 쓴다.
# 보통은 edge-1의 실행기(infra/deploy/runner.sh start)가 돌린다. PC에서 직접 돌리면 끝날 때까지 PC를 켜 둔다.
#
#   loadtest/queue.sh <계획 파일>
#   loadtest/queue.sh --check <계획 파일>    # 실행하지 않고 명령만 확인한다
#
# 계획은 loadtest/plans/auto.py로 만든다. 한 줄에 한 명령이고, #부터 줄 끝은 주석이다.
#   block <이름>                    실험 묶음의 시작. 로그와 Grafana 주석에 남는다. 디스크가 90%를 넘은 서버가 있으면 큐를 멈춘다
#   at <ISO UTC> [late <분>]        그 시각까지 기다린다. 이미 지났으면 바로 넘어간다. late를 주면 그보다 늦었을 때
#                                   다음 at까지의 줄을 건너뛴다(정각 공개 재현처럼 늦으면 뜻이 없는 측정)
#   at HH:MM                        다음 HH:MM(UTC)까지. 30분 안쪽으로 지났으면 바로 넘어간다(예전 형식)
#   reset                           servers.env를 큐를 시작할 때의 값으로 되돌리고, 끝내지 않은 장애 주입을 끝낸다
#   set 이름=값 / unset 이름        servers.env를 고친다
#   note <글>                       다음 측정들의 NOTE(결과에 남는 측정 조건 한 줄). 실행기 표시와 커밋이 붙는다
#   deploy [이름=값 ...] <역할>     infra/deploy/deploy.sh. app과 edge는 그 역할이 쓰는 설정이 마지막 배포 때와 같으면
#                                   건너뛴다(이름=값을 앞에 주면 건너뛰지 않는다). 실패하면 큐를 멈춘다
#   run <run.sh 인자...>            loadtest/run.sh. 실패해도 다음 줄로 간다(k6 기준 초과도 실패로 나온다)
#   collect                         바로 앞의 run start로 띄운 시나리오가 끝나기를 기다려 결과를 가져온다
#   warmup <run.sh 인자...>         앱을 다시 배포한 뒤라면 그 시나리오로 예열한다. 배포를 건너뛰었으면 하지 않는다
#   chaos [이름=값 ...] <주입> start|stop
#   sql <db-1|db-2> [--root] <파일> [이름=값 ...]
#   lag <초>                        loadtest/repl-lag.sh
#   poll <한도 초> <간격 초> <명령>  명령(sql, run)이 성공할 때까지 되풀이한다. 한도를 넘기면 다음 줄로 간다
#   bg <명령>                       위 명령 하나를 뒤에서 돌린다. wait로 기다린다
#   wait
#   sleep <초>
#
# 진행은 results/<시각>-queue.log에 남는다. 끝내지 않은 장애 주입은 results/queue.pending에 적어 두었다가 reset에서 끝낸다.
# 도중에 멈추면 바꾼 servers.env와 주입이 남는다. 실행기로 돌렸으면 runner.sh stop이 되돌린다.
set -uo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
ENV_FILE=${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}
check=false
if [[ ${1:-} == --check ]]; then check=true; shift; fi
plan=${1:?계획 파일}
RESULTS=${QUEUE_RESULTS:-$ROOT/loadtest/results}  # 큐 기록과 queue.pending. 측정 결과는 각 스크립트가 loadtest/results에 쓴다
PENDING=$RESULTS/queue.pending
BASE=$ENV_FILE.base
mkdir -p "$RESULTS"

check_line() {  # check_line <명령> <나머지>: 아는 명령인지만 본다
  case $1 in
    block | at | reset | set | unset | note | deploy | run | collect | chaos | sql | lag | wait | sleep | warmup) return 0 ;;
    poll | bg) local cmd rest; read -r _ _ cmd rest <<< "$2"; [[ $1 == bg ]] && read -r cmd rest <<< "$2"
      [[ $cmd == sql || $cmd == run || $cmd == chaos || $cmd == lag ]] ;;
    *) return 1 ;;
  esac
}

if $check; then
  bad=0 line_no=0
  while IFS= read -r line || [[ -n $line ]]; do
    line_no=$((line_no + 1)); line=${line%%#*}; read -r cmd rest <<< "$line"
    [[ -z ${cmd:-} ]] && continue
    check_line "$cmd" "$rest" || { echo "$line_no: 모르는 명령: $line" >&2; bad=1; }
  done < "$plan"
  blocks=$(grep -c '^block ' "$plan" || true)
  echo "명령 확인: $([[ $bad == 0 ]] && echo 통과 || echo 실패), 묶음 ${blocks}개, 마지막 시각 $(grep -o '^at [^ ]*' "$plan" | tail -1 | cut -d' ' -f2)"
  exit $bad
fi

log=$RESULTS/$(date -u +%Y%m%dT%H%M%SZ)-queue.log
OUT=$log
say() { echo "$(date -u +%FT%TZ) $*" | tee -a "$log"; }

# 실행기는 이 파일로 큐가 도는지 알린다. PC의 deploy.sh, chaos.sh, run.sh가 보고 실행을 막는다(infra/deploy/runner-guard.sh)
if [[ -n ${QUEUE_PID_FILE:-} ]]; then
  echo $$ > "$QUEUE_PID_FILE"
  trap 'rm -f "$QUEUE_PID_FILE"' EXIT
fi
# reset이 되돌아갈 값. 큐를 시작할 때의 servers.env(실행기는 PC의 값을 그대로 가져온다)
rm -f "$BASE" && (umask 077 && cp "$ENV_FILE" "$BASE")  # 비밀 값이 들어 있다
revision=$(cat "$ROOT/REVISION" 2>/dev/null || git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo unknown)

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

wait_until() {  # wait_until HH:MM | ISO. 기다린 뒤 늦은 초를 LATE에 남긴다
  local out
  out=$(python3 -c "
import datetime as d, sys
now = d.datetime.now(d.timezone.utc)
arg = sys.argv[1]
if 'T' in arg:
    t = d.datetime.fromisoformat(arg.replace('Z', '+00:00'))
else:
    h, m = map(int, arg.split(':'))
    t = now.replace(hour=h, minute=m, second=0, microsecond=0)
    # 앞 단계가 늦게 끝나 시각을 30분 안쪽으로 넘겼으면 기다리지 않는다. 그보다 지났으면 다음 날의 그 시각이다
    if t <= now and now - t >= d.timedelta(minutes=30):
        t += d.timedelta(days=1)
gap = int((t - now).total_seconds())
print(max(gap, 0), max(-gap, 0))" "$1")
  local seconds=${out% *}
  LATE=${out#* }
  if (( seconds > 0 )); then say "  ${1}까지 ${seconds}초 기다린다"; sleep "$seconds"
  elif (( LATE > 60 )); then say "  ${1}보다 $((LATE / 60))분 늦었다"; fi
}

annotate() {  # annotate <꼬리표> <글>: Grafana 주석. 실패해도 큐는 계속 간다
  local note
  note=$(python3 -c 'import json, sys, time; print(json.dumps({"time": int(time.time() * 1000), "tags": ["queue", sys.argv[1]], "text": sys.argv[2]}))' "$1" "$2")
  (
    set -a; . "$ENV_FILE"; set +a
    ssh edge-1 "curl -sf -o /dev/null -u 'admin:$GRAFANA_ADMIN_PASSWORD' -H 'Content-Type: application/json' \
      -d '$note' ${GRAFANA_URL:-http://127.0.0.1:3000}/api/annotations" < /dev/null
  ) || say "  (Grafana 주석을 남기지 못했다)"
}

# 역할마다 배포에 쓰는 설정. 같으면 다시 배포하지 않는다(묶음마다 reset 뒤 deploy를 부르므로 대부분 건너뛴다)
role_hash() {
  case $1 in
    app) grep -vE '^(NGINX_|PURCHASE_SERVERS=)' "$ENV_FILE" | sha256sum ;;
    edge) grep -E '^(APP_SERVERS|PURCHASE_SERVERS|NGINX_|ADMIN_CIDRS|LOAD_SERVER|KAFKA_CLUSTER|GRAFANA_ADMIN_PASSWORD)' "$ENV_FILE" | sha256sum ;;
    *) echo "always-$RANDOM" ;;
  esac
}
declare -A deployed=()

split_env() {  # split_env <글>: 앞쪽의 이름=값을 ENVS 배열에, 나머지를 ARGS 배열에
  ENVS=() ARGS=()
  local word
  for word in $1; do
    if [[ ${#ARGS[@]} -eq 0 && $word =~ ^[A-Z_][A-Z0-9_]*= ]]; then ENVS+=("$word"); else ARGS+=("$word"); fi
  done
}

pending_add() { grep -qxF "$1" "$PENDING" 2>/dev/null || echo "$1" >> "$PENDING"; }
pending_del() { [[ -f $PENDING ]] && { grep -vxF "$1" "$PENDING" > "$PENDING.tmp"; mv "$PENDING.tmp" "$PENDING"; }; }

chaos() {  # chaos <글>: 주입을 실행하고 끝내지 않은 주입을 기록한다
  split_env "$1"
  local action=${ARGS[-1]} injection=${ARGS[0]} key="" kv
  # 같은 주입을 가리키는 값(대상 서버와 어긋난 초)만 열쇠에 넣는다. stop에 LATENCY_MS 같은 값은 필요 없다
  for kv in "${ENVS[@]}"; do [[ $kv =~ ^(APP|TARGET|PORT|SKEW)= ]] && key+="$kv "; done
  key+=$injection
  env "${ENVS[@]}" "$ROOT/loadtest/chaos.sh" "${ARGS[@]}" >> "$OUT" 2>&1 || return $?
  if [[ $injection == consumers ]]; then
    pending_add consumers  # 소비자를 켜고 끈 것. reset이 기준값(NOTIFICATION_CONSUME)으로 맞춘다
  elif [[ $action == start ]]; then pending_add "$key"
  else pending_del "$key"; fi
}

reset_state() {
  cat "$BASE" > "$ENV_FILE"
  [[ -s $PENDING ]] || return 0
  local key consume
  while IFS= read -r key; do
    [[ -z $key ]] && continue
    if [[ $key == consumers ]]; then
      consume=$(sed -n 's/^NOTIFICATION_CONSUME=//p' "$BASE" | tr -d '"')
      say "  알림 소비를 기준값($([[ ${consume:-true} == true ]] && echo 켬 || echo 끔))으로"
      "$ROOT/loadtest/chaos.sh" consumers "$([[ ${consume:-true} == true ]] && echo stop || echo start)" >> "$log" 2>&1 \
        && pending_del consumers
    else
      say "  끝내지 않은 주입을 끝낸다: $key"
      split_env "$key"
      env "${ENVS[@]}" "$ROOT/loadtest/chaos.sh" "${ARGS[@]}" stop >> "$log" 2>&1 && pending_del "$key"
    fi
  done < <(cat "$PENDING")
}

# 묶음을 시작할 때마다 디스크를 본다. 사람 없이 며칠 도는 동안 로그나 binlog가 디스크를 채우면 모든 측정이 망가진다.
# 한도(QUEUE_DISK_LIMIT, 기본 90%)를 넘긴 서버가 있으면 큐를 멈춘다. 되돌리기는 runner.sh stop이 한다
disk_guard() {
  local host use full=""
  for host in edge-1 db-1 db-2 mid-1; do
    use=$(ssh "$host" "df --output=pcent / | tail -1 | tr -dc 0-9" < /dev/null 2> /dev/null) || continue
    (( use >= ${QUEUE_DISK_LIMIT:-90} )) && full+=" $host ${use}%"
  done
  if [[ -n $full ]]; then
    say "  디스크가 ${QUEUE_DISK_LIMIT:-90}%를 넘었다:$full. 큐를 멈춘다"
    exit 1
  fi
}

last_testid=""
# 앱을 다시 배포했는지. 막 뜬 JVM은 JIT 컴파일 전이라 높은 부하에서 실패한다(본 가동 A0 3차: 배포 1분 뒤
# 4,600건/초에서 실패 3.13%, p99 8초). 예열(warmup)은 이것이 1일 때만 한다
app_fresh=0
do_cmd() {  # do_cmd <명령> <나머지>. 실패하면 0이 아닌 값을 돌려준다
  local cmd=$1 rest=$2 out status
  case $cmd in
    set) set_env "${rest%%=*}" "${rest#*=}" ;;
    unset) sed -i "/^${rest}=/d" "$ENV_FILE" ;;
    reset) reset_state ;;
    note) export NOTE="$rest, 실행기, 커밋 $revision" ;;
    sleep) sleep "$rest" ;;
    wait) wait ;;
    run)
      if [[ $rest == start\ * ]]; then
        out=$("$ROOT/loadtest/run.sh" $rest 2>&1); status=$?
        printf '%s\n' "$out" >> "$OUT"
        last_testid=$(sed -n 's/^시작: //p' <<< "$out")
        [[ -n $last_testid ]] && say "  시작: $last_testid"
        return $status
      fi
      "$ROOT/loadtest/run.sh" $rest >> "$OUT" 2>&1 ;;
    warmup)
      if (( app_fresh == 0 )); then say "  앱을 다시 배포하지 않아 건너뛴다"; return 0; fi
      app_fresh=0
      NOTE="예열(배포 직후), 실행기, 커밋 $revision" "$ROOT/loadtest/run.sh" $rest >> "$OUT" 2>&1 ;;
    collect)
      [[ -n $last_testid ]] || { say "  가져올 시나리오가 없다"; return 1; }
      # 8시간 기다리는 동안 ssh가 끊길 수 있다(종료 코드 255). 시나리오는 load-1에서 계속 도니 다시 기다린다
      local try
      for try in 1 2 3; do
        "$ROOT/loadtest/run.sh" collect "$last_testid" >> "$OUT" 2>&1; status=$?
        [[ $status == 255 ]] || return $status
        say "  연결이 끊겨 다시 기다린다($try)"; sleep 30
      done
      return $status ;;
    chaos) chaos "$rest" ;;
    sql) "$ROOT/loadtest/sql.sh" $rest >> "$OUT" 2>&1 ;;
    lag) "$ROOT/loadtest/repl-lag.sh" $rest >> "$OUT" 2>&1 ;;
    poll)
      local limit interval inner inner_rest started
      read -r limit interval inner inner_rest <<< "$rest"
      started=$(date +%s)
      until OUT=/dev/null SQL_SAVE=false do_cmd "$inner" "$inner_rest" > /dev/null 2>&1; do
        if (( $(date +%s) - started >= limit )); then say "  ${limit}초 안에 끝나지 않았다"; return 1; fi
        sleep "$interval"
      done
      say "  $(( $(date +%s) - started ))초 만에 통과" ;;
    deploy)
      split_env "$rest"
      local role=${ARGS[0]} hash
      hash=$(role_hash "$role")
      if [[ ${#ENVS[@]} -eq 0 && ${deployed[$role]:-} == "$hash" ]]; then say "  설정이 그대로라 건너뛴다"; return 0; fi
      annotate deploy "deploy $rest 시작"
      if ! env "${ENVS[@]}" "$ROOT/infra/deploy/deploy.sh" "${ARGS[@]}" >> "$log" 2>&1; then
        say "  배포 실패. 큐를 멈춘다. servers.env는 이 줄까지 바뀐 상태다"
        exit 1
      fi
      deployed[$role]=$(role_hash "$role")
      [[ $role == app ]] && app_fresh=1
      annotate deploy "deploy $rest 끝" ;;
    *) say "  모르는 명령: $cmd. 큐를 멈춘다"; exit 1 ;;
  esac
}

say "큐 시작: $plan (커밋 $revision)"
# 계획은 3번으로 읽고 명령의 표준 입력은 비운다. 표준 입력을 읽는 ssh가 계획의 남은 줄을 먹지 않게 하기 위해서다
exec < /dev/null
line_no=0 skipping=false
while IFS= read -r line <&3 || [[ -n $line ]]; do
  line_no=$((line_no + 1))
  line=${line%%#*}
  read -r cmd rest <<< "$line"
  [[ -z ${cmd:-} ]] && continue
  if [[ $cmd == at ]]; then
    skipping=false
    read -r when late_word late_min <<< "$rest"
    say "[$line_no] at $rest"
    wait_until "$when"
    if [[ ${late_word:-} == late ]] && (( LATE > late_min * 60 )); then
      say "  ${late_min}분보다 늦어 이 묶음을 건너뛴다"
      skipping=true
    fi
    continue
  fi
  $skipping && continue
  say "[$line_no] $cmd $rest"
  case $cmd in
    block) disk_guard; annotate block "$rest"; say "=== 묶음 $rest ===" ;;
    bg) read -r inner inner_rest <<< "$rest"; do_cmd "$inner" "$inner_rest" & ;;
    *) do_cmd "$cmd" "$rest" || say "  실패(종료 코드 $?). 다음으로 간다" ;;
  esac
done 3< "$plan"
wait
say "큐 끝"
