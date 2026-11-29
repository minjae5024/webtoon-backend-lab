"""백업의 Prometheus에서 뽑은 시계열(docs/graphs/data/*.csv)로 그리는 그래프.

CSV는 PC 세션이 replay한 백업에서 query_range로 뽑았다. 파일 머리의 # 줄에 쓴 식과 주의할 점이 있다.
파일은 손대지 않고 그대로 둔다(SHA256SUMS). 여기서 계산하는 값(누적 수의 차이, 세 앱의 합)은 그림의 부제에 적는다.
"""

import csv
import re
from datetime import datetime, timedelta, timezone
from pathlib import Path

DATA = Path("docs/graphs/data")
KST = timezone(timedelta(hours=9))


def load(name):
    """# 줄을 건너뛰고 읽는다. 빈칸은 None, 시각은 epoch 초다."""
    path = DATA / name
    lines = [line for line in path.read_text().splitlines() if not line.startswith("#")]
    rows = list(csv.DictReader(lines))
    out = {key: [] for key in rows[0]}
    for row in rows:
        for key, value in row.items():
            if key == "time_utc":
                out[key].append(datetime.strptime(value, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc).timestamp())
            else:
                out[key].append(float(value) if value != "" else None)
    return out


def header_comments(name):
    return [line for line in (DATA / name).read_text().splitlines() if line.startswith("#")]


def testids(name):
    return sorted(set(re.findall(r"\d{8}T\d{6}Z-[a-z-]+", "\n".join(header_comments(name)))))


def utc(text):
    return datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc).timestamp()


def kst(ts, fmt="%H:%M"):
    return datetime.fromtimestamp(ts, KST).strftime(fmt)


def per_second(totals, step, window):
    """누적 수의 window칸 전과의 차이를 그 시간으로 나눈다. 둘 중 하나라도 없으면 None이다."""
    out = []
    for i, cur in enumerate(totals):
        prev = totals[i - window] if i >= window else None
        out.append(None if prev is None or cur is None else (cur - prev) / (step * window))
    return out


