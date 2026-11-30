// 시나리오가 함께 쓰는 설정과 도구.
// 대상 ID는 bin/fetch-ids.sh가 만든 data/ids.json에서 읽는다(복제본에서 뽑는다).
import http from 'k6/http';
import { check } from 'k6';
import { SharedArray } from 'k6/data';

export const BASE = __ENV.BASE_URL || 'http://10.10.0.11';

const IDS_PATH = __ENV.IDS_FILE || '../data/ids.json';
const raw = () => JSON.parse(open(IDS_PATH));

// 큰 배열은 가상 사용자마다 복사하지 않도록 SharedArray로 읽는다
// 예전에 뽑은 ids.json에 없는 이름은 빈 배열로 둔다
const shared = (name) => new SharedArray(name, () => raw()[name] || []);
export const ids = {
  series: shared('series'),
  freeEpisodes: shared('freeEpisodes'),
  hotEpisodes: shared('hotEpisodes'),
  paidEpisodes: shared('paidEpisodes'),
  richMembers: shared('richMembers'),
  upcomingEpisodes: shared('upcomingEpisodes'),
  upcomingSpread: shared('upcomingSpread'),
};
const meta = raw();
export const memberMax = meta.memberMax;
export const upcomingAt = meta.upcomingAt;

export const pick = (arr) => arr[Math.floor(Math.random() * arr.length)];
export const randomMember = () => 1 + Math.floor(Math.random() * memberMax);

/** name 꼬리표에 경로 틀을 넣어 회차 번호마다 지표가 갈라지지 않게 한다. */
export function call(method, path, name, { member, headers = {}, body = null, expect = [200], keepBody = false } = {}) {
  const h = { ...headers };
  if (member) h['X-Member-Id'] = String(member);
  if (body) h['Content-Type'] = 'application/json';
  const res = http.request(method, BASE + path, body ? JSON.stringify(body) : null, {
    headers: h,
    tags: { name },
    responseType: keepBody ? 'text' : 'none',
    // 업무상 정상인 4xx(구매 전 402, 이미 구매 409 등)는 http_req_failed에 넣지 않는다
    responseCallback: http.expectedStatuses(...expect),
  });
  check(res, { [`${name} ${expect.join('|')}`]: (r) => expect.includes(r.status) });
  return res;
}

export const get = (path, name, opts) => call('GET', path, name, opts);
