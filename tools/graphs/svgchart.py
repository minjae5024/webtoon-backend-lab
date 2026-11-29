"""표준 라이브러리만으로 정적 SVG 차트를 그린다.

GitHub 문서에 넣는 그림이라 상호작용은 없다. 값은 막대 끝의 라벨과 그림 아래의 표로 읽는다.
색과 선 규격은 tools/graphs/README.md의 "그리는 규칙"을 따른다.
"""

import math
from xml.sax.saxutils import escape

FONT = ("system-ui, -apple-system, 'Segoe UI', 'Apple SD Gothic Neo', 'Malgun Gothic', "
        "'Noto Sans KR', 'Noto Sans CJK KR', sans-serif")

THEMES = {
    "light": {
        "surface": "#ffffff", "ink": "#191919", "ink2": "#666666", "grid": "#e7e7e7",
        "axis": "#c2c2c2", "muted": "#b9b9b9", "series": ["#257de0", "#f47230", "#00b894"],
    },
    "dark": {
        "surface": "#191919", "ink": "#efefef", "ink2": "#9c9c9c", "grid": "#303030",
        "axis": "#474747", "muted": "#5e5e5e", "series": ["#338ced", "#e76624", "#00a888"],
    },
}

WIDTH = 720
PAD_L = 16
PAD_R = 24


def text_width(text, size):
    """글자 폭을 어림한다. 한글은 글꼴 크기만큼, 숫자와 영문은 그 절반 남짓이다."""
    width = 0.0
    for ch in text:
        if ord(ch) >= 0x1100:
            width += size * 1.0
        elif ch in " .,:·":
            width += size * 0.32
        elif ch.isupper():
            width += size * 0.66
        else:
            width += size * 0.56
    return width


def nice_ticks(lo, hi, count=5):
    """lo ~ hi를 덮는 깔끔한 눈금. 1, 2, 2.5, 5의 10배수 간격이다."""
    span = hi - lo
    raw = span / count
    mag = 10 ** math.floor(math.log10(raw))
    for step in (1, 2, 2.5, 5, 10):
        if raw <= step * mag:
            step *= mag
            break
    start = math.floor(lo / step) * step
    ticks = []
    v = start
    while v <= hi + step * 0.999:
        ticks.append(round(v, 10))
        v += step
    return ticks


def fmt_tick(v, compact):
    if compact and abs(v) >= 1000:
        k = v / 1000
        return f"{k:g}K"
    if v == int(v):
        return f"{int(v):,}"
    return f"{v:,.1f}"


class Canvas:
    def __init__(self, theme, title, subtitle, desc):
        self.t = THEMES[theme]
        self.parts = []
        self.title = title
        self.subtitle = subtitle
        self.desc = desc

    def text(self, x, y, s, size=12, ink="ink", anchor="start", weight=None, baseline="middle"):
        w = f' font-weight="{weight}"' if weight else ""
        self.parts.append(
            f'<text x="{x:.1f}" y="{y:.1f}" font-size="{size}" fill="{self.t[ink]}" '
            f'text-anchor="{anchor}" dominant-baseline="{baseline}"{w}>{escape(s)}</text>')

    def line(self, x1, y1, x2, y2, color, width=1, dash=None, cap="butt"):
        d = f' stroke-dasharray="{dash}"' if dash else ""
        self.parts.append(
            f'<line x1="{x1:.1f}" y1="{y1:.1f}" x2="{x2:.1f}" y2="{y2:.1f}" stroke="{color}" '
            f'stroke-width="{width}" stroke-linecap="{cap}"{d}/>')

    def path(self, d, fill="none", stroke=None, width=None, extra=""):
        s = f' stroke="{stroke}" stroke-width="{width}"' if stroke else ""
        self.parts.append(f'<path d="{d}" fill="{fill}"{s}{extra}/>')

    def circle(self, x, y, r, fill):
        # 겹치는 선 위에서도 보이도록 바탕색 고리(2px)를 두른다
        self.parts.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{r + 2}" fill="{self.t["surface"]}"/>')
        self.parts.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{r}" fill="{fill}"/>')

    def svg(self, height):
        head = (
            f'<svg xmlns="http://www.w3.org/2000/svg" width="{WIDTH}" height="{height:.0f}" '
            f'viewBox="0 0 {WIDTH} {height:.0f}" role="img" font-family="{escape(FONT, {chr(34): "&quot;"})}">'
            f'<title>{escape(self.title)}</title><desc>{escape(self.desc)}</desc>'
            f'<rect width="{WIDTH}" height="{height:.0f}" fill="{self.t["surface"]}"/>')
        return head + "".join(self.parts) + "</svg>\n"


