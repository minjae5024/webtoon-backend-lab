#!/usr/bin/env bash
# 실험 계획을 사용자 PC 대신 edge-1에서 돌린다. 계획을 넘긴 뒤에는 PC를 꺼도 측정이 계속 돈다. 사용자 PC에서 실행한다.
# (docs/adr/0016-실험-실행기를-edge-1에-둔다.md)
#
#   infra/deploy/runner.sh setup             # 서버를 만들고 배포한 뒤 한 번. edge-1에 배포용 키, ssh 설정, 저장소 사본을 둔다
#   infra/deploy/runner.sh start <계획 파일>  # 사본과 servers.env를 맞추고 계획(loadtest/queue.sh)을 edge-1에서 돌린다
#   infra/deploy/runner.sh status            # 도는지, 지금 묶음, 로그 끝
#   infra/deploy/runner.sh collect           # edge-1의 결과를 PC의 loadtest/results/runner/로 가져온다
#   infra/deploy/runner.sh stop              # 멈추고 되돌린다: 끝내지 않은 장애 주입, 실험 SQL, 설정(servers.env 기본값으로 배포)
#   infra/deploy/runner.sh teardown          # 키와 사본, servers.env 사본을 지운다(반납 전)
#
# edge-1은 /root/.ssh/serial_runner 키로 모든 서버에 root로 들어간다. 키는 edge-1에서 만들고 밖으로 내보내지 않는다.
# servers.env 사본은 root만 읽는다(600). 계획이 도는 동안 PC의 deploy.sh, chaos.sh, run.sh는 막힌다(runner-guard.sh).
# 계획이 servers.env를 바꾸는 것은 edge-1의 사본뿐이다. PC의 servers.env는 그대로 기본값이다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
ENV_FILE=${SERVERS_ENV:-$ROOT/infra/deploy/servers.env}
[[ -f "$ENV_FILE" ]] || { echo "servers.env가 없다" >&2; exit 1; }
set -a; . "$ENV_FILE"; set +a
DIR=/opt/serial/runner
REPO=$DIR/repo
export COPYFILE_DISABLE=1

# 로컬 예행(infra/deploy/rehearsal)에서는 ssh가 가짜라 edge-1이 이 장비다. 키와 ssh 설정을 건너뛰고 systemd 대신 nohup으로 띄운다
rehearsal=false
[[ $(command -v ssh) == */rehearsal/fakebin/ssh ]] && rehearsal=true

servers() {  # deploy.sh의 servers()와 같은 목록
  printf '%s\n' "edge-1 127.0.0.1" "mid-1 10.10.1.31" "db-1 10.10.1.21" "db-2 10.10.1.22"
  local index=1 ip
  for ip in $APP_SERVERS; do echo "app-$index $ip"; index=$((index + 1)); done
  [[ ${LOAD_SERVER:-false} == true ]] && echo "load-1 10.10.1.41"
  [[ ${KAFKA_CLUSTER:-false} == true ]] && printf '%s\n' "kafka-1 10.10.1.51" "kafka-2 10.10.1.52" "kafka-3 10.10.1.53"
  return 0
}

running() {  # 큐가 돌고 있으면 0
  ssh edge-1 "p=\$(cat $DIR/queue.pid 2> /dev/null) && kill -0 \"\$p\" 2> /dev/null" < /dev/null
}

sync_repo() {
  # 실행기에 필요한 것만 보낸다. 앱 소스, Terraform(상태 파일), 문서, 결과, 예행 작업 폴더, 비밀 값 파일은 빼고
  local revision
  revision=$(git -C "$ROOT" rev-parse --short HEAD 2> /dev/null || echo unknown)
  [[ -z $(git -C "$ROOT" status --porcelain -- loadtest infra/deploy infra/compose 2> /dev/null) ]] || revision="$revision+수정"
  tar -C "$ROOT" --exclude=./app --exclude=./.git --exclude=./docs --exclude=./tools --exclude=./backup \
    --exclude=./infra/terraform --exclude=./infra/deploy/rehearsal --exclude=./loadtest/results --exclude=./loadtest/data \
    --exclude='./infra/deploy/servers.env*' --exclude="._*" --exclude=.DS_Store -cf - . \
    | ssh edge-1 "mkdir -p $REPO/loadtest/results && tar -C $REPO -xf - && echo '$revision' > $REPO/REVISION"
  ssh edge-1 "umask 077 && cat > $REPO/infra/deploy/servers.env" < "$ENV_FILE"
  echo "  저장소 사본과 servers.env를 맞췄다 (커밋 $revision)"
}

