"""밤 자동 측정 계획을 만든다. 한 시간에 핵심 3개를 하나씩 돌려, 낮에 한 번 잰 값을 반복 측정으로 채운다.

    python3 loadtest/plans/night.py --start 14 --hours 9 --peak 2000 > /tmp/night.txt
    loadtest/queue.sh /tmp/night.txt

--start는 첫 정각 공개 직전 시각(UTC 시)이다. 14면 14:40Z에 첫 준비를 하고 15:00Z(00:00 KST)에 공개한다.

한 시간의 순서 (HH는 UTC)
  HH:03  A2 조회수 방식 하나: 배포 → 합계 → views-likes → 2분 뒤 합계
  HH:15  A3 차감 방식 하나: 배포 → ids → contention → 점검 → realistic → 점검
  HH:40  A1 캐시 방식 하나: 배포 → 다음 정각 회차 등록 → publish-spike(정각 1분 전부터 약 3분)
마지막에 모든 설정을 기본값으로 되돌리고 다시 배포한다.
"""
import argparse
import itertools

p = argparse.ArgumentParser()
p.add_argument("--start", type=int, required=True, help="첫 준비 시각(UTC 시). 그 시각 40분에 시작한다")
p.add_argument("--hours", type=int, default=9)
p.add_argument("--peak", type=int, required=True, help="publish-spike의 PEAK_RPS. A0의 한계 처리량")
p.add_argument("--views-rate", type=int, default=1000)
a = p.parse_args()

views = itertools.cycle(["direct", "redis", "memory"])
locks = itertools.cycle(["none", "pessimistic", "optimistic", "conditional"])
# 다섯 번째 방식은 앱 캐시를 끄고 입구(nginx)에서 1초 캐시한다(실험 H6)
caches = itertools.cycle(["none", "ttl", "lock", "prewarm", "edge"])

out = [f"# night.py --start {a.start} --hours {a.hours} --peak {a.peak}", "# 시작 전 기본값", "set NOTIFICATION_CONSUME=false"]
for i in range(a.hours):
    prep = (a.start + i) % 24
    publish = (prep + 1) % 24
    if i > 0:
        v, l = next(views), next(locks)
        out += [
            f"# --- {prep:02d}시 (UTC) ---",
            f"at {prep:02d}:03", f"set VIEW_COUNT_MODE={v}", "deploy app", f'set NOTE="밤 반복, A2 {v}"',
            "run views-total", f"run views-likes RATE={a.views_rate}", "sleep 120", "run views-total",
            "set VIEW_COUNT_MODE=redis",
            f"at {prep:02d}:15", f"set PURCHASE_LOCK={l}", "deploy app", f'set NOTE="밤 반복, A3 {l}"', "run ids",
            "run purchase MODE=contention", "run verify-purchases", "run purchase MODE=realistic", "run verify-purchases",
            "set PURCHASE_LOCK=conditional",
        ]
    c = next(caches)
    app_cache = "none" if c == "edge" else c
    out += [f"at {prep:02d}:40", f"set CACHE_STRATEGY={app_cache}"]
    out += ["set NGINX_MICROCACHE=1s", "deploy edge"] if c == "edge" else []
    out += ["deploy app", "run schedule-publish COUNT=100", f'set NOTE="밤 반복, A1 {c}, {publish:02d}:00Z 공개"',
            f"run publish-spike PEAK_RPS={a.peak}"]
    out += ["unset NGINX_MICROCACHE", "deploy edge"] if c == "edge" else []
out += ["# 기본값으로 되돌린다", "set CACHE_STRATEGY=prewarm", "set PURCHASE_LOCK=conditional", "set VIEW_COUNT_MODE=redis",
        "unset NOTE", "deploy app"]
print("\n".join(out))