def hbar_path(x0, x1, y, h, r=4):
    """기준선 쪽은 각지고 값 쪽 끝만 4px 둥근 가로 막대."""
    if x1 - x0 <= r:
        return f"M{x0:.1f},{y:.1f}H{x1:.1f}V{y + h:.1f}H{x0:.1f}Z"
    return (f"M{x0:.1f},{y:.1f}H{x1 - r:.1f}Q{x1:.1f},{y:.1f} {x1:.1f},{y + r:.1f}"
            f"V{y + h - r:.1f}Q{x1:.1f},{y + h:.1f} {x1 - r:.1f},{y + h:.1f}H{x0:.1f}Z")


def vbar_path(x, w, y0, y1, r=4):
    """기준선(y0) 쪽은 각지고 위쪽 끝만 둥근 세로 막대."""
    if y0 - y1 <= r:
        return f"M{x:.1f},{y0:.1f}V{y1:.1f}H{x + w:.1f}V{y0:.1f}Z"
    return (f"M{x:.1f},{y0:.1f}V{y1 + r:.1f}Q{x:.1f},{y1:.1f} {x + r:.1f},{y1:.1f}"
            f"H{x + w - r:.1f}Q{x + w:.1f},{y1:.1f} {x + w:.1f},{y1 + r:.1f}V{y0:.1f}Z")


def header(c, legend=None):
    """제목, 조건, 범례를 그리고 그림이 시작할 y를 돌려준다."""
    c.text(PAD_L, 24, c.title, size=16, weight="600")
    y = 46
    for line in wrap(c.subtitle, WIDTH - PAD_L - PAD_R - 16, 12):
        c.text(PAD_L, y, line, size=12, ink="ink2")
        y += 18
    if legend:
        x = PAD_L
        y += 4
        for name, color, dashed in legend:
            if dashed:
                c.line(x, y, x + 16, y, color, width=2, dash="4 3")
            else:
                c.path(f"M{x},{y - 5}h10v10h-10Z", fill=color, extra=' rx="2"')
            c.text(x + 22, y, name, size=12, ink="ink2")
            x += 22 + text_width(name, 12) + 20
        y += 18
    return y + 8


def footer(c, y, note):
    c.text(PAD_L, y + 4, note, size=11, ink="ink2")
    return y + 20


def wrap(text, width, size):
    lines, cur = [], ""
    for word in text.split(" "):
        trial = f"{cur} {word}".strip()
        if text_width(trial, size) > width and cur:
            lines.append(cur)
            cur = word
        else:
            cur = trial
    if cur:
        lines.append(cur)
    return lines


def x_axis(c, scale, ticks, y_top, y_bottom, fmt):
    for v in ticks:
        x = scale(v)
        c.line(x, y_top, x, y_bottom, c.t["grid"])
        c.text(x, y_bottom + 14, fmt(v), size=11, ink="ink2", anchor="middle")


def bar_chart(theme, chart):
    """가로 막대. 행마다 막대 하나, 끝에 값 라벨. 강조할 행만 시리즈 색이다."""
    c = Canvas(theme, chart["title"], chart["subtitle"], chart["desc"])
    rows = chart["rows"]
    top = header(c) + (18 if chart.get("ref") else 0)
    label_w = max(text_width(r["label"], 13) for r in rows) + 14
    value_w = max(text_width(r["display"] + ("  " + r["note"] if r.get("note") else ""), 12) for r in rows) + 16
    x0 = PAD_L + label_w
    x1 = WIDTH - PAD_R - value_w
    hi = max(max(r["value"] for r in rows), chart.get("ref", 0)) * 1.1
    ticks = nice_ticks(0, hi, 5)
    span = ticks[-1]
    scale = lambda v: x0 + (x1 - x0) * v / span  # noqa: E731
    pitch, h = 32, 16
    y_bottom = top + pitch * len(rows)
    x_axis(c, scale, ticks, top - 4, y_bottom, chart["tick"])
    c.line(x0, top - 4, x0, y_bottom, c.t["axis"])
    for i, r in enumerate(rows):
        y = top + pitch * i + (pitch - h) / 2
        color = c.t["series"][0] if r.get("emph") else c.t["muted"]
        c.text(x0 - 10, y + h / 2, r["label"], size=13, anchor="end")
        c.path(hbar_path(x0, scale(r["value"]), y, h), fill=color)
        end = scale(r["value"]) + 8
        c.text(end, y + h / 2, r["display"], size=12, weight="600" if r.get("emph") else None)
        if r.get("note"):
            c.text(end + text_width(r["display"], 12) + 10, y + h / 2, r["note"], size=12, ink="ink2")
    if chart.get("ref"):
        x = scale(chart["ref"])
        c.line(x, top - 8, x, y_bottom, c.t["ink2"], width=1, dash="4 3")
        c.text(x, top - 14, chart["ref_label"], size=11, ink="ink2", anchor="middle")
    return c.svg(footer(c, y_bottom + 30, chart["note"]))


