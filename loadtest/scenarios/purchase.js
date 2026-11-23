// 문제 3. 유료 회차 구매: 동시 요청에서 중복 결제와 잔액 오류가 없는가, 차감 방식마다 처리량은 어떤가.
//   MODE=realistic   현실적 경합(기본). 반복마다 회원 한 명이 서로 다른 회차 2~5개를 동시에 산다. 여러 회원이 병렬로 돈다
//   MODE=contention  인위적 고경합. 반복마다 회원 한 명의 지갑에 서로 다른 회차 구매 BURST건(기본 100)을 한꺼번에 보낸다
//   MODE=duplicate   같은 멱등키로 같은 구매를 동시에 두 번 보낸다. 두 번째는 재생이거나 처리 중 충돌(409)이어야 한다
//   RATE      초당 반복 수 (기본 realistic 100, contention 2, duplicate 50)
//   DURATION  지속 시간 (기본 2m)
// 차감 방식(PURCHASE_LOCK: none, pessimistic, optimistic, conditional)을 바꿔 배포한 뒤 같은 조건으로 돌린다.
// 끝난 뒤 `loadtest/run.sh verify-purchases`로 잔액과 원장을 점검한다. none이면 어긋나는 것이 정상이다.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';
import { BASE, ids, pick } from '../lib/common.js';

const MODE = __ENV.MODE || 'realistic';
const BURST = Number(__ENV.BURST || 100);
const DEFAULT_RATE = { realistic: 100, contention: 2, duplicate: 50 }[MODE];
if (!DEFAULT_RATE) throw new Error(`MODE는 realistic, contention, duplicate 중 하나다: ${MODE}`);

// 업무상 정상인 결과: 성공, 잔액 부족(402), 이미 구매·지갑 경합·처리 중(409)
const EXPECTED = [201, 402, 409];
const outcomes = new Counter('purchase_outcomes');
const doubleCharges = new Counter('purchase_double_charges');

export const options = {
  discardResponseBodies: true,
  // http.batch는 기본으로 호스트당 6개까지만 동시에 보낸다. 한 지갑에 BURST건을 정말 동시에 보내려면 늘려야 한다
  batch: Math.max(BURST, 20),
  batchPerHost: Math.max(BURST, 20),
  scenarios: {
    purchase: {
      executor: 'constant-arrival-rate', rate: Number(__ENV.RATE || DEFAULT_RATE), timeUnit: '1s',
      duration: __ENV.DURATION || '2m', preAllocatedVUs: 50, maxVUs: 1000,
    },
  },
};

function request(member, episode, key, name) {
  return {
    method: 'POST', url: `${BASE}/episodes/${episode}/purchase`, body: null,
    params: {
      headers: { 'X-Member-Id': String(member), 'Idempotency-Key': key },
      tags: { name }, responseCallback: http.expectedStatuses(...EXPECTED),
    },
  };
}

/** 서로 다른 유료 회차 n개 */
function distinctEpisodes(n) {
  const chosen = new Set();
  while (chosen.size < Math.min(n, ids.paidEpisodes.length)) chosen.add(pick(ids.paidEpisodes));
  return [...chosen];
}

function record(responses) {
  for (const r of responses) {
    outcomes.add(1, { status: String(r.status) });
    check(r, { 'purchase 201|402|409': (res) => EXPECTED.includes(res.status) });
  }
}

export default function () {
  // 멱등키는 영문, 숫자, -, _ 64자 이내
  const prefix = `${MODE}-${exec.vu.idInTest}-${exec.scenario.iterationInTest}-${Date.now()}`;
  if (MODE === 'duplicate') {
    const req = request(pick(ids.richMembers), pick(ids.paidEpisodes), prefix, 'purchase duplicate');
    const [a, b] = http.batch([req, req]);
    record([a, b]);
    // 둘 다 201인데 어느 쪽도 재생이 아니면 같은 요청이 두 번 결제된 것이다
    const replayed = [a, b].some((r) => r.headers['Idempotent-Replayed'] === 'true');
    if (a.status === 201 && b.status === 201 && !replayed) doubleCharges.add(1);
    return;
  }
  const member = MODE === 'contention'
    ? ids.richMembers[exec.scenario.iterationInTest % ids.richMembers.length]
    : pick(ids.richMembers);
  const count = MODE === 'contention' ? BURST : 2 + Math.floor(Math.random() * 4);
  const name = MODE === 'contention' ? 'purchase contention' : 'purchase realistic';
  record(http.batch(distinctEpisodes(count).map((episode, i) => request(member, episode, `${prefix}-${i}`, name))));
}
