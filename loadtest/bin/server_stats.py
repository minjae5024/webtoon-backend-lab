"""측정 구간의 서버 지표를 Prometheus에서 뽑아 Markdown 표로 낸다. run.sh가 시나리오가 끝난 뒤 부른다.

    python3 server_stats.py <testid> <시작 epoch> <끝 epoch> "<시나리오 인자>"

ramp 시나리오는 단계마다 한 줄, 나머지는 전체 구간 한 줄이다. 어느 서버가 먼저 한계에 닿는지(실험 A0, B1)를
보려고 만들었다. Prometheus는 edge-1 안에서만 닿으므로 `ssh edge-1 curl`로 묻는다.
"""
import json
import subprocess
import sys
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
    rows = query(f'min_over_time(timestamp(k6_vus{{testid="{testid}"}})[{ended - started + 60}s:1s])', ended)
    return int(float(rows[0]["value"][1])) if rows else started


def windows() -> list:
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
    ("JVM 힙 최대 (MB)", 'max_over_time(sum by (host) (jvm_memory_used_bytes{{job="app", area="heap"}})[{w}s:15s]) / 1048576',
     "host", "{:.0f}"),
    ("디스크 사용률 % (구간 끝)",
     '100 * (1 - node_filesystem_avail_bytes{{mountpoint="/"}} / node_filesystem_size_bytes{{mountpoint="/"}})', "host",
     "{:.1f}"),
]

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
