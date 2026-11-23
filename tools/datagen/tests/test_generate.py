import hashlib
import re
import tempfile
import unittest
from collections import Counter, defaultdict
from datetime import date, datetime, timezone
from pathlib import Path

from datagen import generate as g
from datagen import texts
from datagen.scale import SCALES

BASE = date(2026, 11, 27)  # 금요일
SQL_DIR = Path(__file__).resolve().parent.parent / "sql"


def read(out: Path, table: str) -> list[list[str]]:
    with (out / f"{table}.tsv").open(encoding="utf-8") as f:
        return [line.rstrip("\n").split("\t") for line in f]


def ts(text: str) -> datetime:
    return datetime.strptime(text, "%Y-%m-%d %H:%M:%S").replace(tzinfo=timezone.utc)


def digest(out: Path) -> dict[str, str]:
    return {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(out.glob("*.tsv"))}


class GenerateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.out = Path(cls.tmp.name) / "a"
        cls.scale = SCALES["tiny"]
        cls.result = g.generate(cls.scale, seed=7, base_date=BASE, out_dir=cls.out)
        cls.rows = {t: read(cls.out, t) for t in cls.result.counts}

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_same_seed_produces_identical_files(self):
        again = Path(self.tmp.name) / "b"
        g.generate(self.scale, seed=7, base_date=BASE, out_dir=again)
        self.assertEqual(digest(self.out), digest(again))

    def test_different_seed_produces_different_files(self):
        other = Path(self.tmp.name) / "c"
        g.generate(self.scale, seed=8, base_date=BASE, out_dir=other)
        self.assertNotEqual(digest(self.out)["member.tsv"], digest(other)["member.tsv"])

    def test_row_counts_match_scale(self):
        c = self.result.counts
        self.assertEqual(c["member"], self.scale.members)
        self.assertEqual(c["wallet"], self.scale.members)
        self.assertEqual(c["series"], self.scale.series)
        self.assertEqual(c["episode"], self.scale.episodes)
        self.assertEqual(c["episode_stat"], self.scale.episodes)

    def test_column_counts_match_load_sql(self):
        """load.sql의 열 목록과 TSV의 열 수가 어긋나면 적재 때 값이 밀린다."""
        sql = (SQL_DIR / "load.sql").read_text(encoding="utf-8")
        for table, columns in re.findall(r"INTO TABLE (\w+).*?\n\s*\((.*?)\)", sql, re.S):
            expected = len([c for c in columns.split(",") if c.strip()])
            widths = {len(r) for r in self.rows[table]}
            self.assertEqual(widths, {expected}, table)

    def test_primary_keys_are_unique(self):
        keys = {"member": (0,), "wallet": (0,), "wallet_ledger": (0,), "series": (0,), "episode": (0,),
                "subscription": (0, 1), "episode_like": (0, 1), "episode_stat": (0,), "episode_comment": (0,)}
        for table, cols in keys.items():
            values = [tuple(r[i] for i in cols) for r in self.rows[table]]
            self.assertEqual(len(values), len(set(values)), table)

    def test_rows_are_written_in_primary_key_order(self):
        for table, cols in {"subscription": (0, 1), "episode_like": (0, 1), "episode": (0,)}.items():
            values = [tuple(int(r[i]) for i in cols) for r in self.rows[table]]
            self.assertEqual(values, sorted(values), table)

    def test_references_point_to_existing_rows(self):
        members = {r[0] for r in self.rows["member"]}
        series = {r[0] for r in self.rows["series"]}
        episodes = {r[0] for r in self.rows["episode"]}
        self.assertLessEqual({r[1] for r in self.rows["episode"]}, series)
        self.assertLessEqual({r[0] for r in self.rows["subscription"]}, series)
        self.assertLessEqual({r[1] for r in self.rows["subscription"]}, members)
        self.assertLessEqual({r[1] for r in self.rows["wallet_ledger"]}, members)
        self.assertLessEqual({r[0] for r in self.rows["episode_like"]}, episodes)
        self.assertLessEqual({r[1] for r in self.rows["episode_like"]}, members)
        self.assertLessEqual({r[1] for r in self.rows["episode_comment"]}, episodes)
        self.assertLessEqual({r[2] for r in self.rows["episode_comment"]}, members)

    def test_wallet_balance_equals_ledger_total(self):
        ledger = Counter()
        for r in self.rows["wallet_ledger"]:
            ledger[r[1]] += int(r[2])
        for member_id, balance, *_ in self.rows["wallet"]:
            self.assertEqual(int(balance), ledger[member_id])
            self.assertGreaterEqual(int(balance), 0)

    def test_like_count_equals_like_rows(self):
        likes = Counter(r[0] for r in self.rows["episode_like"])
        for episode_id, views, like_count, _ in self.rows["episode_stat"]:
            self.assertEqual(int(like_count), likes[episode_id])
            self.assertGreaterEqual(int(views), int(like_count))

    def test_episode_schedule_follows_series_weekday_and_base_date(self):
        series = {r[0]: r for r in self.rows["series"]}
        by_series = defaultdict(list)
        base = datetime(2026, 11, 27, tzinfo=timezone.utc)
        for r in self.rows["episode"]:
            by_series[r[1]].append(r)
            published_at = ts(r[6])
            self.assertEqual((published_at.hour, published_at.minute, published_at.second), (13, 0, 0))
            self.assertEqual(g.WEEKDAYS[published_at.weekday()], series[r[1]][5])
            self.assertEqual(r[7], "PUBLISHED" if published_at < base else "SCHEDULED")

        for series_id, eps in by_series.items():
            self.assertEqual([int(e[2]) for e in eps], list(range(1, len(eps) + 1)))
            scheduled = [e for e in eps if e[7] == "SCHEDULED"]
            ongoing = series[series_id][6] == "ONGOING"
            self.assertEqual(len(scheduled), g.SCHEDULED_AHEAD if ongoing else 0)
            paid = [int(e[2]) for e in eps if e[5] != "0"]
            if ongoing:
                self.assertEqual(paid, [int(e[2]) for e in eps[-(g.SCHEDULED_AHEAD + g.PAID_RECENT):]])
            else:
                self.assertEqual(paid, [])

    def test_some_series_publish_on_base_date_evening(self):
        """정시 공개 시나리오는 base_date 22:00 KST에 여러 작품이 한꺼번에 공개되는 것을 쓴다."""
        at = "2026-11-27 13:00:00"
        self.assertGreater(sum(1 for r in self.rows["episode"] if r[6] == at), 0)
        self.assertEqual(self.result.details["publishing_on_base_date"],
                         sum(1 for r in self.rows["episode"] if r[6] == at))

    def test_subscriptions_are_skewed_toward_popular_series(self):
        sizes = self.result.details["subscribers_per_series"]
        self.assertGreater(sizes["max"], 3 * sizes["median"])

    def test_text_fields_fit_schema_and_tsv(self):
        for r in self.rows["series"]:
            self.assertLessEqual(len(r[1]), texts.MAX_TITLE)
            self.assertLessEqual(len(r[2]), texts.MAX_AUTHOR)
            self.assertIn(r[3], texts.GENRES)
        for r in self.rows["member"]:
            self.assertLessEqual(len(r[1]), texts.MAX_NICKNAME)
        for r in self.rows["episode_comment"]:
            self.assertLessEqual(len(r[3]), texts.MAX_COMMENT)
            self.assertIn((r[4], r[5]), {("APPROVED", ""), ("BLOCKED", "AD"), ("BLOCKED", "ABUSE")})

    def test_timestamps_are_before_base_date_except_scheduled(self):
        base = datetime(2026, 11, 27, tzinfo=timezone.utc)
        for table, col in {"member": 2, "subscription": 2, "episode_like": 2, "episode_comment": 6,
                           "wallet_ledger": 4}.items():
            self.assertTrue(all(ts(r[col]) < base for r in self.rows[table]), table)


class SplitTest(unittest.TestCase):
    def test_split_keeps_total_and_minimum(self):
        counts = g._split(1000, [1.0, 2.0, 0.1, 5.0], minimum=6)
        self.assertEqual(sum(counts), 1000)
        self.assertGreaterEqual(min(counts), 6)

    def test_split_rejects_too_small_total(self):
        with self.assertRaises(ValueError):
            g._split(10, [1.0, 1.0], minimum=6)


if __name__ == "__main__":
    unittest.main()
