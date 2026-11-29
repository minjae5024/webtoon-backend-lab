"""그래프에 넣는 값. 모두 기록 문서에서 그대로 옮겼다.

값마다 (기록에 적힌 글자, 같은 줄에 있어야 하는 글자)를 둔다. 테스트(tests/test_charts.py)가
기록 파일의 한 줄에 둘이 함께 있는지 확인한다. 기록을 고치면 그래프가 어긋난 것을 테스트가 잡는다.
기록에 없는 값(계산한 기준선)은 derived=True로 표시하고 계산식을 적는다.
"""

import re

PROBLEM1 = "docs/problems/01-정시-공개-트래픽.md"
PROBLEM2 = "docs/problems/02-조회수-좋아요-집계.md"
PROBLEM3 = "docs/problems/03-유료-회차-구매.md"
B1 = "docs/experiments/B1-앱-서버-수.md"
B2 = "docs/experiments/B2-커넥션-풀-크기.md"
G5 = "docs/experiments/G5-Kafka와-RabbitMQ.md"
M4 = "docs/experiments/M4-느린-서버.md"
M1 = "docs/incidents/07-M1-네트워크-장애.md"


class V:
    """기록에 적힌 값 하나. text는 기록의 글자 그대로, anchor는 같은 줄에 있는 표지다."""

    def __init__(self, text, anchor):
        self.text = text
        self.anchor = anchor
        self.value = num(text)

    def __repr__(self):
        return f"V({self.text!r}, {self.anchor!r})"


def num(text):
    m = re.search(r"-?[\d,]+(?:\.\d+)?", text)
    if not m:
        raise ValueError(f"숫자가 없다: {text}")
    return float(m.group().replace(",", ""))


def ms_or_s(v):
    """1초 미만은 ms, 그 이상은 초로 보인다."""
    return f"{v:,.0f} ms" if v < 1000 else f"{v / 1000:.1f}초"


def tick_s(v):
    return "0" if v == 0 else f"{v / 1000:g}초"


def tick_ms(v):
    return "0" if v == 0 else (f"{v:,.0f} ms" if v >= 1 else f"{v:g} ms")


def tick_ms_s(v):
    return f"{v:,.0f} ms" if v < 1000 else f"{v / 1000:g}초"


def tick_count(v):
    return f"{v:,.0f}"


def tick_k(v):
    return "0" if v == 0 else f"{v / 1000:g}K"


def tick_pct(v):
    return f"{v:g}%"


def bar_rows(rows):
    """(라벨, V, 강조, 덧붙임) → 그리는 쪽이 쓰는 형태."""
    return [{"label": label, "v": v, "value": v.value, "emph": emph, "note": note}
            for label, v, emph, note in rows]


def range_rows(rows):
    """(라벨, 중앙값, 가장 작은 값, 큰 값, 강조, 덧붙임). 범위가 없으면 lo, hi를 None으로 둔다."""
    out = []
    for label, med, lo, hi, emph, note in rows:
        row = {"label": label, "v": med, "value": med.value, "lo": med.value, "hi": med.value,
               "emph": emph, "note": note}
        if lo is not None:
            row.update({"lo_v": lo, "hi_v": hi, "lo": lo.value, "hi": hi.value})
        out.append(row)
    return out


A1_ROWS = {
    "none": "| `none` | 6 |",
    "ttl": "| `ttl` | 6 |",
    "lock": "| `lock` | 4 |",
    "prewarm": "| `prewarm` | 4 |",
    "h6": "| 입구 1초 캐시(H6) | 4 |",
}

