"""실행기(infra/deploy/runner.sh) 계획을 만든다. 실험 묶음을 시간표의 빈자리에 채우고, 정각마다 정시 공개 재현(A1)을 넣는다.

    python3 loadtest/plans/auto.py --start now --until "2026-11-28 13:30" --limit 2000 \\
        --a1-cycle none,ttl,lock,prewarm,edge --real none,prewarm \\
        --blocks "b1,a3,a2,d1,d2,d4,f1,c1,e2@2026-11-26T22:08,d3@2026-11-27T22:07" --fill a2,a3 > /tmp/plan.txt
    infra/deploy/runner.sh start /tmp/plan.txt

시각은 모두 KST로 받는다("now", "HH:MM", "YYYY-MM-DD HH:MM"). 계획 파일의 at은 UTC다. 시간표 요약은 표준 오류로 나온다.

자리 잡는 순서
  1. 고정 묶음(이름@시각)
  2. 22:00 실제 공개(--real의 방식을 날마다 하나씩). 21:40에 준비한다. 그날 22:00에는 재현을 넣지 않는다
  3. 정각 재현(A1): 매시 40분에 준비하고 정각에 공개, 5분 뒤 끝난다. 앞의 것과 겹치면 뺀다
  4. 나머지 묶음(--blocks 순서)을 빈 시간에 채운다. 들어가지 않으면 뒤의 짧은 묶음을 먼저 넣는다
  5. 그래도 시간이 남으면 --fill 묶음(핵심 반복 측정)을 되풀이해 채운다

묶음마다 reset(기본값과 끝내지 않은 주입 정리)으로 시작해 필요한 설정만 바꾸고 배포한다. 묶음 하나만 건너뛰거나
도중에 멈춰도 다음 묶음은 기본값에서 시작한다. 분은 어림값이다. 늦어지면 다음 묶음이 바로 이어서 시작하고,
정각 재현은 12분보다 늦으면 건너뛴다.
"""
import argparse
import datetime as dt
import itertools
import sys

KST = dt.timezone(dt.timedelta(hours=9))
APPS = ["10.10.1.11", "10.10.1.12", "10.10.1.13"]
FALLBACK = [("APP_ENV_DB_REPLICA_FALLBACK", "true"), ("APP_ENV_DB_REPLICA_CONNECTION_TIMEOUT", "1000")]
MARGIN = 2  # 묶음 사이 여유(분)

p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
p.add_argument("--start", default="now")
p.add_argument("--until", required=True)
p.add_argument("--limit", type=int, required=True, help="A0의 한계 처리량(초당 요청 수). PEAK_RPS와 부하 비율의 기준")
p.add_argument("--a1", default="", help="정각 재현 방식을 이 순서로 한 번씩: none ttl lock prewarm edge skew")
p.add_argument("--a1-cycle", default="", help="--a1을 다 쓴 뒤 되풀이할 방식")
p.add_argument("--a1-every", type=int, default=1, help="정각 재현을 몇 시간마다 넣을지")
p.add_argument("--a1-peak", type=int, default=0, help="정시 공개 급증의 PEAK_RPS. 비우면 --limit. 한계를 다시 재도 A1은 앞선 측정과 같은 값으로 맞춘다")
p.add_argument("--b4-rate", type=int, default=0, help="B4의 부하(초당). 앱 1대 구성의 한계(B1의 1대 결과)의 2배를 넣는다. 없으면 B4를 넣지 못한다")
p.add_argument("--a1-count", type=int, default=101, help="재현 회차 수. full 데이터의 금요일 22:00 공개가 101개다(예행의 작은 데이터는 작품이 50개)")
p.add_argument("--real", default="", help="22:00 실제 공개의 방식을 날짜순으로: none prewarm notify -(재지 않음)")
p.add_argument("--blocks", default="")
p.add_argument("--fill", default="")
a = p.parse_args()
L = a.limit


def r(share):
    return max(1, round(L * share))


# ramp는 한계의 20%에서 시작해 8%씩 12단계, 한계의 108%까지 오른다. 한 대나 작은 풀처럼 한계가 낮은 구성은 더 일찍 멈춘다.
# 범위를 한계에 맞추지 않으면(기본 200 ~ 2,400) 4,600건/초에서도 버티는 구성에서 한계에 닿지 않는다(본 가동 A0)
RAMP = f"run ramp STEPS=12 START_RPS={max(1, round(L * .2))} STEP_RPS={max(1, round(L * .08))}"


