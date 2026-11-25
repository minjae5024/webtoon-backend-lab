"""k6 요약(JSON)과 측정 조건을 Markdown 한 장으로 만든다. run.sh가 부른다.

조건은 servers.env에서 읽은 환경 변수(측정 방식, 앱 서버 수)와 NOTE다. 수치는 k6가 잰 값 그대로 옮긴다.
"""
import json
import os
import sys
from datetime import datetime, timezone

path, testid, started, ended, args = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]), sys.argv[5]
summary = json.load(open(path, encoding="utf-8"))
metrics = summary.get("metrics", {})


def iso(ts: int) -> str:
    return datetime.fromtimestamp(ts, timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC")


def ms(value) -> str:
    return "-" if value is None else f"{value:,.1f} ms"


duration = metrics.get("http_req_duration", {})
reqs = metrics.get("http_reqs", {})
failed = metrics.get("http_req_failed", {})
checks = metrics.get("checks", {})
app_servers = os.environ.get("APP_SERVERS", "").split()

print(f"# {testid}\n")
print("## 조건\n")
print(f"- 시나리오: `{testid.split('-', 1)[1]}` {('`' + args + '`') if args else '(기본값)'}")
print(f"- 시각: {iso(started)} ~ {iso(ended)} ({ended - started}초)")
print(f"- 앱 서버: {len(app_servers)}대 ({', '.join(app_servers)})")
print(f"- 방식: CACHE_STRATEGY={os.environ.get('CACHE_STRATEGY')}, PURCHASE_LOCK={os.environ.get('PURCHASE_LOCK')}, "
      f"VIEW_COUNT_MODE={os.environ.get('VIEW_COUNT_MODE')}")
extra = sorted(f"{k[len('APP_ENV_'):]}={v}" for k, v in os.environ.items() if k.startswith("APP_ENV_"))
if extra:
    print(f"- 실험 설정: {', '.join(f'`{e}`' for e in extra)}")
if os.environ.get("NOTE"):
    print(f"- 메모: {os.environ['NOTE']}")
print(f"- Grafana: http://localhost:3000/d/serial-overview?from={started * 1000}&to={ended * 1000}\n")
print("## 결과 (k6 요약)\n")
print("| 항목 | 값 |")
print("|---|---|")
print(f"| 요청 수 | {reqs.get('count', 0):,} ({reqs.get('rate', 0):,.1f}/초) |")
print(f"| 실패율 (http_req_failed) | {failed.get('value', 0) * 100:.2f}% |")
print(f"| 검사 통과율 | {checks.get('value', 0) * 100:.2f}% |")
for stat in ("avg", "med", "p(90)", "p(95)", "p(99)", "max"):
    print(f"| 응답 시간 {stat} | {ms(duration.get(stat))} |")
for name, metric in sorted(metrics.items()):
    if name.startswith("publish_visible_delay_ms"):
        print(f"| 새 회차가 목록에 보이기까지 | {ms(metric.get('max'))} |")
dropped = metrics.get("dropped_iterations", {}).get("count")
if dropped:
    print(f"| 발생기가 못 보낸 반복 (dropped_iterations) | {dropped:,} |")


def walk(group):
    yield from group.get("checks", {}).values() if isinstance(group.get("checks"), dict) else group.get("checks", [])
    for child in (group.get("groups", {}).values() if isinstance(group.get("groups"), dict) else group.get("groups", [])):
        yield from walk(child)


# 시나리오가 따로 잰 지표(구매 결과, 새 회차가 보이기까지, 쓴 직후 읽기 등). 꼬리표가 붙은 값도 따로 적는다
STANDARD = ("http_", "iteration", "vus", "data_", "checks", "group_duration", "dropped_iterations")
custom = {k: v for k, v in metrics.items() if not k.startswith(STANDARD) and not k.startswith("publish_visible_delay_ms")}
if custom:
    print("\n## 시나리오 지표\n")
    print("| 지표 | 값 |")
    print("|---|---|")
    for name, m in sorted(custom.items()):
        if "p(95)" in m:
            value = f"p50 {ms(m.get('med'))}, p95 {ms(m.get('p(95)'))}, p99 {ms(m.get('p(99)'))}, 최대 {ms(m.get('max'))}"
        elif "rate" in m and "count" in m:
            value = f"{m['count']:,} ({m['rate']:,.1f}/초)"
        elif "passes" in m:
            value = f"{m['value'] * 100:.2f}% (참 {m.get('passes', 0):,} / 거짓 {m.get('fails', 0):,})"
        else:
            value = ", ".join(f"{k} {v}" for k, v in m.items() if k != "thresholds")
        print(f"| `{name}` | {value} |")

# 단계별 결과 (ramp 시나리오). 기본값은 scenarios/ramp.js와 같아야 한다
steps = sorted({int(k.split("step:")[1].rstrip("}")) for k in metrics if k.startswith("http_reqs{step:")})
if steps:
    opts = dict(kv.split("=", 1) for kv in args.split() if "=" in kv)
    start, step, hold = int(opts.get("START_RPS", 200)), int(opts.get("STEP_RPS", 200)), int(opts.get("HOLD", 60))
    print("\n## 단계별 결과\n")
    print(f"단계마다 {hold}초 유지 구간만 셌다(오르는 구간 제외). 처리량은 요청 수 ÷ {hold}초다.\n")
    print("| 단계 | 목표 (/초) | 처리량 (/초) | 실패율 | p50 | p95 | p99 |")
    print("|---|---|---|---|---|---|---|")
    for i in steps:
        count = metrics.get(f"http_reqs{{step:{i}}}", {}).get("count", 0)
        if not count:
            continue
        d = metrics.get(f"http_req_duration{{step:{i}}}", {})
        f = metrics.get(f"http_req_failed{{step:{i}}}", {}).get("value", 0)
        print(f"| {i} | {start + step * (i - 1):,} | {count / hold:,.1f} | {f * 100:.2f}% | {ms(d.get('med'))} "
              f"| {ms(d.get('p(95)'))} | {ms(d.get('p(99)'))} |")

checks_by_name = list(walk(summary.get("root_group", {})))
if checks_by_name:
    print("\n## 검사별 결과\n")
    print("| 검사 | 통과 | 실패 |")
    print("|---|---|---|")
    for c in sorted(checks_by_name, key=lambda c: c["name"]):
        print(f"| {c['name']} | {c['passes']:,} | {c['fails']:,} |")
print("\n위 표는 k6가 잰 값을 그대로 옮긴 것이다. 경로별 수치는 Grafana 구간에서 본다.")