def range_chart(theme, chart):
    """점(중앙값)과 선(가장 작은 값 ~ 큰 값). 반복 측정의 흔들림을 함께 보인다."""
    c = Canvas(theme, chart["title"], chart["subtitle"], chart["desc"])
    rows = chart["rows"]
    top = header(c) + 6
    label_w = max(text_width(r["label"], 13) for r in rows) + 14
    value_w = max(text_width(r["display"] + ("  " + r["note"] if r.get("note") else ""), 12) for r in rows) + 18
    x0 = PAD_L + label_w + 8
    x1 = WIDTH - PAD_R - value_w
    if chart.get("log"):
        lo_t, hi_t = chart["log"]
        ticks = [10 ** e for e in range(int(math.log10(lo_t)), int(math.log10(hi_t)) + 1)]
        scale = lambda v: x0 + (x1 - x0) * (math.log10(v) - math.log10(lo_t)) / (math.log10(hi_t) - math.log10(lo_t))  # noqa: E731
    else:
        ticks = nice_ticks(0, max(r["hi"] for r in rows), 5)
        scale = lambda v: x0 + (x1 - x0) * v / ticks[-1]  # noqa: E731
    pitch = 32
    y_bottom = top + pitch * len(rows)
    x_axis(c, scale, ticks, top - 4, y_bottom, chart["tick"])
    for i, r in enumerate(rows):
        y = top + pitch * i + pitch / 2
        color = c.t["series"][0] if r.get("emph") else c.t["muted"]
        c.text(PAD_L + label_w - 6, y, r["label"], size=13, anchor="end")
        c.line(scale(r["lo"]), y, scale(r["hi"]), y, color, width=2, cap="round")
        c.circle(scale(r["value"]), y, 5, color)
        end = scale(r["hi"]) + 12
        c.text(end, y, r["display"], size=12, weight="600" if r.get("emph") else None)
        if r.get("note"):
            c.text(end + text_width(r["display"], 12) + 10, y, r["note"], size=12, ink="ink2")
    return c.svg(footer(c, y_bottom + 30, chart["note"]))


def column_chart(theme, chart):
    """묶은 세로 막대. 시리즈는 둘까지, 범례와 막대 위 값 라벨을 함께 둔다."""
    c = Canvas(theme, chart["title"], chart["subtitle"], chart["desc"])
    series = chart["series"]
    colors = c.t["series"]
    top = header(c, [(s["name"], colors[i], False) for i, s in enumerate(series)]) + 12
    plot_h = 220
    y0 = top + plot_h
    hi = max(max(s["values"]) for s in series)
    ticks = nice_ticks(0, hi, 5)
    tick_w = max(text_width(chart["tick"](t), 11) for t in ticks) + 10
    x0 = PAD_L + tick_w
    x1 = WIDTH - PAD_R
    scale = lambda v: y0 - plot_h * v / ticks[-1]  # noqa: E731
    for t in ticks:
        y = scale(t)
        c.line(x0, y, x1, y, c.t["axis"] if t == 0 else c.t["grid"])
        c.text(x0 - 8, y, chart["tick"](t), size=11, ink="ink2", anchor="end")
    cats = chart["categories"]
    band = (x1 - x0) / len(cats)
    bar_w = min(24, (band * 0.5 - 2 * (len(series) - 1)) / len(series))
    group_w = bar_w * len(series) + 2 * (len(series) - 1)
    for j, cat in enumerate(cats):
        gx = x0 + band * j + (band - group_w) / 2
        for i, s in enumerate(series):
            x = gx + i * (bar_w + 2)
            v = s["values"][j]
            c.path(vbar_path(x, bar_w, y0, scale(v)), fill=colors[i])
            c.text(x + bar_w / 2, scale(v) - 8, s["displays"][j], size=11, ink="ink2", anchor="middle")
        c.text(x0 + band * j + band / 2, y0 + 16, cat, size=12, anchor="middle")
    return c.svg(footer(c, y0 + 40, chart["note"]))


