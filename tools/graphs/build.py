"""성능 그래프를 다시 만든다.

    python tools/graphs/build.py            # docs/graphs/에 SVG(밝은·어두운)와 README.md를 쓴다
    python tools/graphs/build.py --check    # 지금 파일이 코드와 같은지만 본다(다르면 1로 끝난다)

저장소 루트에서 실행한다. 표준 라이브러리만 쓴다.
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import charts  # noqa: E402
import svgchart  # noqa: E402
import timeseries  # noqa: E402

OUT = Path("docs/graphs")

INTRO = """# 성능 그래프

본 가동(2026-11-26 ~ 11-29)에서 잰 값을 그린 그래프다. 값은 모두 기록 문서에서 그대로 옮겼고, 그림마다 출처를 적었다.
그림 아래 표가 같은 값이다.

- 이 파일과 SVG는 `tools/graphs/build.py`가 만든다. 손으로 고치지 않는다.
- 값을 바꾸려면 기록을 먼저 고치고 `tools/graphs/charts.py`를 맞춘다. 테스트가 기록과 그래프의 값이 같은지 본다.
- 측정 조건(서버 사양, 데이터, 시나리오)은 각 기록에 있다.
"""


TIMESERIES_INTRO = """# 시간에 따른 변화

아래 그래프는 반납 전에 받아 둔 백업의 Prometheus를 다시 띄워(`infra/deploy/replay.sh`) 뽑은 시계열이다.
값은 `docs/graphs/data/`의 CSV에 그대로 있고, 파일 머리에 쓴 식(PromQL)과 주의할 점을 적었다. 그림의 표는 그 CSV다.
"""


def picture(chart_id, alt):
    return (f'<picture>\n  <source media="(prefers-color-scheme: dark)" srcset="{chart_id}-dark.svg">\n'
            f'  <img src="{chart_id}.svg" alt="{alt}" width="720">\n</picture>')


def table(chart):
    kind = chart["kind"]
    if kind == "bar":
        lines = ["| 항목 | 값 |", "|---|---|"]
        lines += [f"| {r['label']} | {r['v'].text} |" for r in chart["rows"]]
    elif kind == "range" and all("lo_v" not in r for r in chart["rows"]):
        lines = ["| 항목 | 중앙값 |", "|---|---|"]
        lines += [f"| {r['label']} | {r['v'].text} |" for r in chart["rows"]]
    elif kind == "range":
        lines = ["| 항목 | 중앙값 | 가장 작은 값 ~ 큰 값 |", "|---|---|---|"]
        lines += [f"| {r['label']} | {r['v'].text} | {r['lo_v'].text} ~ {r['hi_v'].text} |" for r in chart["rows"]]
    elif kind in ("columns", "hgroups"):
        cats = chart["categories"]
        lines = ["| | " + " | ".join(cats) + " |", "|---|" + "---|" * len(cats)]
        lines += [f"| {s['name']} | " + " | ".join(s["displays"]) + " |" for s in chart["series"]]
    else:
        names = [s["name"] + (" (계산)" if s.get("derived") else "") for s in chart["series"]]
        lines = ["| | " + " | ".join(names) + " |", "|---|" + "---|" * len(names)]
        for k, x in enumerate(chart["x"]):
            lines.append(f"| {x} | " + " | ".join(s["displays"][k] for s in chart["series"]) + " |")
    return "\n".join(lines)


def render_all():
    files = {}
    sections = [INTRO]
    for chart in charts.CHARTS:
        chart = charts.prepare(chart)
        for theme, suffix in (("light", ""), ("dark", "-dark")):
            files[OUT / f"{chart['id']}{suffix}.svg"] = svgchart.render(chart, theme)
        sections.append(f"## {chart['title']}\n\n{picture(chart['id'], chart['title'])}\n\n{chart['subtitle']}\n\n"
                        f"{table(chart)}\n\n출처: [{chart['source']}](../../{chart['source']})\n")
    sections.append(TIMESERIES_INTRO)
    for chart in timeseries.charts():
        chart["desc"] = chart["subtitle"]
        for theme, suffix in (("light", ""), ("dark", "-dark")):
            files[OUT / f"{chart['id']}{suffix}.svg"] = svgchart.render(chart, theme)
        data = ", ".join(f"[{f}](data/{f})" for f in chart["data"])
        sections.append(f"## {chart['title']}\n\n{picture(chart['id'], chart['title'])}\n\n{chart['subtitle']}\n\n"
                        f"값(표): {data}  \n기록: [{chart['source']}](../../{chart['source']})\n")
    files[OUT / "README.md"] = "\n".join(sections)
    return files


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="파일을 쓰지 않고 지금 파일과 같은지만 본다")
    args = parser.parse_args()
    files = render_all()
    if args.check:
        stale = [str(p) for p, body in files.items() if not p.exists() or p.read_text() != body]
        if stale:
            print("다시 만들어야 한다: python tools/graphs/build.py\n  " + "\n  ".join(stale))
            return 1
        print(f"그래프 {len(files)}개 파일이 최신이다")
        return 0
    OUT.mkdir(parents=True, exist_ok=True)
    for path, body in files.items():
        path.write_text(body)
    print(f"{len(files)}개 파일을 썼다: {OUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
