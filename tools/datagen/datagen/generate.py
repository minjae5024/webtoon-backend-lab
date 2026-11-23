"""표 데이터를 TSV 파일로 만든다.

같은 seed와 base_date를 주면 언제나 같은 파일이 나온다. 표마다 seed에서 갈라진 난수 생성기를 따로 써서,
한 표의 규모를 바꿔도 다른 표의 내용은 그대로다.

파일은 각 표의 기본 키 순서로 쓴다. InnoDB는 기본 키 순서로 넣을 때 가장 빨리 적재한다.
"""
from __future__ import annotations

import json
import math
import random
import time
from array import array
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from . import texts
from .scale import Scale

WEEKDAYS = ["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"]
PUBLISH_HOUR_UTC = 13  # 22:00 KST. 공개 시각은 정각으로만 둔다 (docs/design.md 3.4)
DAY = 86_400
WEEK = 7 * DAY

ONGOING_RATIO = 0.8
SCHEDULED_AHEAD = 2  # 연재 중인 작품마다 미리 등록해 둔 다음 회차 수
PAID_RECENT = 3  # 연재 중인 작품의 최신 공개 회차 중 유료인 회차 수
PAID_PRICE = 300
MIN_EPISODES = SCHEDULED_AHEAD + PAID_RECENT + 1
MAX_SUBSCRIPTIONS = 40
FLUSH_EVERY = 50_000


@dataclass
class SeriesPlan:
    id: int
    weekday: int
    ongoing: bool
    episodes: int
    weight: float
    first_episode_id: int = 0
    created_ts: int = 0


@dataclass
class Result:
    counts: dict[str, int] = field(default_factory=dict)
    details: dict = field(default_factory=dict)


def ts_text(ts: int) -> str:
    return datetime.fromtimestamp(ts, timezone.utc).strftime("%Y-%m-%d %H:%M:%S")


def midnight_utc(d: date) -> int:
    return int(datetime(d.year, d.month, d.day, tzinfo=timezone.utc).timestamp())


class TsvWriter:
    def __init__(self, path: Path):
        self._f = path.open("w", encoding="utf-8", newline="\n")
        self._buf: list[str] = []
        self.rows = 0

    def row(self, *values) -> None:
        self._buf.append("\t".join(str(v) for v in values))
        self.rows += 1
        if len(self._buf) >= FLUSH_EVERY:
            self._flush()

    def _flush(self) -> None:
        if self._buf:
            self._f.write("\n".join(self._buf))
            self._f.write("\n")
            self._buf.clear()

    def close(self) -> None:
        self._flush()
        self._f.close()


