"""지표와 로그가 모이는지 확인한다. 로컬 예행은 run.sh smoke가, 서버는 infra/deploy/check-monitoring.sh가 부른다.

    python3 check-monitoring.py <Grafana admin 비밀번호> <대시보드 JSON>

환경 변수
- GRAFANA_URL: Grafana 주소. 기본은 로컬 예행의 http://10.10.0.11:3000. 서버의 Grafana는 edge-1의 127.0.0.1에만 열려 있다
- NODE_HOSTS: all이면 모든 서버의 node 수집 대상을 본다. 기본은 edge-1만 본다(로컬 예행은 edge-1에만 수집기를 띄운다)

- Prometheus: 수집 대상이 전부 up인지
- Loki: 앱 컨테이너 로그가 들어왔는지
- Grafana: 데이터 소스 두 개가 연결되고 대시보드가 올라왔는지
- 대시보드의 PromQL이 전부 문법 오류 없이 실행되는지
"""
from __future__ import annotations

import base64
import json
import os
import sys
import time
import urllib.parse
import urllib.request

EDGE = "http://10.10.0.11"
GRAFANA = os.environ.get("GRAFANA_URL", f"{EDGE}:3000").rstrip("/")
ALL_NODES = os.environ.get("NODE_HOSTS", "edge-1") == "all"
# 세션이나 PC의 프록시 설정을 타지 않고 Docker 네트워크로 바로 간다
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def get(url: str, auth: str | None = None) -> dict:
    req = urllib.request.Request(url)
    if auth:
        req.add_header("Authorization", "Basic " + base64.b64encode(auth.encode()).decode())
    with OPENER.open(req, timeout=10) as res:
        return json.load(res)


def retry(check, seconds: int = 90):
    """check()가 (성공 여부, 메시지)를 돌려준다. 성공하거나 시간이 다 될 때까지 다시 부른다."""
    deadline = time.time() + seconds
    while True:
        try:
            ok, message = check()
        except OSError as e:
            ok, message = False, str(e)
        if ok or time.time() > deadline:
            return ok, message
        time.sleep(3)


def targets():
    data = get(f"{EDGE}:9090/api/v1/targets?state=active")["data"]["activeTargets"]
    rows, down = [], []
    for t in data:
        job, host = t["labels"]["job"], t["labels"].get("host", "?")
        name = f'{job}/{host}' + (f'/{t["labels"][k]}' if (k := next((k for k in ("mysql", "redis") if k in t["labels"]), None)) else "")
        if job == "node" and host != "edge-1" and not ALL_NODES:
            continue
        rows.append(f"{t['health']:>4} {name}")
        if t["health"] != "up":
            down.append(f"{name}: {t.get('lastError', '')}")
    return not down and len(rows) >= 9, "\n".join(sorted(rows)) + ("\n  내려간 대상: " + "; ".join(down) if down else "")


def loki():
    q = urllib.parse.quote('sum(count_over_time({role="app"}[10m]))')
    result = get(f"{EDGE}:3100/loki/api/v1/query?query={q}")["data"]["result"]
    count = int(float(result[0]["value"][1])) if result else 0
    return count > 0, f"앱 로그 {count}줄 (최근 10분)"


def grafana(password: str):
    auth = f"admin:{password}"
    names = sorted(d["name"] for d in get(f"{GRAFANA}/api/datasources", auth))
    health = {uid: get(f"{GRAFANA}/api/datasources/uid/{uid}/health", auth).get("status")
              for uid in ("prometheus", "loki")}
    title = get(f"{GRAFANA}/api/dashboards/uid/serial-overview", auth)["dashboard"]["title"]
    ok = names == ["Loki", "Prometheus"] and all(v == "OK" for v in health.values())
    return ok, f"데이터 소스 {names} {health}, 대시보드 '{title}'"


def dashboard_queries(path: str):
    dash = json.load(open(path, encoding="utf-8"))
    exprs = [t["expr"] for p in dash["panels"] if p.get("datasource", {}).get("uid") == "prometheus"
             for t in p.get("targets", [])]
    errors, with_data = [], 0
    for expr in exprs:
        q = urllib.parse.quote(expr.replace("$__rate_interval", "1m"))
        try:
            res = get(f"{EDGE}:9090/api/v1/query?query={q}")
            with_data += bool(res["data"]["result"])
        except urllib.error.HTTPError as e:
            errors.append(f"{expr}: {json.load(e).get('error')}")
    message = f"질의 {len(exprs)}개 중 오류 {len(errors)}개, 지금 값이 있는 질의 {with_data}개"
    return not errors, message + "".join(f"\n  {e}" for e in errors)


def main() -> int:
    password, dashboard = sys.argv[1], sys.argv[2]
    failed = False
    for name, check in (("Prometheus 수집 대상", targets), ("Loki", loki),
                        ("Grafana", lambda: grafana(password)),
                        ("대시보드 질의", lambda: dashboard_queries(dashboard))):
        ok, message = retry(check)
        failed |= not ok
        print(f"  {'ok' if ok else 'FAIL'} {name}")
        for line in message.splitlines():
            print(f"      {line}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
