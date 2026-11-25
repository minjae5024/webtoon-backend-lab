// 실제 이용에 가까운 섞인 트래픽. 개선 전후 비교가 아니라 전체 구성의 기준 처리량과 장애 주입의 배경 트래픽으로 쓴다.
//   RATE (기본 500), DURATION (기본 10m)
// 밤새 돌리는 장시간 측정(E2)은 run.sh start로 띄워 PC와 떼어 놓는다.
import { mixedRequest } from '../lib/mix.js';

export const options = {
  discardResponseBodies: true,
  scenarios: {
    mixed: {
      executor: 'constant-arrival-rate', rate: Number(__ENV.RATE || 500), timeUnit: '1s',
      duration: __ENV.DURATION || '10m', preAllocatedVUs: 100, maxVUs: Number(__ENV.MAX_VUS || 2000),
    },
  },
};

export default mixedRequest;
