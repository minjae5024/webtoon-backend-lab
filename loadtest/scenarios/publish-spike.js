// 문제 1. 정시 공개 트래픽: 공개 시각에 새 회차 목록으로 요청이 몰릴 때 캐시가 버티는가.
//
// 공개 1분 전부터 기본 트래픽을 흘리고, 공개 시각에 맞춰 급증 트래픽을 넣는다. 공개 시각 5분 안쪽에서 시작한다.
//   PATTERN     aligned(기본) | spread
//               aligned: 다음 공개 시각에 회차가 일제히 공개된다. 본 가동 측정(A1)이 쓴 가정이고, 더 가혹한 경우다.
//               spread:  공개 시각이 작품마다 분 단위로 흩어져 있고(ids.json의 upcomingSpread), 인기가 작품마다 다르다.
//                        schedule-publish SPREAD_MIN=10으로 회차를 등록하고 ids를 다시 뽑은 뒤 돌린다(ADR 0017).
//   PUBLISH_AT  공개 시각(ISO). 기본은 ids.json의 다음 공개 시각(upcomingAt). spread에서는 첫 공개 시각이다
//   PEAK_RPS    급증 때 초당 요청 수 (기본 2000). spread에서는 공개 구간 내내 이 비율로 흘린다
//   BASE_RPS    평소 초당 요청 수 (기본 100)
//   SKEW        spread의 인기 편중. 작품 순위 r의 무게가 1/r^SKEW다 (기본 1.0, 0이면 고르게)
//   WATCH       spread에서 공개를 지켜볼 인기 상위 회차 수 (기본 5)
//   MAX_WAIT_MIN 공개가 이보다 멀면(분) 기다리지 않고 실패한다 (기본 30)
//
// visibility 시나리오는 공개 시각 전후로 0.2초마다 새 회차가 목록에 보이는지 확인한다.
// 공개 시각부터 처음 보일 때까지 걸린 시간이 publish_visible_delay_ms, 공개 전에 보이면 publish_visible_early_ms다.
import { sleep } from 'k6';
import { Trend } from 'k6/metrics';
import exec from 'k6/execution';
import { ids, upcomingAt, pick, randomMember, get } from '../lib/common.js';

const PATTERN = __ENV.PATTERN || 'aligned';
if (PATTERN !== 'aligned' && PATTERN !== 'spread') {
  throw new Error(`PATTERN은 aligned 또는 spread다: ${PATTERN}`);
}
const SKEW = Number(__ENV.SKEW || 1);
const WATCH = Number(__ENV.WATCH || 5);

// spread: 공개 시각 순으로 늘어놓고, 작품마다 인기 무게를 준다. 순위는 작품 번호의 해시로 정해 공개 시각과 무관하다
const spread = PATTERN === 'spread'
  ? ids.upcomingSpread.map((t) => ({ seriesId: t.seriesId, episodeId: t.episodeId, at: Date.parse(t.publishAt) }))
    .sort((a, b) => a.at - b.at)
  : [];
if (PATTERN === 'spread' && spread.length === 0) {
  throw new Error('ids.json에 upcomingSpread가 없다. schedule-publish SPREAD_MIN=10으로 등록한 뒤 run.sh ids로 다시 뽑는다');
}
const rankKey = (seriesId) => (seriesId * 2654435761) % 4294967296;
const ranked = [...spread].sort((a, b) => rankKey(a.seriesId) - rankKey(b.seriesId));
ranked.forEach((t, i) => { t.weight = 1 / Math.pow(i + 1, SKEW); });

const publishAt = PATTERN === 'spread' ? spread[0].at : Date.parse(__ENV.PUBLISH_AT || upcomingAt);
const lastAt = PATTERN === 'spread' ? spread[spread.length - 1].at : publishAt;
const windowSec = Math.ceil((lastAt - publishAt) / 1000);
const LEAD = 60;
const startIn = Math.max(0, Math.floor((publishAt - Date.now()) / 1000) - LEAD);
// 공개가 너무 멀면 시작하지 않는다. 재현 회차 등록이 실패하면 다음 공개가 22:00이 되어, 실행기의 큐가 몇 시간 묶인다
const MAX_WAIT_MIN = Number(__ENV.MAX_WAIT_MIN || 30);
if (startIn > MAX_WAIT_MIN * 60) {
  throw new Error(`다음 공개(${new Date(publishAt).toISOString()})가 ${Math.round(startIn / 60)}분 뒤라 시작하지 않는다(MAX_WAIT_MIN=${MAX_WAIT_MIN})`);
}
const PEAK = Number(__ENV.PEAK_RPS || 2000);
const BASE_RPS = Number(__ENV.BASE_RPS || 100);

const visibleDelay = new Trend('publish_visible_delay_ms', true);
// 공개 시각보다 먼저 보이면 그만큼(ms). 앱 서버 시계가 앞서 있을 때 생긴다(실험 M2). 정상이면 값이 없다
const visibleEarly = new Trend('publish_visible_early_ms', true);

