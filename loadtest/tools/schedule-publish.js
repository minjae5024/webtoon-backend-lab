// 정시 공개를 22:00이 아닌 시각에도 재현한다(실험 A1). run.sh schedule-publish가 부른다.
// 다음 정각(또는 AT)에 공개할 회차를 작품마다 하나씩 COUNT개 등록한다. 공개 시각은 정각만 받는다.
//   COUNT (기본 100)   등록할 회차 수. full 데이터의 금요일 22:00 동시 공개가 101개다
//   AT (기본 다음 정각) 공개 시각, ISO UTC (예: 2026-11-27T05:00:00Z)
//   PRICE (기본 300)   회차 가격. 새 회차는 대부분 유료다
import exec from 'k6/execution';
import { ids, call } from '../lib/common.js';

const COUNT = Number(__ENV.COUNT || 100);
const PRICE = Number(__ENV.PRICE || 300);

function nextHour() {
  const d = new Date();
  d.setUTCMinutes(0, 0, 0);
  d.setUTCHours(d.getUTCHours() + 1);
  return d.toISOString().replace('.000Z', 'Z');
}
const AT = __ENV.AT || nextHour();
// 시각마다 다른 작품을 고르도록 시작 위치를 시각으로 정한다
const offset = (Date.parse(AT) / 3600000) * 37;

export const options = {
  scenarios: { register: { executor: 'shared-iterations', vus: 5, iterations: COUNT, maxDuration: '2m' } },
  thresholds: { checks: ['rate==1'] },
};

export function setup() {
  if (COUNT > ids.series.length) throw new Error(`작품이 ${ids.series.length}개뿐이다`);
  console.log(`공개 시각 ${AT}, 회차 ${COUNT}개`);
}

export default function () {
  const i = exec.scenario.iterationInTest;
  const seriesId = ids.series[(offset + i) % ids.series.length];
  call('POST', '/admin/episodes', 'POST /admin/episodes', {
    body: { seriesId, title: `정시 공개 실험 ${AT}`, price: PRICE, publishAt: AT }, expect: [201],
  });
}
