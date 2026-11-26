"""실행기 계획(plans/auto.py)과 큐(queue.sh)의 규칙을 확인한다. 서버 없이 돈다.

    python3 -m unittest discover -s loadtest/tests
"""
import datetime as dt
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
AUTO = ROOT / "loadtest/plans/auto.py"
QUEUE = ROOT / "loadtest/queue.sh"
KST = dt.timezone(dt.timedelta(hours=9))

# 본 가동 계획 1과 같은 인자(runbook.md 1-4)
PLAN_1 = ["--start", "2026-11-26 12:10", "--until", "2026-11-28 13:30", "--limit", "2000",
          "--a1", "none,ttl,lock,prewarm,edge,skew", "--a1-cycle", "none,ttl,lock,prewarm,edge", "--real", "none,prewarm",
          "--blocks", "b1,a3,a2,d1,d2,d4,f1,c1,e2@2026-11-26T22:08,d3@2026-11-27T22:07,d5,d6,m1,g5,m3,e1,b2,h4,s1,g2,"
                      "h2,b3,c2,c3,m4", "--fill", "a2,a3"]


def generate(args):
    out = subprocess.run(["python3", str(AUTO), *args], capture_output=True, text=True, check=True)
    return out.stdout, out.stderr


def blocks(plan):
    """계획을 묶음 단위로 나눈다: [(at 줄, 묶음 이름, [명령 줄...])]"""
    result, at = [], None
    for line in plan.splitlines():
        line = line.split("#", 1)[0].strip()
        if not line:
            continue
        if line.startswith("at "):
            at = line
        elif line.startswith("block "):
            result.append((at, line[6:], []))
        elif result:
            result[-1][2].append(line)
    return result


class PlanTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.plan, cls.summary = generate(PLAN_1)
        cls.blocks = blocks(cls.plan)

    def test_queue_accepts_every_command(self):
        with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as f:
            f.write(self.plan)
        try:
            subprocess.run(["bash", str(QUEUE), "--check", f.name], check=True, capture_output=True)
        finally:
            os.unlink(f.name)

    def test_every_planned_experiment_has_a_place(self):
        self.assertNotIn("넣지 못한 묶음", self.summary)
        names = {name.split(":")[0] for _, name, _ in self.blocks}
        for kind in ["a1", "a1-real", "a2", "a3", "b1", "b2", "b3", "c1", "c2", "c3", "d1", "d2", "d3", "d4", "d5",
                     "d6", "e1", "e2", "f1", "g2", "g5", "h2", "h4", "m1", "m3", "m4", "s1"]:
            self.assertIn(kind, names)

    def test_times_go_forward_and_pins_hold(self):
        times = [dt.datetime.fromisoformat(at.split()[1].replace("Z", "+00:00")) for at, _, _ in self.blocks]
        self.assertEqual(times, sorted(times))
        starts = {name: t.astimezone(KST) for (at, name, _), t in zip(self.blocks, times)}
        self.assertEqual(starts["e2"], dt.datetime(2026, 11, 26, 22, 8, tzinfo=KST))
        self.assertEqual(starts["d3:2026-11-27"], dt.datetime(2026, 11, 27, 22, 7, tzinfo=KST))
        self.assertEqual(starts["a1-real:none"], dt.datetime(2026, 11, 26, 21, 40, tzinfo=KST))

    def test_blocks_start_from_defaults(self):
        for _, name, lines in self.blocks:
            self.assertEqual(lines[0], "reset", name)

    def test_blocks_wait_for_the_replica_first(self):
        for _, name, lines in self.blocks:
            if name != "끝":
                self.assertEqual(lines[1], "poll 1800 30 sql db-2 --root replica-caught-up.sql", name)

    def test_app_is_warmed_after_every_block_deploy(self):
        for _, name, lines in self.blocks:
            if name == "끝":
                continue
            i = lines.index("deploy app")
            self.assertEqual(lines[i + 2], "warmup mixed RATE=500 DURATION=90s", name)  # 한계 2000의 25%

    def test_reproductions_skip_the_real_publish_hour_and_clean_up(self):
        for at, name, lines in self.blocks:
            if not name.startswith("a1"):
                continue
            prep = dt.datetime.fromisoformat(at.split()[1].replace("Z", "+00:00")).astimezone(KST)
            self.assertTrue(at.endswith("late 12"), name)
            self.assertEqual(prep.minute, 40, name)
            if name.startswith("a1-real"):
                self.assertEqual(prep.hour, 21)
                self.assertNotIn("run schedule-publish COUNT=101", lines)
            else:
                self.assertNotEqual(prep.hour, 21, "22:00 실제 공개와 겹치는 재현")
                self.assertIn("run schedule-publish COUNT=101", lines)
                self.assertEqual(lines[-1], "sql db-1 a1-cleanup.sql")

    def test_each_block_undoes_what_it_starts(self):
        for _, name, lines in self.blocks:
            started = [l.split()[-2] for l in lines if l.startswith("chaos ") and l.endswith(" start") and "consumers" not in l]
            stopped = [l.split()[-2] for l in lines if l.startswith("chaos ") and l.endswith(" stop") and "consumers" not in l]
            self.assertEqual(sorted(started), sorted(stopped), name)
            self.assertEqual(sum(l.startswith("run start ") for l in lines), lines.count("collect"), name)
            if any(l.startswith("bg ") for l in lines):
                self.assertIn("wait", lines[[i for i, l in enumerate(lines) if l.startswith("bg ")][-1]:], name)
            if "sql db-1 f1-index.sql mode=INVISIBLE" in lines:
                self.assertIn("sql db-1 f1-index.sql mode=VISIBLE", lines, name)
            if any("h2-replica-workers.sql" in l for l in lines):
                self.assertEqual([l for l in lines if "h2-replica-workers" in l][-1],
                                 "sql db-2 --root h2-replica-workers.sql workers=4", name)

    def test_notification_blocks_skip_old_events_with_consumers_stopped(self):
        for _, name, lines in self.blocks:
            if "run skip-notifications" not in lines:
                continue
            before = lines[:lines.index("run skip-notifications")]
            self.assertIn("chaos consumers start", before, name)
        for kind in ["g5", "g2", "m3", "e2", "a1-real"]:
            self.assertTrue(any(n.startswith(kind) and "run skip-notifications" in l for _, n, l in self.blocks), kind)

    def test_rates_follow_the_limit(self):
        self.assertIn("run publish-spike PEAK_RPS=2000", self.plan)
        self.assertIn("run start mixed RATE=1000 DURATION=8m", self.plan)  # 한계의 50%
        self.assertIn("run start mixed RATE=600 DURATION=8h", self.plan)  # E2, 30%

    def test_ramps_follow_the_limit(self):
        ramps = {l for l in self.plan.splitlines() if l.startswith("run ramp")}
        self.assertEqual(ramps, {"run ramp STEPS=12 START_RPS=400 STEP_RPS=160"})  # 한계 2000의 20%, 8%씩

    def test_b4_needs_a_rate_and_runs_on_one_app_server(self):
        args = ["--start", "2026-11-28 15:40", "--until", "2026-11-28 17:00", "--limit", "2000", "--blocks", "b4"]
        failed = subprocess.run(["python3", str(AUTO), *args], capture_output=True, text=True)
        self.assertNotEqual(failed.returncode, 0)
        plan, _ = generate(args + ["--b4-rate", "3000"])
        on = [lines for _, name, lines in blocks(plan) if name == "b4:on"][0]
        self.assertIn('set APP_SERVERS="10.10.1.11"', on)
        self.assertIn("set NGINX_RATE_LIMIT=1500", on)
        self.assertIn("run mixed RATE=3000 DURATION=3m", on)

    def test_a1_peak_can_differ_from_the_limit(self):
        plan, _ = generate(["--start", "2026-11-26 12:10", "--until", "2026-11-26 14:30", "--limit", "9000",
                            "--a1-peak", "7000", "--a1-cycle", "prewarm", "--blocks", "d1"])
        self.assertIn("run publish-spike PEAK_RPS=7000", plan)
        self.assertIn("run start mixed RATE=4500 DURATION=8m", plan)  # 배경 부하는 --limit을 따른다

    def test_a1_every_skips_hours(self):
        plan, _ = generate(["--start", "2026-11-26 12:10", "--until", "2026-11-26 18:00", "--limit", "100",
                            "--a1-cycle", "prewarm", "--a1-every", "2"])
        hours = [n for _, n, _ in blocks(plan) if n.startswith("a1")]
        self.assertEqual(len(hours), 3)  # 13:00, 15:00, 17:00 공개


