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


checks_by_name = list(walk(summary.get("root_group", {})))
if checks_by_name:
    print("\n## 검사별 결과\n")
    print("| 검사 | 통과 | 실패 |")
    print("|---|---|---|")
    for c in sorted(checks_by_name, key=lambda c: c["name"]):
        print(f"| {c['name']} | {c['passes']:,} | {c['fails']:,} |")
print("\n경로별 수치와 서버 지표는 위 Grafana 구간에서 본다. 이 표는 k6가 잰 값을 그대로 옮긴 것이다.")