CHARTS = [
    {
        "id": "a1-visibility",
        "kind": "range",
        "source": PROBLEM1,
        "title": "정시 공개: 새 회차가 보이기까지",
        "subtitle": "정각 재현(회차 101개 공개, 초당 7,000건 급증)을 방식마다 4 ~ 6번 잰 중앙값. 가로축은 로그 눈금이다. "
                    "TTL과 분산 락은 TTL(약 55초)이 끝날 때까지 공개 전 목록을 돌려줬다.",
        "note": "출처: docs/problems/01-정시-공개-트래픽.md, 방식별 요약",
        "log": (10, 100000),
        "tick": tick_ms_s,
        "display": ms_or_s,
        "rows": range_rows([
            ("캐시 없음 (none)", V("48 ms", A1_ROWS["none"]), None, None, False, None),
            ("TTL (ttl)", V("54,986 ms", A1_ROWS["ttl"]), None, None, False, None),
            ("분산 락 (lock)", V("54,996 ms", A1_ROWS["lock"]), None, None, False, None),
            ("공개 구간 키 + 사전 적재", V("122 ms", A1_ROWS["prewarm"]), None, None, True, None),
            ("입구 1초 캐시 (H6)", V("161 ms", A1_ROWS["h6"]), None, None, False, None),
        ]),
    },
    {
        "id": "a1-p95",
        "kind": "range",
        "source": PROBLEM1,
        "title": "정시 공개: 응답 시간 p95",
        "subtitle": "같은 정각 재현. 점은 중앙값, 선은 가장 짧은 값 ~ 긴 값. 가로축은 로그 눈금이다. "
                    "캐시가 없으면 공개 순간 복제본 질의가 약 170배로 뛰어 풀이 바닥났다.",
        "note": "출처: docs/problems/01-정시-공개-트래픽.md, 방식별 요약",
        "log": (10, 10000),
        "tick": tick_ms,
        "display": lambda v: f"{v:,.1f} ms",
        "rows": range_rows([
            ("캐시 없음 (none)", V("2,373.7 ms", A1_ROWS["none"]), V("816.1", A1_ROWS["none"]),
             V("2,668.6 ms", A1_ROWS["none"]), False, None),
            ("TTL (ttl)", V("70.5 ms", A1_ROWS["ttl"]), V("37.7", A1_ROWS["ttl"]),
             V("158.6 ms", A1_ROWS["ttl"]), False, None),
            ("분산 락 (lock)", V("68.3 ms", A1_ROWS["lock"]), V("48.4", A1_ROWS["lock"]),
             V("114.6 ms", A1_ROWS["lock"]), False, None),
            ("공개 구간 키 + 사전 적재", V("71.2 ms", A1_ROWS["prewarm"]), V("43.7", A1_ROWS["prewarm"]),
             V("128.7 ms", A1_ROWS["prewarm"]), True, None),
            ("입구 1초 캐시 (H6)", V("13.4 ms", A1_ROWS["h6"]), V("12.1", A1_ROWS["h6"]),
             V("13.8 ms", A1_ROWS["h6"]), False, None),
        ]),
    },
    {
        "id": "a2-views",
        "kind": "bar",
        "source": PROBLEM2,
        "title": "조회수: 초당 8,000건을 넣었을 때 처리량",
        "subtitle": "조회수를 매번 UPDATE하는 방식과 모아서 반영하는 두 방식. 방식마다 6 ~ 8번 잰 중앙값(건/초). "
                    "Redis 버킷의 p95는 23.2 ms, 매번 UPDATE는 1,672.1 ms였다.",
        "note": "출처: docs/problems/02-조회수-좋아요-집계.md, 방식별 중앙값",
        "tick": tick_count,
        "display": lambda v: f"{v:,.0f}",
        "ref": 8000,
        "ref_label": "넣은 부하 8,000",
        "rows": bar_rows([
            ("매번 UPDATE (direct)", V("3,462", "| `direct` | 8,000 | 8 |"), False, None),
            ("Redis 버킷 + 배치 (redis)", V("7,964", "| `redis` | 8,000 | 7 |"), True, None),
            ("앱 메모리 (memory)", V("7,902", "| `memory` | 8,000 | 6 |"), False, None),
        ]),
    },
    {
        "id": "a3-purchase",
        "kind": "range",
        "source": PROBLEM3,
        "title": "유료 구매: 한 지갑에 몰릴 때 응답 시간 p95",
        "subtitle": "같은 지갑에 구매가 동시에 몰리는 경합 시나리오. 방식마다 6 ~ 7번, 점은 중앙값, 선은 범위. "
                    "제어 없음은 빠르지만 잔액보다 약 21,000건을 더 팔았다.",
        "note": "출처: docs/problems/03-유료-회차-구매.md, 방식별 중앙값(contention p95)",
        "tick": tick_ms,
        "display": lambda v: f"{v:,.1f} ms",
        "rows": range_rows([
            ("제어 없음 (none)", V("403.8 ms", "| `none` | 7 |"), V("388.2", "| `none` | 7 |"),
             V("426.4", "| `none` | 7 |"), False, "정합성 깨짐"),
            ("비관적 락", V("192.3 ms", "| `pessimistic` | 7 |"), V("170.4", "| `pessimistic` | 7 |"),
             V("210.5", "| `pessimistic` | 7 |"), False, None),
            ("낙관적 락", V("698.0 ms", "| `optimistic` | 6 |"), V("666.7", "| `optimistic` | 6 |"),
             V("768.6", "| `optimistic` | 6 |"), False, "재시도 12만 번 넘음"),
            ("조건부 차감", V("209.1 ms", "| `conditional` | 6 |"), V("198.3", "| `conditional` | 6 |"),
             V("227.4", "| `conditional` | 6 |"), True, None),
        ]),
    },
    {
        "id": "b1-scaling",
        "kind": "lines",
        "source": B1,
        "title": "앱 서버 수와 한계 처리량",
        "subtitle": "부하를 단계마다 올리며 p95가 1초를 넘기 직전 단계의 처리량. 1·2대는 B1의 ramp(초당 2,000 ~ 10,800건), "
                    "3대는 A0 6차의 ramp(6,000 ~ 11,500건)다. 1·2대는 앱 CPU가, 3대는 원본 커넥션 풀이 먼저 찼다.",
        "note": "출처: docs/experiments/B1-앱-서버-수.md. 점선은 1대 처리량 × 대수로 계산한 값",
        "tick": tick_count,
        "x": ["1대", "2대", "3대"],
        "series": [
            {"name": "측정", "end_label": "9,875건 (1대의 2.89배)",
             "points": [V("3,414", "| 1 | 3,414"), V("6,772", "| 2 | 6,772"), V("9,875", "| 3 | 9,875")]},
            {"name": "1대 × 대수", "reference": True, "derived": True, "values": [3414, 6828, 10242]},
        ],
    },
    {
        "id": "b2-pool",
        "kind": "lines",
        "source": B2,
        "title": "커넥션 풀 크기와 처리량",
        "subtitle": "앱 3대, 단계마다 넣는 부하를 올린 ramp(11/28 다시 잰 값). "
                    "풀 10은 초당 약 8,400건에서 멈췄고, 풀 100은 10,808건까지 따라갔다(p95 128.9 ms).",
        "note": "출처: docs/experiments/B2-커넥션-풀-크기.md, 다시 잰 값",
        "tick": tick_k,
        "x_title": "단계마다 넣은 부하 (건/초)",
        "x_label_every": 2,
        "x": ["2,000", "2,800", "3,600", "4,400", "5,200", "6,000", "6,800", "7,600", "8,400", "9,200",
              "10,000", "10,800"],
        "series": [
            {"name": "넣은 부하", "reference": True,
             "points": [V(t, "| 단계 목표(초당) |") for t in
                        ["2,000", "2,800", "3,600", "4,400", "5,200", "6,000", "6,800", "7,600", "8,400",
                         "9,200", "10,000", "10,800"]]},
            {"name": "풀 100", "end_label": "풀 100", "end_dy": -2,
             "points": [V(t, "| 풀 100 처리량 | 2,000 | 2,800 | 3,600 | 4,400 | 5,199") for t in
                        ["2,000", "2,800", "3,600", "4,400", "5,199", "5,999", "6,798", "7,351", "8,400",
                         "9,200", "10,002", "10,808"]]},
            {"name": "풀 10", "end_label": "풀 10",
             "points": [V(t, "| 풀 10 처리량 | 2,000 | 2,800 | 3,599") for t in
                        ["2,000", "2,800", "3,599", "4,400", "5,200", "5,999", "6,772", "7,282", "8,240",
                         "8,516", "8,362", "8,344"]]},
        ],
    },
    {
        "id": "g5-brokers",
        "kind": "columns",
        "source": G5,
        "title": "알림 278만 건 적재 속도: Kafka와 RabbitMQ",
        "subtitle": "소비를 멈춰 쌓아 둔 알림 2,779,243건을 한꺼번에 처리할 때의 초당 적재 수. "
                    "Kafka는 파티션이 6개라 소비자 12개가 6개보다 느렸다.",
        "note": "출처: docs/experiments/G5-Kafka와-RabbitMQ.md, 결과",
        "tick": tick_count,
        "categories": ["소비자 3", "소비자 6", "소비자 12"],
        "series": [
            {"name": "Kafka", "points": [V("5,500", "| g5:a | Kafka | 3 |"), V("7,559", "| g5:b | Kafka | 6 |"),
                                         V("6,480", "| g5:c | Kafka | 12 |")]},
            {"name": "RabbitMQ", "points": [V("3,746", "| g5:d | RabbitMQ | 3 |"),
                                            V("4,812", "| g5:e | RabbitMQ | 6 |"),
                                            V("5,250", "| g5:f | RabbitMQ | 12 |")]},
        ],
    },
    {
        "id": "m4-servers",
        "kind": "hgroups",
        "source": M4,
        "title": "느린 서버 한 대: 서버별 초당 요청",
        "subtitle": "app-3의 CPU를 0.3개로 묶고 초당 5,000건. 라운드 로빈은 느린 서버가 시간 초과로 빠졌다 "
                    "들어오기를 되풀이해 오히려 덜 받았다. 전체 p99는 8,638.5 ms 대 102.8 ms.",
        "note": "출처: docs/experiments/M4-느린-서버.md, 서버별(11/29 백업에서 다시 뽑음)",
        "tick": tick_count,
        "categories": ["app-1", "app-2", "app-3 (느림)"],
        "series": [
            {"name": "라운드 로빈", "points": [V("2,023.8", "| app-1 | 2,023.8"), V("2,021.2", "| app-2 | 2,021.2"),
                                           V("170.7", "app-3(느림)")]},
            {"name": "연결 수 최소", "points": [V("2,287.8", "| app-1 | 2,287.8"), V("2,342.5", "| app-2 | 2,342.5"),
                                            V("324.3", "app-3(느림)")]},
        ],
    },
    {
        "id": "m1-replica-drop",
        "kind": "bar",
        "source": M1,
        "title": "복제본이 응답하지 않을 때 실패율",
        "subtitle": "복제본 3306번으로 가는 패킷을 2분 동안 버렸다(부하 5분, 초당 약 5,000건). "
                    "기본 설정은 앱 스레드가 묶여 경로와 상관없이 거의 모든 요청이 실패했다.",
        "note": "출처: docs/incidents/07-M1-네트워크-장애.md. 넘기기 + 소켓 대기 한도는 p99를 402.8 → 160.4 ms로 줄였다",
        "tick": tick_pct,
        "display": lambda v: f"{v:.2f}%",
        "rows": bar_rows([
            ("기본 설정", V("38.90%", "| drop-default |"), False, None),
            ("원본으로 넘기기", V("1.85%", "| drop-fallback |"), False, None),
            ("넘기기 + 소켓 대기 한도", V("1.89%", "| drop-timeout |"), True, None),
        ]),
    },
]


def prepare(chart):
    """그리기 전에 표시 글자와 값을 채운다."""
    for r in chart.get("rows", []):
        r["display"] = chart["display"](r["value"])
    for s in chart.get("series", []):
        if "points" in s:
            s["values"] = [p.value for p in s["points"]]
            s["displays"] = [p.text for p in s["points"]]
        else:
            s["displays"] = [f"{v:,.0f}" for v in s["values"]]
    chart["desc"] = chart["subtitle"]
    return chart


def values(chart):
    """기록과 맞춰 볼 값 (V)을 모두 돌려준다."""
    out = []
    for r in chart.get("rows", []):
        out.append(r["v"])
        for key in ("lo_v", "hi_v"):
            if key in r:
                out.append(r[key])
    for s in chart.get("series", []):
        out.extend(s.get("points", []))
    return out