def kst(text, after=None):
    now = dt.datetime.now(KST).replace(second=0, microsecond=0)
    if text == "now":
        return now + dt.timedelta(minutes=2)
    if "T" in text or " " in text and "-" in text:
        return dt.datetime.fromisoformat(text.replace(" ", "T")).replace(tzinfo=KST)
    h, m = map(int, text.split(":"))
    base = after or now
    t = base.replace(hour=h, minute=m)
    return t if t >= base else t + dt.timedelta(days=1)


def pre(*settings, skip=False):
    """묶음의 시작: 기본값으로 되돌리고, (알림 실험이면 쌓인 공개 이벤트를 건너뛰고) 설정을 바꿔 배포한다."""
    # 복제본이 앞 묶음의 쓰기를 다 적용할 때까지 기다린다(최대 30분). 밀린 채로 시작하면 복제본에서 읽는 측정이
    # 모두 낡은 데이터를 본다(본 가동 1일차 A0 4차 뒤 9분 넘게 밀렸다)
    out = ["reset", "poll 1800 30 sql db-2 --root replica-caught-up.sql"]
    if skip:
        # 소비자가 돌고 있으면 Kafka가 오프셋 옮기기를 거절한다. 멈추고 옮긴다. 다음 reset이 기준값으로 되돌린다
        out += ["chaos consumers start", "sleep 5", "run skip-notifications"]
    out += [f"set {k}={v}" for k, v in settings]
    # 앱을 다시 배포했으면 측정 전에 90초 예열한다(배포를 건너뛰면 큐가 하지 않는다)
    return out + ["deploy app", "deploy edge", f"warmup mixed RATE={r(.25)} DURATION=90s"]


def background(note, minutes, rate=0.5):
    return [f"note {note} 배경 부하(한계의 {round(rate * 100)}%)", f"run start mixed RATE={r(rate)} DURATION={minutes}m"]


def inject(inj, before, hold):
    return [f"sleep {before}", f"chaos {inj} start", f"sleep {hold}", f"chaos {inj} stop"]


def wait_notifications(at, limit):
    return [f"poll {limit} 20 sql db-1 notifications-done.sql at={at}", f"sql db-1 d3-notifications.sql at={at}"]


WARM = 2  # 예열 90초와 그 앞뒤. 앱을 다시 배포하는 묶음이 대부분이라 모든 묶음에 더한다


def block(name):
    """묶음 이름 → (분, 줄). 이름은 실험:조건이다."""
    minutes, lines = block_lines(name)
    return minutes + WARM, lines