class QueueTest(unittest.TestCase):

    def run_queue(self, plan, env_text):
        with tempfile.TemporaryDirectory() as d:
            env = Path(d) / "servers.env"
            env.write_text(env_text)
            plan_file = Path(d) / "plan.txt"
            plan_file.write_text(plan)
            out = subprocess.run(["bash", str(QUEUE), str(plan_file)], capture_output=True, text=True,
                                 env={**os.environ, "SERVERS_ENV": str(env), "QUEUE_RESULTS": d}, timeout=60)
            return out, env.read_text(), (Path(d) / "servers.env.base").stat().st_mode & 0o777

    def test_reset_restores_the_starting_env_and_late_blocks_are_skipped(self):
        plan = "\n".join([
            "set CACHE_STRATEGY=none", 'set APP_SERVERS="10.10.1.11"', "set APP_ENV_DB_POOL_SIZE=10", "unset VIEW_COUNT_MODE",
            "reset",
            "set PURCHASE_LOCK=none",
            "at 2020-01-01T00:00:00Z late 1",
            "set PURCHASE_LOCK=skipped",
            "at 2020-01-01T00:00:00Z",
            "set VIEW_COUNT_MODE=memory",
        ])
        env = 'CACHE_STRATEGY=prewarm\nAPP_SERVERS="10.10.1.11 10.10.1.12"\nPURCHASE_LOCK=conditional\nVIEW_COUNT_MODE=redis\n'
        out, result, base_mode = self.run_queue(plan, env)
        self.assertEqual(out.returncode, 0, out.stdout + out.stderr)
        self.assertIn("늦어 이 묶음을 건너뛴다", out.stdout)
        self.assertEqual(result, 'CACHE_STRATEGY=prewarm\nAPP_SERVERS="10.10.1.11 10.10.1.12"\nPURCHASE_LOCK=none\n'
                                 'VIEW_COUNT_MODE=memory\n')
        self.assertEqual(base_mode, 0o600)  # 비밀 값이 든 사본

    def test_check_rejects_unknown_commands(self):
        with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as f:
            f.write("set A=1\nreboot app-1\nbg deploy app\n")
        try:
            out = subprocess.run(["bash", str(QUEUE), "--check", f.name], capture_output=True, text=True)
        finally:
            os.unlink(f.name)
        self.assertEqual(out.returncode, 1)
        self.assertIn("reboot", out.stderr)
        self.assertIn("bg deploy", out.stderr)


if __name__ == "__main__":
    unittest.main()
