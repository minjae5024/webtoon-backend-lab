// 문제 2. 조회수·좋아요 집계: 인기 회차 몇 개에 조회와 좋아요가 몰릴 때 쓰기가 버티는가.
//   RATE      초당 요청 수 (기본 1000)
//   DURATION  지속 시간 (기본 3m)
//   HOT_SHARE 인기 회차(hotEpisodes 20개)로 가는 비율 (기본 0.8)
// 조회수 방식(VIEW_COUNT_MODE: direct, redis, memory)을 바꿔 배포한 뒤 같은 조건으로 돌린다.
import { ids, pick, randomMember, call, get } from '../lib/common.js';

const HOT = Number(__ENV.HOT_SHARE || 0.8);

export const options = {
  discardResponseBodies: true,
  scenarios: {
    traffic: {
      executor: 'constant-arrival-rate', rate: Number(__ENV.RATE || 1000), timeUnit: '1s',
      duration: __ENV.DURATION || '3m', preAllocatedVUs: 100, maxVUs: 2000,
    },
  },
};

export default function () {
  const episode = Math.random() < HOT ? pick(ids.hotEpisodes) : pick(ids.freeEpisodes);
  const member = randomMember();
  const r = Math.random();
  if (r < 0.85) get(`/episodes/${episode}`, '/episodes/{id}', { member });
  else if (r < 0.95) call('POST', `/episodes/${episode}/like`, 'POST /episodes/{id}/like', { member });
  else call('DELETE', `/episodes/${episode}/like`, 'DELETE /episodes/{id}/like', { member });
}
