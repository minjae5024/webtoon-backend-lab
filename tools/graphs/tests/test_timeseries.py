import hashlib
import os
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "tools" / "graphs"))

import timeseries  # noqa: E402


def setUpModule():
    os.chdir(ROOT)


class DataFileTest(unittest.TestCase):
    """백업에서 뽑은 CSV는 받은 그대로여야 한다. 고친 흔적이 있으면 실패한다."""

    def test_csv_files_match_their_checksums(self):
        sums = (timeseries.DATA / "SHA256SUMS").read_text().splitlines()
        self.assertEqual(len(sums), 6)
        for line in sums:
            digest, name = line.split()
            with self.subTest(file=name):
                self.assertEqual(hashlib.sha256((timeseries.DATA / name).read_bytes()).hexdigest(), digest)

    def test_every_csv_names_its_queries(self):
        for chart in timeseries.charts():
            for name in chart["data"]:
                with self.subTest(file=name):
                    comments = "\n".join(timeseries.header_comments(name))
                    self.assertIn(" = ", comments, "쓴 PromQL을 # 줄에 남긴다")


class RecordAgreementTest(unittest.TestCase):
    """시계열과 기록이 같은 실행을 가리키고, 같은 수를 말하는지 본다."""

    def test_runs_in_the_csv_are_named_in_the_records(self):
        expected = {
            "d7.csv": "docs/incidents/13-D7-원본-장애와-승격.md",
            "a1_none.csv": "docs/problems/01-정시-공개-트래픽.md",
            "a1_ttl.csv": "docs/problems/01-정시-공개-트래픽.md",
            "a1_prewarm.csv": "docs/problems/01-정시-공개-트래픽.md",
            "iops.csv": "docs/experiments/A0-한계-지점.md",
            "e2.csv": "docs/experiments/E2-장시간.md",
        }
        for name, record in expected.items():
            text = (ROOT / record).read_text()
            ids = [i for i in timeseries.testids(name) if i in text]
            with self.subTest(file=name):
                self.assertTrue(ids, f"{name}의 testid가 {record}에 없다")

    def test_d7_totals_equal_the_recorded_request_count(self):
        d = timeseries.load("d7.csv")
        total = d["ok_total"][-1] + d["failed_total"][-1]
        record = (ROOT / "docs/incidents/13-D7-원본-장애와-승격.md").read_text()
        self.assertEqual(total, 1903746)
        self.assertIn("1,903,746", record)
        self.assertIn(f"{d['failed_total'][-1]:,.0f}", record)

    def test_d7_subtitle_claim_about_successes_holds(self):
        d = timeseries.load("d7.csv")
        at = {t: v for t, v in zip(d["time_utc"], d["ok_total"])}
        gap = at[timeseries.utc("2026-11-29T07:23:23Z")] - at[timeseries.utc("2026-11-29T07:22:53Z")]
        self.assertEqual(gap, 6)
        self.assertIn("30초 동안 성공한 요청은 6건뿐", timeseries.d7_chart()["subtitle"])

    def test_per_second_uses_the_window_and_keeps_gaps(self):
        self.assertEqual(timeseries.per_second([0, 5, 15, None, 45], 5, 1), [None, 1.0, 2.0, None, None])
        self.assertEqual(timeseries.per_second([0, 5, 15, 30], 5, 3), [None, None, None, 2.0])


if __name__ == "__main__":
    unittest.main()
