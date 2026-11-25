// 실제 이용에 가까운 섞인 요청 한 건. mixed(고정 부하)와 ramp(단계적 증가)가 같은 구성을 쓴다.
import exec from 'k6/execution';
import { ids, pick, randomMember, call, get } from './common.js';

export function mixedRequest() {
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