def generate(scale: Scale, seed: int, base_date: date, out_dir: Path,
             series_texts: list[dict] | None = None, comment_seeds: list[dict] | None = None) -> Result:
    out_dir.mkdir(parents=True, exist_ok=True)
    base_ts = midnight_utc(base_date)
    result = Result()
    started = time.monotonic()

    def rng(name: str) -> random.Random:
        return random.Random(f"{seed}:{name}")

    if series_texts is None:
        series_texts, source = texts.load_series_texts(rng("series-texts"), scale.series)
        result.details["series_text_source"] = source
    if comment_seeds is None:
        comment_seeds, source = texts.load_comment_seeds(rng("comment-seeds"))
        result.details["comment_seed_source"] = source
    if len(series_texts) < scale.series:
        raise ValueError(f"작품 문장이 {scale.series}개 필요한데 {len(series_texts)}개뿐이다")

    member_created = _members(rng("members"), scale, base_ts, out_dir, result)
    _wallets(rng("wallets"), member_created, base_ts, out_dir, result)
    plans = _plan_series(rng("series"), scale)
    episode_series, episode_publish = _series_and_episodes(rng("episodes"), plans, series_texts, base_date,
                                                           base_ts, out_dir, result)
    _subscriptions(rng("subscriptions"), scale, plans, member_created, base_ts, out_dir, result)
    _likes_and_stats(rng("likes"), scale, plans, episode_series, episode_publish, base_ts, out_dir, result)
    _comments(rng("comments"), scale, plans, episode_series, episode_publish, comment_seeds, base_ts, out_dir,
              result)

    result.details.update({
        "seed": seed,
        "base_date": base_date.isoformat(),
        "elapsed_seconds": round(time.monotonic() - started, 1),
    })
    (out_dir / "summary.json").write_text(
        json.dumps({"counts": result.counts, **result.details}, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8")
    return result


def _members(r: random.Random, scale: Scale, base_ts: int, out: Path, result: Result) -> array:
    created = array("q")
    w = TsvWriter(out / "member.tsv")
    earliest = base_ts - 3 * 365 * DAY
    for member_id in range(1, scale.members + 1):
        ts = r.randint(earliest, base_ts - DAY)
        created.append(ts)
        w.row(member_id, texts.nickname(r), ts_text(ts))
    w.close()
    result.counts["member"] = w.rows
    return created


def _wallets(r: random.Random, member_created: array, base_ts: int, out: Path, result: Result) -> None:
    """잔액이 있는 지갑마다 충전 내역을 하나씩 둔다. 거래 내역 합계와 잔액이 언제나 같아야 한다."""
    wallet = TsvWriter(out / "wallet.tsv")
    ledger = TsvWriter(out / "wallet_ledger.tsv")
    for member_id, joined in enumerate(member_created, start=1):
        if r.random() < 0.35:
            wallet.row(member_id, 0, 0, ts_text(joined))
            continue
        balance = 100 * min(200, max(1, int(r.lognormvariate(2.5, 1.0))))
        charged = r.randint(joined, base_ts - 1)
        wallet.row(member_id, balance, 0, ts_text(charged))
        ledger.row(ledger.rows + 1, member_id, balance, "CHARGE", ts_text(charged))
    wallet.close()
    ledger.close()
    result.counts["wallet"] = wallet.rows
    result.counts["wallet_ledger"] = ledger.rows


def _plan_series(r: random.Random, scale: Scale) -> list[SeriesPlan]:
    """작품마다 공개 요일, 연재 상태, 회차 수, 인기도를 정한다.

    인기도는 지프 분포(1/순위)다. 소수 작품에 구독과 조회가 몰려야 정시 공개와 대량 알림을 재현할 수 있다.
    """
    ranks = list(range(1, scale.series + 1))
    r.shuffle(ranks)
    sizes = [r.lognormvariate(0, 0.5) for _ in range(scale.series)]
    counts = _split(scale.episodes, sizes, MIN_EPISODES)
    return [
        SeriesPlan(id=i + 1, weekday=r.randrange(7), ongoing=r.random() < ONGOING_RATIO, episodes=counts[i],
                   weight=1.0 / ranks[i])
        for i in range(scale.series)
    ]


def _split(total: int, weights: list[float], minimum: int) -> list[int]:
    """total을 weights 비율로 나누되 각 몫이 minimum 이상이고 합이 정확히 total이 되게 한다."""
    if total < minimum * len(weights):
        raise ValueError(f"회차 {total}개로는 작품 {len(weights)}개에 최소 {minimum}화씩 줄 수 없다")
    spare = total - minimum * len(weights)
    s = sum(weights)
    raw = [spare * w / s for w in weights]
    counts = [minimum + math.floor(x) for x in raw]
    order = sorted(range(len(raw)), key=lambda i: raw[i] - math.floor(raw[i]), reverse=True)
    for i in order[: total - sum(counts)]:
        counts[i] += 1
    return counts


def _series_and_episodes(r: random.Random, plans: list[SeriesPlan], series_texts: list[dict], base_date: date,
                         base_ts: int, out: Path, result: Result) -> tuple[array, array]:
    """회차는 매주 같은 요일 같은 시각에 공개된다.

    연재 중인 작품은 base_date 이후의 다음 두 회차가 SCHEDULED로 미리 등록되어 있다.
    base_date와 같은 요일인 작품들은 그날 22:00 KST에 한꺼번에 공개된다. 정시 공개 시나리오가 이 시각을 쓴다.
    """
    series_w = TsvWriter(out / "series.tsv")
    episode_w = TsvWriter(out / "episode.tsv")
    episode_series = array("I")
    episode_publish = array("q")
    scheduled = 0
    next_episode_id = 1

    for plan, text in zip(plans, series_texts):
        days_back = (base_date.weekday() - plan.weekday - 1) % 7 + 1  # base_date보다 앞선 가장 가까운 공개 요일
        last_published = base_ts - days_back * DAY + PUBLISH_HOUR_UTC * 3600
        upcoming = SCHEDULED_AHEAD if plan.ongoing else 0
        if not plan.ongoing:
            last_published -= r.randint(1, 150) * WEEK
        published = plan.episodes - upcoming
        first_publish = last_published - (published - 1) * WEEK

        plan.first_episode_id = next_episode_id
        plan.created_ts = first_publish - WEEK
        series_w.row(plan.id, texts.clean(text["title"])[: texts.MAX_TITLE], texts.author_name(r)[: texts.MAX_AUTHOR],
                     text["genre"], texts.clean(text["synopsis"])[: texts.MAX_SYNOPSIS], WEEKDAYS[plan.weekday],
                     "ONGOING" if plan.ongoing else "COMPLETED", ts_text(plan.created_ts))

        for no in range(1, plan.episodes + 1):
            publish_ts = first_publish + (no - 1) * WEEK
            is_published = publish_ts < base_ts
            paid = plan.ongoing and no > published - PAID_RECENT
            episode_w.row(next_episode_id, plan.id, no, texts.episode_title(r, no),
                          f"/content/{plan.id}/{no}", PAID_PRICE if paid else 0, ts_text(publish_ts),
                          "PUBLISHED" if is_published else "SCHEDULED", ts_text(publish_ts - 3 * DAY))
            episode_series.append(plan.id)
            episode_publish.append(publish_ts)
            scheduled += not is_published
            next_episode_id += 1

    series_w.close()
    episode_w.close()
    result.counts["series"] = series_w.rows
    result.counts["episode"] = episode_w.rows
    result.details["scheduled_episodes"] = scheduled
    result.details["publishing_on_base_date"] = sum(
        1 for p in plans if p.ongoing and p.weekday == base_date.weekday())
    return episode_series, episode_publish


def _subscriptions(r: random.Random, scale: Scale, plans: list[SeriesPlan], member_created: array, base_ts: int,
                   out: Path, result: Result) -> None:
    """회원마다 인기도에 비례해 작품 몇 개를 고른다. 작품별로 모아 (series_id, member_id) 순서로 쓴다."""
    series_ids = [p.id for p in plans]
    cum = []
    acc = 0.0
    for p in plans:
        acc += p.weight
        cum.append(acc)
    by_series = [array("I") for _ in plans]
    for member_id in range(1, scale.members + 1):
        k = min(MAX_SUBSCRIPTIONS, int(r.expovariate(1.0 / scale.subscriptions_per_member)) + 1)
        for series_id in set(r.choices(series_ids, cum_weights=cum, k=k)):
            by_series[series_id - 1].append(member_id)

    w = TsvWriter(out / "subscription.tsv")
    for plan, members in zip(plans, by_series):
        for member_id in members:
            since = max(plan.created_ts, member_created[member_id - 1])
            w.row(plan.id, member_id, ts_text(r.randint(since, base_ts - 1)))
    w.close()
    result.counts["subscription"] = w.rows
    sizes = sorted((len(m) for m in by_series), reverse=True)
    result.details["subscribers_per_series"] = {"max": sizes[0], "median": sizes[len(sizes) // 2],
                                                "min": sizes[-1]}


def _episode_weights(r: random.Random, plans: list[SeriesPlan], episode_series: array, episode_publish: array,
                     base_ts: int) -> list[float]:
    weight_of = {p.id: p.weight for p in plans}
    return [weight_of[s] * (0.5 + r.random()) if pub < base_ts else 0.0
            for s, pub in zip(episode_series, episode_publish)]


def _allocate(r: random.Random, total: int, weights: list[float], cap: int) -> list[int]:
    s = sum(weights)
    counts = []
    for w in weights:
        expected = total * w / s
        n = int(expected) + (1 if r.random() < expected - int(expected) else 0)
        counts.append(min(n, cap))
    return counts


def _likes_and_stats(r: random.Random, scale: Scale, plans: list[SeriesPlan], episode_series: array,
                     episode_publish: array, base_ts: int, out: Path, result: Result) -> None:
    """좋아요 행을 먼저 만들고 like_count를 그 개수로 맞춘다. 대조 보정 배치가 원본과 비교할 수 있어야 한다."""
    weights = _episode_weights(r, plans, episode_series, episode_publish, base_ts)
    counts = _allocate(r, scale.likes, weights, scale.members)
    likes = TsvWriter(out / "episode_like.tsv")
    stats = TsvWriter(out / "episode_stat.tsv")
    member_ids = range(1, scale.members + 1)
    for episode_id, (n, pub) in enumerate(zip(counts, episode_publish), start=1):
        until = min(pub + 30 * DAY, base_ts - 1)
        for member_id in sorted(r.sample(member_ids, n)):
            likes.row(episode_id, member_id, ts_text(r.randint(pub, until)))
        views = n * r.randint(8, 25) + r.randint(0, 50) if pub < base_ts else 0
        stats.row(episode_id, views, n, ts_text(min(until, base_ts - 1) if pub < base_ts else pub))
    likes.close()
    stats.close()
    result.counts["episode_like"] = likes.rows
    result.counts["episode_stat"] = stats.rows


_MODERATION = {"normal": ("APPROVED", ""), "criticism": ("APPROVED", ""), "spoiler": ("APPROVED", ""),
               "ad": ("BLOCKED", "AD"),
               "abuse": ("BLOCKED", "ABUSE")}
_LABEL_RATIO = {"normal": 0.86, "criticism": 0.05, "spoiler": 0.04, "ad": 0.03, "abuse": 0.02}


def _comments(r: random.Random, scale: Scale, plans: list[SeriesPlan], episode_series: array,
              episode_publish: array, seeds: list[dict], base_ts: int, out: Path, result: Result) -> None:
    """이미 판별이 끝난 과거 댓글이다. 광고와 비난은 BLOCKED, 비판을 포함한 나머지는 APPROVED다."""
    by_label = {label: [s["text"] for s in seeds if s["label"] == label] for label in texts.COMMENT_LABELS}
    labels = [label for label in texts.COMMENT_LABELS if by_label[label]]
    label_weights = [_LABEL_RATIO[label] for label in labels]
    weights = _episode_weights(r, plans, episode_series, episode_publish, base_ts)
    counts = _allocate(r, scale.comments, weights, 10_000)
    w = TsvWriter(out / "episode_comment.tsv")
    for episode_id, (n, pub) in enumerate(zip(counts, episode_publish), start=1):
        until = min(pub + 7 * DAY, base_ts - 1)
        for _ in range(n):
            label = r.choices(labels, weights=label_weights)[0]
            status, reason = _MODERATION[label]
            w.row(w.rows + 1, episode_id, r.randint(1, scale.members),
                  texts.vary_comment(r, r.choice(by_label[label])), status, reason, ts_text(r.randint(pub, until)))
    w.close()
    result.counts["episode_comment"] = w.rows
