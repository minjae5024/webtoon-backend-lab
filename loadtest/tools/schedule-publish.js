// 정시 공개를 22:00이 아닌 시각에도 재현한다(실험 A1). run.sh schedule-publish가 부른다.
// 다음 정각(또는 AT)에 공개할 회차를 작품마다 하나씩 COUNT개 등록한다.
//   COUNT (기본 100)   등록할 회차 수. full 데이터의 금요일 22:00 동시 공개가 101개다
//   AT (기본 다음 정각) 첫 공개 시각, ISO UTC (예: 2026-11-27T05:00:00Z). 분 단위면 된다(ADR 0017)
//   SPREAD_MIN (기본 0) 0이면 모두 AT에 공개한다(일제 공개, 측정 때의 가정).
//                       N이면 AT부터 N분 동안 1분 간격으로 흩어 공개한다(작품마다 공개 시각이 다른 경우)
//   PRICE (기본 300)   회차 가격. 새 회차는 대부분 유료다
// 앱은 공개 2분 전까지만 등록을 받는다(ADR 0017). 그보다 늦으면 등록이 400으로 실패한다.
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
const SPREAD_MIN = Number(__ENV.SPREAD_MIN || 0);
const publishAt = (i) => SPREAD_MIN > 0
  ? new Date(Date.parse(AT) + (i % SPREAD_MIN) * 60_000).toISOString().replace('.000Z', 'Z')
  : AT;
// 시각마다 다른 작품을 고르도록 시작 위치를 시각으로 정한다
const offset = (Date.parse(AT) / 3600000) * 37;

export const options = {
  scenarios: { register: { executor: 'shared-iterations', vus: 5, iterations: COUNT, maxDuration: '2m' } },
  thresholds: { checks: ['rate==1'] },
};

export function setup() {
  if (COUNT > ids.series.length) throw new Error(`작품이 ${ids.series.length}개뿐이다`);
  console.log(SPREAD_MIN > 0 ? `공개 시각 ${AT}부터 ${SPREAD_MIN}분 동안 1분 간격, 회차 ${COUNT}개` : `공개 시각 ${AT}, 회차 ${COUNT}개`);
}

export default function () {
  const i = exec.scenario.iterationInTest;
  const seriesId = ids.series[(offset + i) % ids.series.length];
  call('POST', '/admin/episodes', 'POST /admin/episodes', {
    body: { seriesId, title: `정시 공개 실험 ${publishAt(i)}`, price: PRICE, publishAt: publishAt(i) }, expect: [201],
  });
}
