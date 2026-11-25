// 한계 지점 찾기 (실험 A0, B1). mixed와 같은 요청 구성을 계단처럼 올린다.
//   START_RPS (기본 200)   첫 단계의 초당 요청 수
//   STEP_RPS (기본 200)    단계마다 늘리는 양
//   STEPS (기본 10)        단계 수
//   HOLD (기본 60)         단계마다 유지하는 초. 앞의 RAMP(기본 10)초 동안 다음 단계로 올라간다
//   STOP_ON_FAIL (기본 true)  누적 실패율 5% 또는 누적 p95 2초를 30초 넘게 넘으면 멈춘다
//
// 요청마다 step 꼬리표(1, 2, ... 또는 오르는 중이면 ramp)를 붙인다. 단계별 처리량, 실패율, 응답 시간이
// k6 요약에 따로 남고(summarize.py가 표로 만든다), Prometheus에서도 step으로 나눠 볼 수 있다.
import exec from 'k6/execution';
import { mixedRequest } from '../lib/mix.js';

const START = Number(__ENV.START_RPS || 200);
const STEP = Number(__ENV.STEP_RPS || 200);
const STEPS = Number(__ENV.STEPS || 10);
const HOLD = Number(__ENV.HOLD || 60);
const RAMP = Number(__ENV.RAMP || 10);
const STOP = (__ENV.STOP_ON_FAIL || 'true') === 'true';

const stages = [];
for (let i = 0; i < STEPS; i++) {
  const target = START + STEP * i;
  stages.push({ target, duration: `${RAMP}s` }, { target, duration: `${HOLD}s` });
}

// 단계별 값이 요약에 남도록 단계마다 항상 통과하는 기준을 건다
const thresholds = {};
for (let i = 1; i <= STEPS; i++) {
  thresholds[`http_reqs{step:${i}}`] = ['count>=0'];
  thresholds[`http_req_failed{step:${i}}`] = ['rate>=0'];
  thresholds[`http_req_duration{step:${i}}`] = ['max>=0'];
}
if (STOP) {
  thresholds.http_req_failed = [{ threshold: 'rate<0.05', abortOnFail: true, delayAbortEval: '30s' }];
  thresholds.http_req_duration = [{ threshold: 'p(95)<2000', abortOnFail: true, delayAbortEval: '30s' }];
}

export const options = {
  discardResponseBodies: true,
  scenarios: {
    ramp: {
      executor: 'ramping-arrival-rate', startRate: 0, timeUnit: '1s', stages,
      preAllocatedVUs: 200, maxVUs: Number(__ENV.MAX_VUS || 4000),
    },
  },
  thresholds,
};

export default function () {
  const elapsed = exec.instance.currentTestRunDuration / 1000;
  const period = RAMP + HOLD;
  const index = Math.floor(elapsed / period);
  exec.vu.tags.step = elapsed % period < RAMP || index >= STEPS ? 'ramp' : String(index + 1);
  mixedRequest();
}