# 실행기로 큐를 돌린다. 끝날 때까지 기다리지 않는다
launch() {  # launch <edge-1의 계획 파일>
  if $rehearsal; then
    ssh edge-1 "cd $REPO && env -u SERVERS_ENV SERIAL_RUNNER=1 QUEUE_PID_FILE=$DIR/queue.pid \
      setsid nohup loadtest/queue.sh $1 > $DIR/queue.out 2>&1 < /dev/null &"
  else
    ssh edge-1 "systemctl reset-failed serial-runner 2> /dev/null; systemd-run --quiet --unit serial-runner --collect \
      -p WorkingDirectory=$REPO --setenv=HOME=/root --setenv=SERIAL_RUNNER=1 --setenv=QUEUE_PID_FILE=$DIR/queue.pid \
      $REPO/loadtest/queue.sh $1" < /dev/null
  fi
}

case ${1:-} in
setup)
  # 도는 동안 사본을 덮어쓰면 bash가 읽고 있는 queue.sh가 바뀐다
  if running; then echo "실행기가 돌고 있다. 먼저 $0 stop" >&2; exit 1; fi
  if $rehearsal; then
    echo "예행: 키와 ssh 설정은 건너뛴다"
  else
    pub=$(ssh edge-1 "install -d -m 700 /root/.ssh && { [ -f /root/.ssh/serial_runner ] || \
      ssh-keygen -q -t ed25519 -N '' -C serial-runner -f /root/.ssh/serial_runner; } && cat /root/.ssh/serial_runner.pub" < /dev/null)
    # ssh 설정: 서버 이름을 사설 IP로. 처음 보는 호스트 키는 받아들인다(VPC 안의 고정 IP다)
    config=""
    while read -r name ip; do config+="Host $name"$'\n'"  HostName $ip"$'\n'; done < <(servers)
    config+="Host *"$'\n'"  User root"$'\n'"  IdentityFile /root/.ssh/serial_runner"$'\n'"  IdentitiesOnly yes"$'\n'
    config+="  StrictHostKeyChecking accept-new"$'\n'"  UserKnownHostsFile /root/.ssh/known_hosts_runner"$'\n'
    config+="  BatchMode yes"$'\n'"  ConnectTimeout 10"$'\n'"  ServerAliveInterval 30"$'\n'
    printf '%s' "$config" | ssh edge-1 "umask 077 && cat > /root/.ssh/config"
    while read -r name _; do
      ssh "$name" "install -d -m 700 /root/.ssh && touch /root/.ssh/authorized_keys && \
        { grep -qF '$pub' /root/.ssh/authorized_keys || echo '$pub' >> /root/.ssh/authorized_keys; }" < /dev/null
      echo "  키 등록: $name"
    done < <(servers)
    # edge-1에서 모든 서버에 들어가지는지 본다
    while read -r name _; do
      ssh edge-1 "ssh $name true" < /dev/null && echo "  edge-1 → $name 접속 확인" || { echo "  edge-1 → $name 접속 실패" >&2; exit 1; }
    done < <(servers)
  fi
  ssh edge-1 "install -d -m 700 $DIR" < /dev/null
  sync_repo
  echo "준비 끝. 다음: $0 start <계획 파일>"
  ;;
start)
  plan=${2:?계획 파일. loadtest/plans/auto.py로 만든다}
  if running; then echo "이미 돌고 있다. $0 status 로 보고, 바꾸려면 $0 stop 뒤에 다시 start" >&2; exit 1; fi
  "$ROOT/loadtest/queue.sh" --check "$plan"
  sync_repo
  remote_plan=$DIR/plans/$(date -u +%Y%m%dT%H%M%SZ)-$(basename "$plan")
  ssh edge-1 "mkdir -p $DIR/plans && cat > $remote_plan" < "$plan"
  launch "$remote_plan"
  sleep 3
  running && echo "실행기 시작: $(basename "$remote_plan"). 상태는 $0 status" || { echo "시작하지 못했다" >&2; "$0" status; exit 1; }
  ;;
