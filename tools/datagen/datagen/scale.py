from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class Scale:
    members: int
    series: int
    episodes: int
    subscriptions_per_member: float  # 평균 구독 수
    likes: int  # 좋아요 총량 (근사치)
    comments: int  # 댓글 총량 (근사치)


SCALES = {
    # docs/design.md 4.3의 목표 규모
    "full": Scale(members=1_000_000, series=1_000, episodes=100_000, subscriptions_per_member=4.0,
                  likes=1_500_000, comments=200_000),
    # 로컬 개발과 CI
    "small": Scale(members=10_000, series=50, episodes=2_000, subscriptions_per_member=4.0,
                   likes=15_000, comments=2_000),
    # 단위 테스트
    "tiny": Scale(members=500, series=12, episodes=240, subscriptions_per_member=3.0,
                  likes=800, comments=200),
}