const aligned = {
  background: {
    executor: 'constant-arrival-rate', exec: 'browse', rate: BASE_RPS, timeUnit: '1s',
    startTime: `${startIn}s`, duration: `${LEAD + 180}s`, preAllocatedVUs: 50, maxVUs: 1000,
  },
  rush: {
    executor: 'ramping-arrival-rate', exec: 'rush', startRate: 0, timeUnit: '1s',
    startTime: `${startIn + LEAD}s`, preAllocatedVUs: 200, maxVUs: Number(__ENV.MAX_VUS || 4000),
    stages: [
      { target: PEAK, duration: '5s' },
      { target: PEAK, duration: '55s' },
      { target: Math.ceil(PEAK / 5), duration: '60s' },
      { target: 0, duration: '10s' },
    ],
  },
  visibility: {
    executor: 'per-vu-iterations', exec: 'watch', vus: 1, iterations: 1,
    startTime: `${Math.max(0, startIn + LEAD - 5)}s`, maxDuration: '3m',
  },
};

const spreadScenarios = {
  background: {
    executor: 'constant-arrival-rate', exec: 'browse', rate: BASE_RPS, timeUnit: '1s',
    startTime: `${startIn}s`, duration: `${LEAD + windowSec + 180}s`, preAllocatedVUs: 50, maxVUs: 1000,
  },
  // 공개 구간 내내 같은 비율로 흘리되, 요청마다 "막 공개된" 회차를 인기 무게대로 고른다
  rush: {
    executor: 'constant-arrival-rate', exec: 'rushSpread', rate: PEAK, timeUnit: '1s',
    startTime: `${startIn + LEAD}s`, duration: `${windowSec + 120}s`,
    preAllocatedVUs: 200, maxVUs: Number(__ENV.MAX_VUS || 4000),
  },
  visibility: {
    executor: 'shared-iterations', exec: 'watchSpread', vus: Math.min(WATCH, ranked.length),
    iterations: Math.min(WATCH, ranked.length),
    startTime: `${Math.max(0, startIn + LEAD - 5)}s`, maxDuration: `${windowSec + 180}s`,
  },
};

export const options = {
  discardResponseBodies: true,
  scenarios: PATTERN === 'spread' ? spreadScenarios : aligned,
};

export function browse() {
  const r = Math.random();
  if (r < 0.4) get(`/series?page=${Math.floor(Math.random() * 5)}`, '/series');
  else if (r < 0.7) get(`/series/${pick(ids.series)}`, '/series/{id}');
  else get(`/series/${pick(ids.series)}/episodes`, '/series/{id}/episodes');
}

function hit(target) {
  const r = Math.random();
  if (r < 0.5) get(`/series/${target.seriesId}/episodes`, '/series/{id}/episodes');
  else if (r < 0.8) get('/updates/today', '/updates/today');
  // 새 회차는 대부분 유료라 구매 전에는 402다. 열람 권한 확인까지의 읽기 경로를 본다.
  else get(`/episodes/${target.episodeId}`, '/episodes/{id}', { member: randomMember(), expect: [200, 402] });
}

export function rush() {
  hit(pick(ids.upcomingEpisodes));
}

// 공개 5초 전부터 3분까지를 "막 공개된" 회차로 본다. 처음 1분은 관심이 가장 크고, 그 뒤는 줄어든다
export function rushSpread() {
  const now = Date.now();
  const live = [];
  let total = 0;
  for (const t of spread) {
    const age = now - t.at;
    if (age < -5000 || age > 180000) continue;
    const w = t.weight * (age <= 60000 ? 1 : 0.3);
    live.push([t, w]);
    total += w;
  }
  if (live.length === 0) return browse();
  let r = Math.random() * total;
  for (const [t, w] of live) {
    r -= w;
    if (r <= 0) return hit(t);
  }
  return hit(live[live.length - 1][0]);
}

function watchOne(target, at) {
  while (Date.now() < at + 120_000) {
    // 첫 쪽(100개) 안에 있는지 본다. 실험 회차(알림 실험 등)가 같은 작품에 더 큰 번호로 공개돼 있으면 새 회차가
    // 맨 위가 아니다. 크기 100은 사전 적재(20)와도 부하(기본 20)와도 다른 키라, 앞서 쓴 size=1처럼 이 확인만의 키다
    const res = get(`/series/${target.seriesId}/episodes?size=100`, 'visibility', { keepBody: true });
    if (res.status === 200 && res.body.includes(`"id":${target.episodeId},`)) {
      const delay = Date.now() - at;
      if (delay < 0) visibleEarly.add(-delay);
      visibleDelay.add(Math.max(0, delay));
      return;
    }
    sleep(0.2);
  }
  exec.test.fail(`공개 시각 2분 뒤에도 회차 ${target.episodeId}가 목록에 보이지 않는다`);
}

export function watch() {
  watchOne(ids.upcomingEpisodes[0], publishAt);
}

// 인기 상위 회차를 하나씩 맡아, 각자의 공개 5초 전부터 지켜본다
export function watchSpread() {
  const target = ranked[exec.scenario.iterationInTest];
  const wait = (target.at - 5000 - Date.now()) / 1000;
  if (wait > 0) sleep(wait);
  watchOne(target, target.at);
}
