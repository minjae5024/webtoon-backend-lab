import os
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "tools" / "graphs"))

import build  # noqa: E402
import charts  # noqa: E402


def setUpModule():
    os.chdir(ROOT)


class RecordValueTest(unittest.TestCase):
    """그래프의 값이 기록 문서에 그대로 있는지 본다. 기록에 없는 값은 그릴 수 없다."""

    def test_every_value_is_on_a_line_of_its_record(self):
        for chart in charts.CHARTS:
            lines = (ROOT / chart["source"]).read_text().splitlines()
            for v in charts.values(charts.prepare(chart)):
                with self.subTest(chart=chart["id"], value=v.text, anchor=v.anchor):
                    self.assertTrue(any(v.anchor in line and v.text in line for line in lines),
                                    f"{chart['source']}에 '{v.anchor}'와 '{v.text}'가 함께 있는 줄이 없다")

    def test_values_without_a_record_are_marked_as_derived(self):
        for chart in charts.CHARTS:
            for s in chart.get("series", []):
                if "points" not in s:
                    with self.subTest(chart=chart["id"], series=s["name"]):
                        self.assertTrue(s.get("derived"), "기록에 없는 계열은 derived로 표시하고 출처에 계산식을 적는다")
                        self.assertIn("계산", chart["note"])

    def test_number_parsing_keeps_commas_and_decimals(self):
        self.assertEqual(charts.num("54,986 ms"), 54986)
        self.assertEqual(charts.num("2,373.7 ms"), 2373.7)
        self.assertEqual(charts.num("38.90%"), 38.9)


class OutputTest(unittest.TestCase):
    def test_committed_files_match_the_generator(self):
        for path, body in build.render_all().items():
            with self.subTest(path=str(path)):
                self.assertTrue(path.exists(), "python tools/graphs/build.py로 다시 만든다")
                self.assertEqual(path.read_text(), body, "python tools/graphs/build.py로 다시 만든다")

    def test_each_chart_has_light_and_dark_svg_that_parse(self):
        files = build.render_all()
        for chart in charts.CHARTS:
            for suffix in ("", "-dark"):
                path = build.OUT / f"{chart['id']}{suffix}.svg"
                with self.subTest(path=str(path)):
                    root = ET.fromstring(files[path])
                    self.assertEqual(root.get("role"), "img")
                    self.assertEqual(root.find("{http://www.w3.org/2000/svg}title").text, chart["title"])

    def test_readme_shows_a_table_for_each_chart(self):
        readme = build.render_all()[build.OUT / "README.md"]
        for chart in charts.CHARTS:
            with self.subTest(chart=chart["id"]):
                self.assertIn(f'srcset="{chart["id"]}-dark.svg"', readme)
                self.assertIn(chart["source"], readme)


if __name__ == "__main__":
    unittest.main()
