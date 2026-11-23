"""사용법은 tools/datagen/README.md에 있다."""
from __future__ import annotations

import argparse
import json
import sys
from datetime import date, datetime, timezone
from pathlib import Path

from . import clova, generate, texts
from .scale import SCALES

DEFAULT_SEED = 20261123
DEFAULT_COMMENT_COUNTS = {"normal": 1500, "criticism": 300, "spoiler": 300, "ad": 300, "abuse": 300}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m datagen")
    sub = parser.add_subparsers(dest="command", required=True)

    g = sub.add_parser("generate", help="표 데이터를 TSV로 만든다")
    g.add_argument("--scale", choices=sorted(SCALES), default="small")
    g.add_argument("--seed", type=int, default=DEFAULT_SEED)
    g.add_argument("--base-date", type=date.fromisoformat, default=None,
                   help="이 날짜 00:00 UTC 이전 회차는 PUBLISHED, 이후는 SCHEDULED가 된다 (기본: 오늘)")
    g.add_argument("--out", type=Path, required=True)

    t = sub.add_parser("texts", help="CLOVA Studio로 작품 소개나 댓글 문장을 만든다")
    t.add_argument("kind", choices=["series", "comments"])
    t.add_argument("--count", type=int, default=None, help="series: 작품 수 (기본 1000)")
    t.add_argument("--model", default=clova.DEFAULT_MODEL)
    t.add_argument("--max-calls", type=int, default=None, help="이번 실행에서 부를 최대 호출 수")
    t.add_argument("--dry-run", action="store_true", help="호출하지 않고 호출 수와 토큰 추정치만 보여 준다")

    args = parser.parse_args(argv)
    if args.command == "generate":
        return _generate(args)
    return _texts(args)


def _generate(args) -> int:
    base = args.base_date or datetime.now(timezone.utc).date()
    result = generate.generate(SCALES[args.scale], args.seed, base, args.out)
    print(json.dumps({"counts": result.counts, **result.details}, ensure_ascii=False, indent=2))
    return 0


def _texts(args) -> int:
    if args.kind == "series":
        plan = clova.series_plan(args.count or 1000)
    else:
        plan = clova.comment_plan(DEFAULT_COMMENT_COUNTS)
    print(f"[{plan.kind}] 더 만들 개수 {sum(plan.to_make.values())}, 예상 호출 {plan.calls}회, "
          f"예상 토큰 약 {plan.estimated_tokens:,} (입력과 출력 합계, 모델 {args.model})")
    if args.dry_run or plan.calls == 0:
        return 0

    try:
        client = clova.ClovaClient.from_env(model=args.model)
    except clova.ClovaError as e:
        print(f"오류: {e}", file=sys.stderr)
        return 1
    try:
        if args.kind == "series":
            made = clova.make_series(client, plan, max_calls=args.max_calls)
        else:
            made = clova.make_comments(client, plan, max_calls=args.max_calls)
    except clova.ClovaError as e:
        print(f"오류: {e} (그때까지 만든 항목은 저장되어 있다. 다시 실행하면 이어서 만든다)", file=sys.stderr)
        return 1
    finally:
        u = client.usage
        print(f"호출 {u.calls}회, 입력 토큰 {u.prompt_tokens:,}, 출력 토큰 {u.completion_tokens:,}")
    print(f"새로 만든 항목 {made}개 -> {texts.DATA_DIR}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