status)
  if running; then echo "상태: 도는 중"; else echo "상태: 멈춤"; fi
  ssh edge-1 "cd $REPO/loadtest/results 2> /dev/null || exit 0
    log=\$(ls -t *-queue.log 2> /dev/null | head -1); [ -n \"\$log\" ] || { echo '큐 기록 없음'; exit 0; }
    echo \"큐 기록: \$log\"
    grep -m1 '큐 시작' \"\$log\"
    echo \"시작한 묶음 \$(grep -c '=== 묶음' \"\$log\")개, 지금(마지막): \$(grep '=== 묶음' \"\$log\" | tail -1 | sed 's/.*=== 묶음 //; s/ ===//')\"
    echo \"건너뛴 묶음 \$(grep -c '건너뛴다$' \"\$log\")개, 실패한 줄 \$(grep -c '실패(종료 코드' \"\$log\")개\"
    [ -s queue.pending ] && echo \"끝내지 않은 주입: \$(paste -sd, queue.pending)\"
    echo '--- 로그 끝 ---'
    grep -E '^[0-9]{4}-' \"\$log\" | tail -${LINES_TAIL:-15}" < /dev/null
  # 디스크 사용률. 큐는 90%를 넘으면 멈춘다
  disk=""
  for host in edge-1 db-1 db-2 mid-1 load-1; do
    disk+=" $host $(ssh "$host" "df --output=pcent / | tail -1 | tr -d ' '" < /dev/null 2> /dev/null || echo '?')"
  done
  echo "디스크:$disk"
  ;;
collect)
  mkdir -p "$ROOT/loadtest/results/runner"
  ssh edge-1 "tar -C $REPO/loadtest/results -cf - ." < /dev/null | tar -C "$ROOT/loadtest/results/runner" -xf -
  echo "가져왔다: loadtest/results/runner/ ($(ls "$ROOT/loadtest/results/runner" | wc -l)개 파일)"
  ;;
stop)
  if running; then
    if $rehearsal; then
      ssh edge-1 "kill -- -\$(cat $DIR/queue.pid)" < /dev/null || true
    else
      ssh edge-1 "systemctl stop serial-runner" < /dev/null
    fi
    ssh edge-1 "rm -f $DIR/queue.pid" < /dev/null
    echo "큐를 멈췄다"
  else
    echo "큐는 이미 멈춰 있다. 되돌리기만 한다"
  fi
  # 큐가 띄운 k6가 load-1에서 계속 돌지 않게 한다
  ssh load-1 "docker ps -q --filter ancestor=grafana/k6:2.4.0 | xargs -r docker rm -f > /dev/null" < /dev/null || true
  # PC의 servers.env(기본값)를 다시 보내고 되돌리기 계획을 끝날 때까지 돌린다
  sync_repo
  ssh edge-1 "cd $REPO && env -u SERVERS_ENV SERIAL_RUNNER=1 loadtest/queue.sh loadtest/plans/restore.txt" < /dev/null
  # head는 여섯 줄 뒤 파이프를 닫아 status가 SIGPIPE(141)로 끝나고, pipefail 때문에 stop도 141로 끝났다. sed는 끝까지 읽는다
  "$0" status | sed -n 1,6p
  ;;
teardown)
  if running; then echo "돌고 있다. 먼저 $0 stop" >&2; exit 1; fi
  "$0" collect
  if ! $rehearsal; then
    pub=$(ssh edge-1 "cat /root/.ssh/serial_runner.pub 2> /dev/null" < /dev/null || true)
    if [[ -n $pub ]]; then
      while read -r name _; do
        ssh "$name" "grep -vF '$pub' /root/.ssh/authorized_keys > /root/.ssh/ak.tmp; cat /root/.ssh/ak.tmp > /root/.ssh/authorized_keys; rm -f /root/.ssh/ak.tmp" < /dev/null || true
      done < <(servers)
    fi
    ssh edge-1 "rm -f /root/.ssh/serial_runner /root/.ssh/serial_runner.pub /root/.ssh/config /root/.ssh/known_hosts_runner" < /dev/null
  fi
  ssh edge-1 "rm -rf $DIR" < /dev/null
  echo "실행기를 지웠다"
  ;;
*)
  echo "사용법: $0 setup | start <계획 파일> | status | collect | stop | teardown" >&2; exit 1 ;;
esac
