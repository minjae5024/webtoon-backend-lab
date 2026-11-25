// 실험 C1. 쓴 직후 바로 읽으면 내가 쓴 것이 보이는가. 쓰기는 원본, 읽기는 대부분 복제본으로 간다.
//
// 두 흐름을 같은 비율로 돌린다.
//   purchase  유료 회차를 사고 바로 그 회차를 연다. 구매 여부는 원본에서 확인하도록 만들었으므로 402가 없어야 한다
//   comment   댓글을 쓰고 바로 그 댓글 하나만 목록에서 찾는다. 목록은 복제본에서 읽으므로 복제가 늦으면 안 보인다
// 안 보이면 RETRY_MS(기본 20)마다 다시 확인해 보일 때까지 걸린 시간을 잰다(최대 5초).
//   RATE (기본 40)  초당 반복 수. 흐름 하나씩 번갈아
//   DURATION (기본 2m)
// 지표: write_read_stale{flow} 첫 읽기에서 안 보인 비율, write_read_visible_ms{flow} 쓰기 응답부터 보일 때까지
// 복제 지연을 키우려면 쓰기 부하를 함께 돌린다(예: VIEW_COUNT_MODE=direct로 배포하고 run.sh start views-likes).
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Rate, Trend } from 'k6/metrics';
import exec from 'k6/execution';
import { BASE, ids, pick, randomMember } from '../lib/common.js';

const RETRY_MS = Number(__ENV.RETRY_MS || 20);
const LIMIT_MS = 5000;
const stale = new Rate('write_read_stale');
const visible = new Trend('write_read_visible_ms', true);

export const options = {
  discardResponseBodies: true,
  scenarios: {
    writeRead: {
      executor: 'constant-arrival-rate', rate: Number(__ENV.RATE || 40), timeUnit: '1s',
      duration: __ENV.DURATION || '2m', preAllocatedVUs: 50, maxVUs: 500,
    },
  },
  // 흐름별 값이 요약에 남도록 항상 통과하는 기준을 건다
  thresholds: {
    'write_read_stale{flow:purchase}': ['rate>=0'], 'write_read_stale{flow:comment}': ['rate>=0'],
    'write_read_visible_ms{flow:purchase}': ['max>=0'], 'write_read_visible_ms{flow:comment}': ['max>=0'],
  },
};

const headers = (member, extra = {}) => ({ 'X-Member-Id': String(member), ...extra });

/** 보일 때까지 다시 읽는다. 처음부터 보였으면 true */
function waitVisible(flow, started, read) {
  let first = true;
  while (Date.now() - started < LIMIT_MS) {
    if (read()) {
      stale.add(!first, { flow });
      visible.add(Date.now() - started, { flow });
      return;
    }
    first = false;
    sleep(RETRY_MS / 1000);
  }
  stale.add(true, { flow });
  visible.add(LIMIT_MS, { flow });
}

function purchaseThenRead() {
  const member = pick(ids.richMembers);
  const episode = pick(ids.paidEpisodes);
  const key = `wr-${exec.vu.idInTest}-${exec.scenario.iterationInTest}`;
  const bought = http.post(`${BASE}/episodes/${episode}/purchase`, null, {
    headers: headers(member, { 'Idempotency-Key': key }), tags: { name: 'POST /episodes/{id}/purchase' },
    responseCallback: http.expectedStatuses(201, 402, 409),
  });
  // 잔액 부족이나 이미 산 회차는 이 실험의 대상이 아니다
  if (bought.status !== 201) return;
  const started = Date.now();
  waitVisible('purchase', started, () => http.get(`${BASE}/episodes/${episode}`, {
    headers: headers(member), tags: { name: '/episodes/{id}' }, responseCallback: http.expectedStatuses(200, 402),
  }).status === 200);
}

function commentThenRead() {
  const member = randomMember();
  const episode = pick(ids.freeEpisodes);
  const created = http.post(`${BASE}/episodes/${episode}/comments`, JSON.stringify({ content: '방금 쓴 댓글이 보이나' }), {
    headers: headers(member, { 'Content-Type': 'application/json' }), tags: { name: 'POST /episodes/{id}/comments' },
    responseType: 'text',
  });
  if (!check(created, { 'POST /episodes/{id}/comments 201': (r) => r.status === 201 })) return;
  const id = created.json('id');
  const started = Date.now();
  // beforeId=id+1, size=1이면 내 댓글 하나만 돌아온다
  waitVisible('comment', started, () => {
    const res = http.get(`${BASE}/episodes/${episode}/comments?beforeId=${id + 1}&size=1`, {
      tags: { name: '/episodes/{id}/comments' }, responseType: 'text',
    });
    return res.status === 200 && res.json('0.id') === id;
  });
}

export default function () {
  if (exec.scenario.iterationInTest % 2 === 0) purchaseThenRead();
  else commentThenRead();
}