def block_lines(name):
    kind, _, arg = name.partition(":")
    if kind == "a2":
        return 13, pre(("VIEW_COUNT_MODE", arg)) + [
            f"note A2 조회수 {arg}, 초당 1000", "run views-total", "run views-likes RATE=1000 DURATION=2m", "sleep 120",
            "run views-total", f"note A2 조회수 {arg}, 한계의 80%", f"run views-likes RATE={r(.8)} DURATION=2m", "sleep 120",
            "run views-total"]
    if kind == "a3":
        out = pre(("PURCHASE_LOCK", arg)) + ["run ids", f"note A3 구매 {arg}"]
        for mode in ["realistic", "contention", "duplicate"]:
            out += [f"run purchase MODE={mode}", "run verify-purchases"]
        return 14, out
    if kind == "b1":
        servers = " ".join(APPS[:int(arg)])
        return 17, pre() + [f'set APP_SERVERS="{servers}"', "deploy edge", f"note B1 앱 서버 {arg}대", RAMP]
    if kind == "b2":
        return 17, pre(("APP_ENV_DB_POOL_SIZE", arg), ("APP_ENV_DB_REPLICA_POOL_SIZE", arg)) + [
            f"note B2 커넥션 풀 {arg}", RAMP]
    if kind == "c1":
        return 16, pre() + [
            "note C1 기준, 쓰기 부하 없음", "bg lag 120", "run write-read", "wait",
            "set VIEW_COUNT_MODE=direct", "deploy app", f"note C1 쓰기 부하(direct 조회수, 한계의 80%)",
            f"run start views-likes RATE={r(.8)} DURATION=6m", "sleep 60", "bg lag 120", "run write-read", "wait", "collect"]
    if kind == "h2":
        return 13, pre(("VIEW_COUNT_MODE", "direct")) + [
            f"sql db-2 --root h2-replica-workers.sql workers={arg}", f"note H2 복제 적용 스레드 {arg}, 쓰기 부하(한계의 80%)",
            f"run start views-likes RATE={r(.8)} DURATION=5m", "sleep 60", "bg lag 120", "run write-read", "wait",
            "collect", "sql db-2 --root h2-replica-workers.sql workers=4"]
    if kind == "f1":
        return 12, pre() + [
            "sql db-1 f1-explain.sql", "sql db-1 f1-index.sql mode=INVISIBLE", "sql db-1 f1-explain.sql",
            f"note F1 인덱스 끔, 한계의 50%", f"run mixed RATE={r(.5)} DURATION=2m", "sql db-1 f1-index.sql mode=VISIBLE"]
    if kind == "d1":
        return 10, pre() + background("D1", 8) + inject("cache-redis", 120, 180) + ["collect"]
    if kind == "d2":
        return 13, pre() + ["run views-total"] + background("D2", 8) + inject("counter-redis", 120, 180) + [
            "collect", "sleep 120", "run views-total"]
    if kind == "d4":
        return 10, pre() + background("D4", 8) + [
            "sleep 60", "chaos LATENCY_MS=5000 llm-delay start", "sleep 180", "chaos llm-delay stop", "sleep 30",
            "chaos llm-fail start", "sleep 150", "chaos llm-fail stop", "collect"]
    if kind == "d5":
        settings = FALLBACK if arg == "after" else []
        label = "수정 후(원본으로 넘기기)" if arg == "after" else "수정 전"
        return 10, pre(*settings) + background(f"D5 {label}", 8) + inject("replica", 120, 180) + ["collect"]
    if kind == "d6":
        return 10, pre() + background("D6", 8) + inject("APP=2 app-kill", 120, 60) + ["collect"]
    if kind == "m1":
        extra = [("APP_ENV_DB_URL_EXTRA", '"&connectTimeout=1000&socketTimeout=3000"')]
        settings, inj = {
            "delay": (FALLBACK, "TARGET=db-1 DELAY=100ms net-delay"),
            "loss": (FALLBACK, "TARGET=db-1 LOSS=5% net-loss"),
            "drop-default": ([], "TARGET=db-2 PORT=3306 net-drop"),
            "drop-fallback": (FALLBACK, "TARGET=db-2 PORT=3306 net-drop"),
            "drop-timeout": (FALLBACK + extra, "TARGET=db-2 PORT=3306 net-drop"),
        }[arg]
        return 8, pre(*settings) + background(f"M1 {arg}", 5) + inject(inj, 60, 120) + ["collect"]
    if kind == "m3":
        return 20, pre(("WORKER_SERVERS", f'"{APPS[0]} {APPS[1]}"'), ("NOTIFICATION_CONSUME", "true"), skip=True) + [
            "note M3 worker 2대, 알림", "sql db-1 publish-now.sql count=20", *wait_notifications("latest", 600),
            "note M3 worker 2대, 조회수", "run views-total", "run views-likes RATE=500 DURATION=2m", "sleep 120",
            "run views-total", "note M3 worker 1대 종료", "chaos APP=1 app-kill start", "sql db-1 publish-now.sql count=20",
            *wait_notifications("latest", 600), "chaos APP=1 app-kill stop"]
    if kind == "e1":
        settings = [("APP_ENV_SERVER_SHUTDOWN", "immediate")] if arg == "immediate" else []
        how = "DRAIN=true FORCE_RECREATE=true" if arg == "drain" else "FORCE_RECREATE=true"
        return 9, pre(*settings) + background(f"E1 {arg}", 5) + ["sleep 60", f"deploy {how} app", "collect"]
    if kind == "g5":
        conc = {"a": 3, "b": 6, "c": 12, "d": 3, "e": 6, "f": 12, "g": 6}[arg]
        broker = "kafka" if arg in "abc" else "rabbitmq"
        settings = [("NOTIFICATION_CONSUME", "true"), ("NOTIFICATION_SEND_BROKER", broker)]
        if conc != 3:
            settings.append(("APP_ENV_APP_NOTIFICATION_SENDER_CONCURRENCY", conc))
        if arg == "g":
            settings.append(("APP_ENV_SPRING_RABBITMQ_LISTENER_SIMPLE_PREFETCH", 1))
        label = f"G5-{arg} {broker}, 소비자 {conc}" + (", prefetch 1" if arg == "g" else "")
        return 18, pre(*settings, skip=True) + [
            "chaos consumers start", f"note {label}", "sql db-1 publish-now.sql count=100", "sleep 90",
            "chaos consumers stop", *wait_notifications("latest", 900)]
    if kind == "g2":
        settings = [("APP_ENV_SPRING_KAFKA_CONSUMER_MAXPOLLRECORDS", 50)] if arg == "poll50" else []
        return 15, pre(*settings, skip=True) + [
            "chaos consumers start", f"note G2 느린 소비, {arg}", "sql db-1 publish-now.sql count=100", "sleep 60",
            "chaos LATENCY_MS=2000 push-delay start", "chaos consumers stop", "sleep 600", "chaos push-delay stop",
            "chaos consumers start"]
    if kind == "s1":
        settings = [("PURCHASE_SERVERS", f'"{APPS[2]}"')] if arg == "split" else []
        label = "구매 전용 서버(app-3)" if arg == "split" else "한 덩어리"
        return 8, pre(*settings) + [
            f"note S1 {label}, 구매 폭주 배경", "run start purchase MODE=contention RATE=4 DURATION=5m",
            f"note S1 {label}, 한계의 60%", f"run mixed RATE={r(.6)} DURATION=4m", "collect"]
    if kind == "h4":
        return 18, pre() + [
            "note H4 배경 구매(초당 100)", "run start purchase MODE=realistic RATE=100 DURATION=15m", "sleep 60",
            "sql db-1 h4-ddl.sql kind=instant", "sql db-1 h4-ddl.sql kind=cleanup",
            "sql db-1 h4-ddl.sql kind=inplace", "sql db-1 h4-ddl.sql kind=cleanup",
            "sql db-1 h4-ddl.sql kind=copy", "sql db-1 h4-ddl.sql kind=cleanup",
            # 메타데이터 락: 끝나지 않은 트랜잭션 뒤에 ALTER가 줄을 서면 그 뒤의 구매도 막힌다
            "bg sql db-1 h4-mdl-holder.sql seconds=60", "sleep 5", "bg sql db-1 h4-ddl.sql kind=instant", "sleep 10",
            "sql db-1 --root h4-locks.sql", "wait", "sql db-1 h4-ddl.sql kind=cleanup",
            # 같은 상황에서 ALTER가 3초만 기다리고 포기하게 한다
            "bg sql db-1 h4-mdl-holder.sql seconds=30", "sleep 5", "sql db-1 h4-ddl.sql kind=instant lwt=3",
            "sql db-1 --root h4-locks.sql", "wait", "sql db-1 h4-ddl.sql kind=cleanup", "collect"]
    if kind == "b3":
        settings = [("APP_ENV_SPRING_THREADS_VIRTUAL_ENABLED", "true")] if arg == "on" else []
        return 17, pre(*settings) + [f"note B3 가상 스레드 {arg}", RAMP]
    if kind == "b4":
        # 3대의 한계를 2배로 넘기면 부하 발생기(load-1 한 대)가 먼저 한계에 닿는다. 앱 1대로 용량을 줄이고 그 한계의 2배를 넣는다
        if not a.b4_rate:
            raise SystemExit("b4에는 --b4-rate(앱 1대 한계의 2배)가 필요하다")
        settings = [("APP_SERVERS", f'"{APPS[0]}"')] + ([("NGINX_RATE_LIMIT", a.b4_rate // 2)] if arg == "on" else [])
        label = f"입구 제한 초당 {a.b4_rate // 2}" if arg == "on" else "제한 없음"
        return 9, pre(*settings) + [f"note B4 앱 1대에 초당 {a.b4_rate}(그 한계의 2배), {label}",
                                    f"run mixed RATE={a.b4_rate} DURATION=3m", "sleep 60"]
    if kind == "c2":
        return 12, pre() + [
            "run views-total", "note C2 조회 부하 중 worker(app-1) 강제 종료", "run start views-likes RATE=500 DURATION=4m",
            *inject("APP=1 app-kill", 90, 30), "collect", "sleep 180", "run views-total"]
    if kind == "c3":
        off = arg == "noaof"
        return 11, pre() + [
            "run views-total", f"note C3 집계 Redis 강제 종료, AOF {'끔' if off else '켬'}",
            "run start views-likes RATE=500 DURATION=3m", *(["chaos counter-aof start"] if off else []),
            *inject("counter-kill", 90, 5), "collect", *(["chaos counter-aof stop"] if off else []), "sleep 150",
            "run views-total"]
    if kind == "m4":
        settings = [("NGINX_LB", "least_conn")] if arg == "least" else []
        return 9, pre(*settings) + [
            "chaos APP=3 CPUS=0.3 slow-app start", f"note M4 느린 app-3, 분배 {arg}", f"run mixed RATE={r(.5)} DURATION=3m",
            "chaos APP=3 slow-app stop"]
    if kind == "e2":
        return 8 * 60 + 5, pre(skip=True) + [
            "chaos consumers stop", f"note E2 장시간, 알림 켬, 한계의 30%", f"run start mixed RATE={r(.3)} DURATION=8h",
            "collect", "chaos consumers start"]
    if kind == "d3":
        at = f"{arg}T13:00:00"  # 그날 22:00 KST 공개
        return 45, pre() + [
            "note D3 따라잡기, 소비자 3", "chaos consumers stop", *wait_notifications(at, 1800), "chaos consumers start",
            "sleep 5", "run skip-notifications", "set APP_ENV_APP_NOTIFICATION_SENDER_CONCURRENCY=6", "set NOTIFICATION_CONSUME=true",
            "deploy app", "chaos consumers start", "note D3 따라잡기, 소비자 6", "sql db-1 publish-now.sql count=100",
            "sleep 90", "chaos consumers stop", *wait_notifications("latest", 1200)]
    raise SystemExit(f"모르는 묶음: {name}")


def a1(method, real_date=None):
    """정시 공개 측정. real_date가 있으면 그날 22:00의 실제 공개(재현 회차를 넣지 않는다)."""
    settings = {"none": [("CACHE_STRATEGY", "none")], "ttl": [("CACHE_STRATEGY", "ttl")],
                "lock": [("CACHE_STRATEGY", "lock")], "prewarm": [], "skew": [],
                "edge": [("CACHE_STRATEGY", "none"), ("NGINX_MICROCACHE", "1s")],
                "notify": [("NOTIFICATION_CONSUME", "true")]}[method]
    label = {"edge": "입구 1초 캐시(H6)", "skew": "prewarm, app-2 시계 +3초(M2)", "notify": "prewarm, 알림 켬"}.get(method, method)
    out = pre(*settings, skip=real_date is not None)
    out += ["chaos TARGET=app-2 SKEW=3 clock-skew start"] if method == "skew" else []
    out += ["run ids"] if real_date else [f"run schedule-publish COUNT={a.a1_count}"]
    out += [f"note A1 {'실제 공개' if real_date else '정각 재현'}, {label}", f"run publish-spike PEAK_RPS={a.a1_peak or L}"]
    out += ["chaos TARGET=app-2 SKEW=3 clock-skew stop"] if method == "skew" else []
    # 재현 회차를 '오늘 공개' 목록에서 뺀다. 목록은 그날 공개분을 500개까지 돌려주므로, 두지 않으면 재현할 때마다 커진다
    out += [] if real_date else ["sql db-1 a1-cleanup.sql"]
    minutes = 25
    if method == "notify":
        # 공개분의 알림이 끝날 때까지 둔다. 다음 묶음의 배포가 발송을 끊지 않게
        out += wait_notifications(f"{real_date}T13:00:00", 1800)
        minutes = 60
    return minutes, out


def expand(spec):
    groups = {"a2": ["direct", "redis", "memory"], "a3": ["none", "pessimistic", "optimistic", "conditional"],
              "b1": ["1", "2"], "b2": ["10", "100"], "d5": ["before", "after"], "e1": ["immediate", "graceful", "drain"],
              "m1": ["delay", "loss", "drop-default", "drop-fallback", "drop-timeout"], "g5": list("abcdefg"),
              "g2": ["default", "poll50"], "s1": ["mono", "split"], "h2": ["1", "8"], "b3": ["off", "on"],
              "b4": ["off", "on"], "c3": ["aof", "noaof"], "m4": ["rr", "least"]}
    out = []
    for item in filter(None, (s.strip() for s in spec.split(","))):
        name, _, star = item.partition("*")
        for _ in range(int(star or 1)):
            out += [f"{name}:{x}" for x in groups[name]] if name in groups else [name]
    return out


start = kst(a.start)
until = kst(a.until, after=start)
slots = []  # (시작, 끝, 이름, 분, 줄, late)


def free(t0, t1):
    return all(t1 + dt.timedelta(minutes=MARGIN) <= s0 or t0 >= s1 + dt.timedelta(minutes=MARGIN) for s0, s1, *_ in slots)


def place(t0, name, minutes, lines, late=None):
    slots.append((t0, t0 + dt.timedelta(minutes=minutes), name, minutes, lines, late))


# 1. 고정 묶음
rest = []
for item in expand(a.blocks):
    name, _, when = item.partition("@")
    if not when:
        rest.append(name)
        continue
    t = kst(when, after=start)
    if name == "d3":
        name = f"d3:{t.date().isoformat()}"
    minutes, lines = block(name)
    place(t, name, minutes, lines)

# 2. 22:00 실제 공개
reals = [m for m in a.real.split(",") if m]
day = start.replace(hour=21, minute=40)
day = day if day >= start else day + dt.timedelta(days=1)
while day + dt.timedelta(minutes=25) <= until and reals:
    method = reals.pop(0)
    if method != "-":
        minutes, lines = a1(method, day.date().isoformat())
        if free(day, day + dt.timedelta(minutes=minutes)):
            place(day, f"a1-real:{method}", minutes, lines, late=12)
        else:
            print(f"경고: {day:%m/%d} 22:00 실제 공개 자리가 고정 묶음과 겹쳐 뺐다", file=sys.stderr)
    day += dt.timedelta(days=1)

# 3. 정각 재현
methods = itertools.chain([m for m in a.a1.split(",") if m], itertools.cycle([m for m in a.a1_cycle.split(",") if m] or [None]))
hour = (start + dt.timedelta(minutes=20)).replace(minute=0) + dt.timedelta(hours=1)
count = 0
while hour + dt.timedelta(minutes=5) <= until:
    t0 = hour - dt.timedelta(minutes=20)
    if t0 >= start and not (hour.hour == 22) and free(t0, hour + dt.timedelta(minutes=5)):
        if count % a.a1_every == 0:
            method = next(methods)
            if method is None:
                break
            minutes, lines = a1(method)
            place(t0, f"a1:{method}", minutes, lines, late=12)
        count += 1
    hour += dt.timedelta(hours=1)

# 4, 5. 빈 시간 채우기
fill = itertools.cycle(expand(a.fill)) if a.fill else iter(())
gaps, cursor = [], start
for s0, s1, *_ in sorted(slots):
    if s0 - dt.timedelta(minutes=MARGIN) > cursor:
        gaps.append((cursor, s0 - dt.timedelta(minutes=MARGIN)))
    cursor = max(cursor, s1 + dt.timedelta(minutes=MARGIN))
if cursor < until:
    gaps.append((cursor, until))
LOOKAHEAD = 3  # 앞 묶음이 들어가지 않을 때 뒤에서 몇 개까지 당겨 올지. 순서를 크게 흩뜨리지 않게 작게 둔다
waiting = None  # 들어가지 않아 다음 빈 시간으로 넘긴 반복 측정
for g0, g1 in gaps:
    t = g0
    while True:
        room = (g1 - t).total_seconds() / 60
        pick = next((n for n in rest[:LOOKAHEAD] if block(n)[0] <= room), None)
        if pick:
            rest.remove(pick)
        elif not rest and a.fill:
            waiting = waiting or next(fill)
            if block(waiting)[0] > room:
                break
            pick, waiting = waiting, None
        else:
            break
        minutes, lines = block(pick)
        place(t, pick, minutes, lines)
        t += dt.timedelta(minutes=minutes + MARGIN)

# 계획 파일
utc = lambda t: t.astimezone(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
out = [f"# auto.py {' '.join(sys.argv[1:])}", f"# {start:%m/%d %H:%M} ~ {until:%m/%d %H:%M} KST, 한계 {L}/s"]
for t0, t1, name, minutes, lines, late in sorted(slots):
    out += ["", f"# {t0:%m/%d %H:%M} ~ {t1:%H:%M} KST  {name} (약 {minutes}분)",
            f"at {utc(t0)}" + (f" late {late}" if late else ""), f"block {name}"] + lines
out += ["", "# 끝: 기본값으로", f"at {utc(until)}", "block 끝", "reset", "deploy app", "deploy edge"]
print("\n".join(out))

# 시간표 요약
print(f"{start:%m/%d %H:%M} ~ {until:%m/%d %H:%M} KST, 묶음 {len(slots)}개", file=sys.stderr)
for t0, t1, name, *_ in sorted(slots):
    print(f"  {t0:%m/%d %H:%M} ~ {t1:%H:%M}  {name}", file=sys.stderr)
if rest:
    print(f"자리가 없어 넣지 못한 묶음: {', '.join(rest)}", file=sys.stderr)
