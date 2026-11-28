// 문제 1. 정시 공개 트래픽: 공개 시각에 새 회차 목록으로 요청이 몰릴 때 캐시가 버티는가.
//
// 공개 1분 전부터 기본 트래픽을 흘리고, 공개 시각에 맞춰 급증 트래픽을 넣는다. 공개 시각 5분 안쪽에서 시작한다.
//   PUBLISH_AT  공개 시각(ISO). 기본은 ids.json의 다음 공개 시각(upcomingAt)
//   PEAK_RPS    급증 때 초당 요청 수 (기본 2000)
//   BASE_RPS    평소 초당 요청 수 (기본 100)
//   MAX_WAIT_MIN 공개가 이보다 멀면(분) 기다리지 않고 실패한다 (기본 30)
//
// visibility 시나리오는 가상 사용자 하나가 공개 시각 전후로 0.2초마다 새 회차가 목록에 보이는지 확인한다.
// 공개 시각부터 처음 보일 때까지 걸린 시간이 publish_visible_delay_ms다. TTL 캐시는 이 값이 TTL만큼 늘 수 있다.
import { sleep } from 'k6';
import { Trend } from 'k6/metrics';
import exec from 'k6/execution';
import { ids, upcomingAt, pick, randomMember, get } from '../lib/common.js';

const publishAt = Date.parse(__ENV.PUBLISH_AT || upcomingAt);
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

export const options = {
  discardResponseBodies: true,
  scenarios: {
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
  },
};

export function browse() {
  const r = Math.random();
  if (r < 0.4) get(`/series?page=${Math.floor(Math.random() * 5)}`, '/series');
  else if (r < 0.7) get(`/series/${pick(ids.series)}`, '/series/{id}');
  else get(`/series/${pick(ids.series)}/episodes`, '/series/{id}/episodes');
}

export function rush() {
  const target = pick(ids.upcomingEpisodes);
  const r = Math.random();
  if (r < 0.5) get(`/series/${target.seriesId}/episodes`, '/series/{id}/episodes');
  else if (r < 0.8) get('/updates/today', '/updates/today');
  // 새 회차는 대부분 유료라 구매 전에는 402다. 열람 권한 확인까지의 읽기 경로를 본다.
  else get(`/episodes/${target.episodeId}`, '/episodes/{id}', { member: randomMember(), expect: [200, 402] });
}

export function watch() {
  const target = ids.upcomingEpisodes[0];
  while (Date.now() < publishAt + 120_000) {
    // 첫 쪽(100개) 안에 있는지 본다. 실험 회차(알림 실험 등)가 같은 작품에 더 큰 번호로 공개돼 있으면 새 회차가
    // 맨 위가 아니다. 크기 100은 사전 적재(20)와도 부하(기본 20)와도 다른 키라, 앞서 쓴 size=1처럼 이 확인만의 키다
    const res = get(`/series/${target.seriesId}/episodes?size=100`, 'visibility', { keepBody: true });
    if (res.status === 200 && res.body.includes(`"id":${target.episodeId},`)) {
      const delay = Date.now() - publishAt;
      if (delay < 0) visibleEarly.add(-delay);
      visibleDelay.add(Math.max(0, delay));
      return;
    }
    sleep(0.2);
  }
  exec.test.fail(`공개 시각 2분 뒤에도 회차 ${target.episodeId}가 목록에 보이지 않는다`);
}
