# edge-1의 실행기(infra/deploy/runner.sh)가 계획을 돌리는 동안 PC에서 서버를 바꾸지 않게 막는다.
# deploy.sh, chaos.sh, run.sh가 불러 쓴다. 실행기 자신은 SERIAL_RUNNER=1로 돌아 막히지 않는다.
# 꼭 해야 하면 RUNNER_GUARD=off를 앞에 붙인다(실행기가 돌리는 측정이 흐트러진다).
runner_guard() {
  [[ -n ${SERIAL_RUNNER:-} || ${RUNNER_GUARD:-on} == off ]] && return 0
  local probe='p=$(cat /opt/serial/runner/queue.pid 2> /dev/null) && kill -0 "$p" 2> /dev/null'
  local wrap=()
  command -v timeout > /dev/null && wrap=(timeout 20)
  # edge-1에 닿지 않으면(아직 만들기 전 등) 막지 않는다
  if "${wrap[@]}" ssh edge-1 "$probe" < /dev/null 2> /dev/null; then
    echo "edge-1의 실행기가 계획을 돌리는 중이다. 상태는 infra/deploy/runner.sh status, 멈추려면 runner.sh stop" >&2
    echo "(그래도 실행하려면 RUNNER_GUARD=off를 앞에 붙인다)" >&2
    exit 1
  fi
}
