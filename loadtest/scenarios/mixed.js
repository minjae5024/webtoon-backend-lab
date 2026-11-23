// 실제 이용에 가까운 섞인 트래픽. 개선 전후 비교가 아니라 전체 구성의 기준 처리량과 장애 주입의 배경 트래픽으로 쓴다.
//   RATE (기본 500), DURATION (기본 10m)
import exec from 'k6/execution';
import { ids, pick, randomMember, call, get } from '../lib/common.js';

export const options = {
  discardResponseBodies: true,
  scenarios: {
    mixed: {
      executor: 'constant-arrival-rate', rate: Number(__ENV.RATE || 500), timeUnit: '1s',
      duration: __ENV.DURATION || '10m', preAllocatedVUs: 100, maxVUs: 2000,
    },
  },
};

export default function () {
  const r = Math.random();
  const member = randomMember();
  const episode = pick(ids.freeEpisodes);
  if (r < 0.20) get(`/series?page=${Math.floor(Math.random() * 5)}`, '/series');
  else if (r < 0.35) get(`/series/${pick(ids.series)}/episodes`, '/series/{id}/episodes');
  else if (r < 0.45) get('/updates/today', '/updates/today');
  else if (r < 0.75) get(`/episodes/${episode}`, '/episodes/{id}', { member });
  else if (r < 0.82) get(`/episodes/${episode}/comments`, '/episodes/{id}/comments');
  else if (r < 0.87) get('/rankings/realtime', '/rankings/realtime');
  else if (r < 0.90) get('/search/mood?q=%EC%9E%94%EC%9E%94%ED%95%9C', '/search/mood');
  else if (r < 0.95) call('POST', `/episodes/${episode}/like`, 'POST /episodes/{id}/like', { member });
  else if (r < 0.98) call('POST', `/episodes/${episode}/comments`, 'POST /episodes/{id}/comments', {
    member, body: { content: '다음 화가 기다려진다' }, expect: [201],
  });
  else call('POST', `/episodes/${pick(ids.paidEpisodes)}/purchase`, 'POST /episodes/{id}/purchase', {
    // 멱등키는 영문, 숫자, -, _ 64자 이내
    member: pick(ids.richMembers), headers: { 'Idempotency-Key': `mixed-${exec.vu.idInTest}-${exec.scenario.iterationInTest}-${Date.now()}` },
    expect: [201, 402, 409],
  });
}