def line_chart(theme, chart):
    """x가 순서 있는 단계인 꺾은선. 기준선(비례, 넣은 부하)은 회색 점선이다."""
    c = Canvas(theme, chart["title"], chart["subtitle"], chart["desc"])
    series = chart["series"]
    data_colors = iter(c.t["series"])
    styled = []
    for s in series:
        if s.get("reference"):
            styled.append((s, c.t["ink2"], True))
        else:
            styled.append((s, next(data_colors), False))
    top = header(c, [(s["name"], color, dashed) for s, color, dashed in styled]) + 8
    plot_h = 230
    y0 = top + plot_h
    hi = max(max(s["values"]) for s in series)
    ticks = nice_ticks(0, hi, 5)
    tick_w = max(text_width(chart["tick"](t), 11) for t in ticks) + 10
    x0 = PAD_L + tick_w
    end_w = max(text_width(s["end_label"], 12) for s in series if s.get("end_label")) + 16
    x1 = WIDTH - PAD_R - end_w
    xs = chart["x"]
    step = (x1 - x0 - 24) / (len(xs) - 1)
    xpos = lambda k: x0 + 12 + step * k  # noqa: E731
    scale = lambda v: y0 - plot_h * v / ticks[-1]  # noqa: E731
    for t in ticks:
        y = scale(t)
        c.line(x0, y, x1, y, c.t["axis"] if t == 0 else c.t["grid"])
        c.text(x0 - 8, y, chart["tick"](t), size=11, ink="ink2", anchor="end")
    every = chart.get("x_label_every", 1)
    for k, label in enumerate(xs):
        if k % every == 0 or k == len(xs) - 1:
            c.text(xpos(k), y0 + 16, label, size=11, ink="ink2", anchor="middle")
    if chart.get("x_title"):
        c.text((x0 + x1) / 2, y0 + 36, chart["x_title"], size=11, ink="ink2", anchor="middle")
    for s, color, dashed in styled:
        pts = " ".join(f"{'M' if k == 0 else 'L'}{xpos(k):.1f},{scale(v):.1f}" for k, v in enumerate(s["values"]))
        dash = ' stroke-dasharray="5 4"' if dashed else ""
        c.path(pts, stroke=color, width=1.5 if dashed else 2,
               extra=f' stroke-linejoin="round" stroke-linecap="round"{dash}')
        if not dashed:
            for k, v in enumerate(s["values"]):
                c.circle(xpos(k), scale(v), 4, color)
        if s.get("end_label"):
            k = len(s["values"]) - 1
            c.text(xpos(k) + 12, scale(s["values"][k]) + s.get("end_dy", 0), s["end_label"], size=12, ink="ink2")
    bottom = y0 + (52 if chart.get("x_title") else 34)
    return c.svg(footer(c, bottom, chart["note"]))


def hgroup_chart(theme, chart):
    """묶은 가로 막대. 항목마다 시리즈 막대를 위아래로 붙이고(2px 간격), 끝에 값 라벨을 둔다."""
    c = Canvas(theme, chart["title"], chart["subtitle"], chart["desc"])
    series = chart["series"]
    colors = c.t["series"]
    top = header(c, [(s["name"], colors[i], False) for i, s in enumerate(series)])
    cats = chart["categories"]
    label_w = max(text_width(cat, 13) for cat in cats) + 14
    value_w = max(text_width(d, 12) for s in series for d in s["displays"]) + 16
    x0 = PAD_L + label_w
    x1 = WIDTH - PAD_R - value_w
    ticks = nice_ticks(0, max(max(s["values"]) for s in series) * 1.05, 5)
    scale = lambda v: x0 + (x1 - x0) * v / ticks[-1]  # noqa: E731
    h, gap, pad = 14, 2, 14
    group_h = h * len(series) + gap * (len(series) - 1)
    pitch = group_h + pad * 2
    y_bottom = top + pitch * len(cats)
    x_axis(c, scale, ticks, top - 4, y_bottom, chart["tick"])
    c.line(x0, top - 4, x0, y_bottom, c.t["axis"])
    for j, cat in enumerate(cats):
        gy = top + pitch * j + pad
        c.text(x0 - 10, gy + group_h / 2, cat, size=13, anchor="end")
        for i, s in enumerate(series):
            y = gy + i * (h + gap)
            v = s["values"][j]
            c.path(hbar_path(x0, scale(v), y, h), fill=colors[i])
            c.text(scale(v) + 8, y + h / 2, s["displays"][j], size=12)
    return c.svg(footer(c, y_bottom + 30, chart["note"]))