def minute_ticks(lo, hi, every):
    start = int(lo // 60 * 60)
    ticks = []
    t = start
    while t <= hi:
        if t >= lo and datetime.fromtimestamp(t, KST).minute % every == 0:
            ticks.append((t, kst(t)))
        t += 60
    return ticks


def tick_count(v):
    return f"{v:,.0f}"


def tick_ms(v):
    return "0" if v == 0 else f"{v:,.0f} ms"


def d7_chart():
    d = load("d7.csv")
    kill, promote_start, redeploy_end = utc("2026-11-29T07:22:45Z"), utc("2026-11-29T07:23:15Z"), utc("2026-11-29T07:25:15Z")
    pending = [None if all(v is None for v in vs) else max(v for v in vs if v is not None)
               for vs in zip(d["pending_app1"], d["pending_app2"], d["pending_app3"])]
    lo, hi = utc("2026-11-29T07:21:43Z"), utc("2026-11-29T07:27:43Z")
    return {
        "id": "d7-timeline",
        "kind": "panels",
        "source": "docs/incidents/13-D7-원본-장애와-승격.md",
        "data": ["d7.csv"],
        "title": "원본 DB 장애와 승격: 시간에 따른 요청",
        "subtitle": "초당 3,000건(mixed) 중에 원본 MySQL을 SIGKILL했다. 초당 요청은 k6 누적 수의 15초 차이로 계산했다"
                    "(k6가 지표를 보내는 간격이 장애 중에 벌어져 5초 차이는 들쭉날쭉하다). "
                    "원본을 죽이고 약 8초 뒤(16:22:53)부터 30초 동안 성공한 요청은 6건뿐이었다. 커넥션 대기의 빈칸은 앱이 지표 요청에도 답하지 못한 때다.",
        "note": "출처: docs/graphs/data/d7.csv(마지막 백업의 Prometheus). 시각은 KST",
        "x": d["time_utc"],
        "x_range": (lo, hi),
        "x_ticks": minute_ticks(lo, hi, 1),
        "markers": [(kill, "16:22:45 원본 종료"), (promote_start, "16:23:15 승격 끝, 재배포 시작"),
                    (redeploy_end, "16:25:15 재배포 끝")],
        "panels": [
            {"title": "초당 요청", "tick": tick_count, "series": [
                {"name": "성공", "values": per_second(d["ok_total"], 5, 3)},
                {"name": "실패", "values": per_second(d["failed_total"], 5, 3)},
            ]},
            {"title": "원본 커넥션 대기 (세 앱 중 가장 많은 값, 풀 크기 30)", "tick": tick_count, "series": [
                {"name": "원본 커넥션 대기", "values": pending},
            ], "notes": [(utc("2026-11-29T07:23:00Z"), "수집 실패")]},
        ],
    }


def iops_chart():
    d = load("iops.csv")
    lo, hi = utc("2026-11-26T03:38:00Z"), utc("2026-11-26T04:02:00Z")
    peak_latency = max(v for t, v in zip(d["time_utc"], d["db1_write_latency_ms"]) if v is not None and lo <= t <= hi)
    return {
        "id": "iops-burst",
        "kind": "panels",
        "single_color": True,
        "source": "docs/incidents/01-원본-디스크-IOPS-버스트-소진.md",
        "data": ["iops.csv"],
        "title": "원본 디스크의 IOPS 버스트 소진 (주입하지 않은 장애)",
        "subtitle": "A0 4차 ramp 중 db-1(50GB SSD, 기준 150 IOPS, 버스트 3,000 IOPS)의 디스크. 버스트 크레딧이 바닥나자 쓰기가 "
                    f"초당 약 4,100건에서 170건대로 떨어지고 지연이 1 ms 안팎에서 최대 {peak_latency:,.0f} ms가 됐다.",
        "note": "출처: docs/graphs/data/iops.csv(before-d7 백업의 Prometheus, node_exporter). 시각은 KST",
        "x": d["time_utc"],
        "x_range": (lo, hi),
        "x_ticks": minute_ticks(lo, hi, 4),
        "markers": [(utc("2026-11-26T03:45:30Z"), "12:45:30 버스트 소진")],
        "panels": [
            {"title": "부하 (k6 초당 요청)", "tick": tick_count, "series": [{"name": "값", "values": d["k6_rps"]}]},
            {"title": "db-1 디스크 쓰기 (초당)", "tick": tick_count, "series": [{"name": "값", "values": d["db1_writes_per_s"]}]},
            {"title": "db-1 쓰기 한 번의 지연 (ms)", "tick": tick_ms, "series": [{"name": "값", "values": d["db1_write_latency_ms"]}]},
        ],
    }


A1_RUNS = [
    ("캐시 없음", "a1_none.csv", "2026-11-28T09:00:00Z"),
    ("TTL", "a1_ttl.csv", "2026-11-28T10:00:00Z"),
    ("공개 구간 키 + 사전 적재", "a1_prewarm.csv", "2026-11-28T12:00:00Z"),
]


def a1_chart():
    runs = []
    for name, file, publish in A1_RUNS:
        d = load(file)
        runs.append((name, [t - utc(publish) for t in d["time_utc"]], d))
    xs = runs[0][1]
    for _, other, _ in runs[1:]:
        assert other == xs, "세 파일의 시각 간격이 같아야 한다"
    none = runs[0][2]
    peak_qps = max(v for v in none["replica_qps"] if v is not None)
    peak_p95 = max(v for v in none["p95_ms"] if v is not None)
    others_qps = max(v for _, _, d in runs[1:] for v in d["replica_qps"] if v is not None)

    def series(column):
        return [{"name": name, "values": d[column]} for name, _, d in runs]

    return {
        "id": "a1-spike",
        "kind": "panels",
        "source": "docs/problems/01-정시-공개-트래픽.md",
        "data": [f for _, f, _ in A1_RUNS],
        "title": "정시 공개 순간: 캐시 방식별 3분",
        "subtitle": "11/28 18:00(캐시 없음), 19:00(TTL), 21:00(사전 적재) 정각 재현. 정각에 회차 101개를 공개하고 부하를 "
                    f"초당 7,000건까지 올렸다. 캐시가 없으면 복제본 질의가 초당 {peak_qps:,.0f}건까지 뛰었고(다른 두 방식은 최대 "
                    f"{others_qps:,.0f}건), 앱은 초당 약 5,000건에서 멈췄다.",
        "note": "출처: docs/graphs/data/a1_*.csv(before-d7 백업의 Prometheus). 가로축은 공개 시각부터 잰 시간",
        "x": xs,
        "x_ticks": [(-60, "공개 1분 전"), (0, "공개"), (60, "1분"), (120, "2분"), (180, "3분")],
        "markers": [(0, "")],
        "panel_height": 96,
        "panels": [
            {"title": "앱이 처리한 초당 요청", "tick": tick_count, "series": series("rps")},
            {"title": f"응답 시간 p95 (ms), 캐시 없음의 최대 {peak_p95:,.0f} ms", "tick": tick_ms, "series": series("p95_ms")},
            {"title": "복제본 초당 질의", "tick": tick_count, "series": series("replica_qps")},
        ],
    }


def e2_chart():
    d = load("e2.csv")
    lo, hi = utc("2026-11-26T13:13:00Z"), utc("2026-11-26T21:08:00Z")
    heap = [None if None in vs else sum(vs) for vs in zip(d["heap_mb_app1"], d["heap_mb_app2"], d["heap_mb_app3"])]
    return {
        "id": "e2-8h",
        "kind": "panels",
        "single_color": True,
        "source": "docs/experiments/E2-장시간.md",
        "data": ["e2.csv"],
        "title": "8시간 연속 부하: 오르는 것이 없는지",
        "subtitle": "초당 3,000건(mixed)을 8시간 동안. 부하가 초당 3,000건에 닿은 첫 분(22:13 KST)부터 그렸다. "
                    "힙은 GC로 오르내릴 뿐 바닥이 오르지 않았다.",
        "note": "출처: docs/graphs/data/e2.csv(before-d7 백업의 Prometheus, 1분 간격). 시각은 KST, 22:13 ~ 다음 날 06:08",
        "x": d["time_utc"],
        "x_range": (lo, hi),
        "x_ticks": [(t, kst(t)) for t in range(int(utc("2026-11-26T14:00:00Z")), int(hi) + 1, 3600)],
        "panel_height": 80,
        "panels": [
            {"title": "앱이 처리한 초당 요청", "tick": tick_count, "series": [{"name": "값", "values": d["rps"]}]},
            {"title": "응답 시간 p95 (ms, 앱 지표)", "tick": tick_ms, "series": [{"name": "값", "values": d["p95_ms"]}]},
            {"title": "힙 사용량, 앱 세 대의 합 (MiB)", "tick": tick_count, "series": [{"name": "값", "values": heap}]},
        ],
    }


def charts():
    return [d7_chart(), iops_chart(), a1_chart(), e2_chart()]
