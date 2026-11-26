"""측정 구간의 서버 지표를 Prometheus에서 뽑아 Markdown 표로 낸다. run.sh가 시나리오가 끝난 뒤 부른다.

    python3 server_stats.py <testid> <시작 epoch> <끝 epoch> "<시나리오 인자>"

ramp 시나리오는 단계마다 한 줄, publish-spike는 공개 전 1분 · 공개 후 1분 · 공개 후 1 ~ 3분, 나머지는 전체 구간 한 줄이다. 어느 서버가 먼저 한계에 닿는지(실험 A0, B1)를
보려고 만들었다. Prometheus는 edge-1 안에서만 닿으므로 `ssh edge-1 curl`로 묻는다.
"""
import json
import subprocess
import sys
import time
import urllib.parse

PROM = "http://10.10.0.11:9090"
testid, started, ended, args = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), sys.argv[4]
opts = dict(kv.split("=", 1) for kv in args.split() if "=" in kv)


def query(expr: str, at: int) -> list:
    url = f"{PROM}/api/v1/query?" + urllib.parse.urlencode({"query": expr, "time": at})
    out = subprocess.run(["ssh", "edge-1", f"curl -sf '{url}'"], capture_output=True, text=True, stdin=subprocess.DEVNULL)
    if out.returncode != 0:
        return []
    return json.loads(out.stdout)["data"]["result"]


def first_sample() -> int:
    """k6가 실제로 측정을 시작한 시각. 컨테이너를 띄우는 몇 초를 빼기 위해 Prometheus에서 찾는다."""
    rows = query(f'min(min_over_time(timestamp(k6_vus{{testid="{testid}"}})[{ended - started + 60}s:1s]))', ended)
    return int(float(rows[0]["value"][1])) if rows else started


def last_request() -> int:
    """마지막 k6 표본의 시각. 끝난 시각을 모를 때(run.sh stats) 쓴다."""
    now = int(time.time())
    rows = query(f'max(max_over_time(timestamp(k6_http_reqs_total{{testid="{testid}"}})[{now - started + 60}s:5s]))', now)
    return int(float(rows[0]["value"][1])) + 5 if rows else now


def first_request() -> int:
    """첫 요청을 보낸 시각. 정시 공개 측정은 시작한 뒤 공개 1분 전까지 요청 없이 기다린다."""
    # 시나리오와 경로마다 시리즈가 따로라 가장 이른 것을 고른다(집계하지 않으면 아무 시리즈 하나가 온다)
    rows = query(f'min(min_over_time(timestamp(k6_http_reqs_total{{testid="{testid}"}})[{ended - started + 60}s:1s]))', ended)
    return int(float(rows[0]["value"][1])) if rows else 0


def windows() -> list:
    if testid.endswith("-publish-spike"):
        # 평소 부하는 공개 1분 전(LEAD)에 시작한다. 전체 구간으로 내면 공개 전 대기(최대 20분) 때문에 급증이 묻힌다
        t0 = first_request()
        if not t0:
            return [("전체", started, ended)]
        publish = t0 + 60
        phases = [("공개 전 1분", t0, publish), ("공개 후 1분", publish, publish + 60), ("공개 후 1 ~ 3분", publish + 60, publish + 180)]
        return [(name, begin, min(end, ended + 15)) for name, begin, end in phases if begin < ended]
    if testid.endswith("-ramp"):
        hold, ramp, steps = int(opts.get("HOLD", 60)), int(opts.get("RAMP", 10)), int(opts.get("STEPS", 10))
        t0 = first_sample()
        result = []
        for i in range(steps):
            begin, end = t0 + i * (ramp + hold) + ramp, t0 + (i + 1) * (ramp + hold)
            # 시작 시각을 몇 초 단위로만 알 수 있어 끝 시각에 여유를 둔다
            if end <= ended + 15:
                result.append((str(i + 1), begin, end))
        return result
    return [("전체", started, ended)]


COLUMNS = [
    # (제목, PromQL 틀, 결과를 나눌 꼬리표, 형식). {w}는 구간 길이(초)
    ("CPU %", '100 * (1 - avg by (host) (rate(node_cpu_seconds_total{{mode="idle"}}[{w}s])))', "host", "{:.0f}"),
    ("풀 대기 최대", 'max by (pool) (max_over_time(sum by (pool) (hikaricp_connections_pending{{job="app"}})[{w}s:5s]))',
     "pool", "{:.0f}"),
    ("MySQL 실행 중 스레드 최대", 'max by (host) (max_over_time(mysql_global_status_threads_running[{w}s]))', "host",
     "{:.0f}"),
    ("MySQL 초당 질의 최대", 'max by (host) (max_over_time(rate(mysql_global_status_queries[30s])[{w}s:5s]))', "host", "{:.0f}"),
    ("풀 사용 중 최대", 'max by (pool) (max_over_time(sum by (pool) (hikaricp_connections_active{{job="app"}})[{w}s:5s]))',
     "pool", "{:.0f}"),
    ("앱 초당 요청 최대", 'max by (job) (max_over_time(sum by (job) (rate(http_server_requests_seconds_count{{job="app"}}[30s]))[{w}s:5s]))',
     "job", "{:.0f}"),
    ("카탈로그 캐시 (구간 합계)", 'sum by (result) (increase(catalog_cache_total[{w}s]))', "result", "{:.0f}"),
    ("JVM 힙 최대 (MB)", 'max_over_time(sum by (host) (jvm_memory_used_bytes{{job="app", area="heap"}})[{w}s:15s]) / 1048576',
     "host", "{:.0f}"),
    ("디스크 사용률 % (구간 끝)",
     '100 * (1 - node_filesystem_avail_bytes{{mountpoint="/"}} / node_filesystem_size_bytes{{mountpoint="/"}})', "host",
     "{:.1f}"),
]

if ended == 0:
    ended = last_request()
rows = windows()
if not rows:
    sys.exit(0)
print("\n## 구간별 서버 지표 (Prometheus)\n")
for title, expr, label, fmt in COLUMNS:
    table, keys = [], set()
    for name, begin, end in rows:
        values = {r["metric"].get(label, "?"): float(r["value"][1]) for r in query(expr.format(w=end - begin), end)}
        keys |= values.keys()
        table.append((name, values))
    if not keys:
        print(f"{title}: 값 없음\n")
        continue
    keys = sorted(keys)
    print(f"**{title}**\n")
    print("| 구간 | " + " | ".join(keys) + " |")
    print("|---|" + "---|" * len(keys))
    for name, values in table:
        print(f"| {name} | " + " | ".join(fmt.format(values[k]) if k in values else "-" for k in keys) + " |")
    print()