def panel_chart(theme, chart):
    """시간이 가로축인 작은 그림 여러 장. 패널마다 세로축이 따로이고 가로축(시각)은 같다.

    값이 없는 시각(None)은 선을 끊는다. 사건(장애 주입, 공개 시각)은 모든 패널을 지나는 세로선으로 표시한다.
    """
    c = Canvas(theme, chart["title"], chart["subtitle"], chart["desc"])
    colors = c.t["series"]
    names = []
    for panel in chart["panels"]:
        for s in panel["series"]:
            if s["name"] not in names:
                names.append(s["name"])
    single = chart.get("single_color") or len(names) == 1
    legend = None if single else [(n, colors[i], False) for i, n in enumerate(names)]
    top = header(c, legend) + 8
    xs = chart["x"]
    x_lo, x_hi = chart.get("x_range", (xs[0], xs[-1]))
    def visible(values):
        return [v for xv, v in zip(xs, values) if v is not None and x_lo <= xv <= x_hi]

    all_ticks = [nice_ticks(0, max(v for s in p["series"] for v in visible(s["values"])) * 1.05, 3)
                 for p in chart["panels"]]
    tick_w = max(text_width(p["tick"](t), 11) for p, ticks in zip(chart["panels"], all_ticks) for t in ticks) + 10
    end_w = max((text_width(s.get("end_label", ""), 11) for p in chart["panels"] for s in p["series"]), default=0)
    x0 = PAD_L + tick_w
    x1 = WIDTH - PAD_R - (end_w + 12 if end_w else 0)
    xpos = lambda v: x0 + (x1 - x0) * (v - x_lo) / (x_hi - x_lo)  # noqa: E731
    color_of = {n: colors[0] if single else colors[i] for i, n in enumerate(names)}
    y = top
    panel_h = chart.get("panel_height", 110)
    first_plot_top = None
    for panel, ticks in zip(chart["panels"], all_ticks):
        c.text(x0, y + 6, panel["title"], size=12, weight="600")
        y_top = y + 22
        y_bot = y_top + panel_h
        first_plot_top = first_plot_top or y_top
        scale = lambda v, t=ticks, a=y_top, b=y_bot: b - (b - a) * v / t[-1]  # noqa: E731
        for t in ticks:
            c.line(x0, scale(t), x1, scale(t), c.t["axis"] if t == 0 else c.t["grid"])
            c.text(x0 - 8, scale(t), panel["tick"](t), size=11, ink="ink2", anchor="end")
        for s in panel["series"]:
            color = color_of[s["name"]]
            d, pen = [], False
            for xv, v in zip(xs, s["values"]):
                if v is None or not (x_lo <= xv <= x_hi):
                    pen = False
                    continue
                d.append(f"{'L' if pen else 'M'}{xpos(xv):.1f},{scale(min(v, ticks[-1])):.1f}")
                pen = True
            if d:
                c.path("".join(d), stroke=color, width=2, extra=' stroke-linejoin="round" stroke-linecap="round"')
            if s.get("end_label"):
                last = [(xv, v) for xv, v in zip(xs, s["values"]) if v is not None and x_lo <= xv <= x_hi][-1]
                c.text(xpos(last[0]) + 8, scale(last[1]) + s.get("end_dy", 0), s["end_label"], size=11, ink="ink2")
        for note_x, note in panel.get("notes", []):
            c.text(xpos(note_x), y_top + 10, note, size=11, ink="ink2", anchor="middle")
        y = y_bot + 14
    plot_bottom = y - 14
    for mx, label in chart.get("markers", []):
        x = xpos(mx)
        c.line(x, first_plot_top - 4, x, plot_bottom, c.t["ink2"], width=1, dash="3 3")
    labels = [(mx, label) for mx, label in chart.get("markers", []) if label]
    marker_y = plot_bottom + 32
    for k, (mx, label) in enumerate(labels):
        c.text(xpos(mx), marker_y + 15 * k, label, size=11, ink="ink2", anchor="middle")
    for tx, label in chart["x_ticks"]:
        c.text(xpos(tx), plot_bottom + 14, label, size=11, ink="ink2", anchor="middle")
    bottom = marker_y + 15 * len(labels) + (2 if labels else -8)
    return c.svg(footer(c, bottom + 10, chart["note"]))


RENDERERS = {"bar": bar_chart, "range": range_chart, "columns": column_chart, "lines": line_chart,
             "hgroups": hgroup_chart, "panels": panel_chart}


def render(chart, theme):
    return RENDERERS[chart["kind"]](theme, chart)
