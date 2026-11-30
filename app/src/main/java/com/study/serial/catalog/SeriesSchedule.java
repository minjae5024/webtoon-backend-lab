package com.study.serial.catalog;

import java.time.Instant;
import java.util.List;

/**
 * 작품 하나의 공개 일정. 캐시 값이다. (ADR 0017)
 *
 * 만든 시각에 보이던 마지막 회차 번호와, 그 뒤에 공개될 회차들을 담는다. 캐시에 있는 동안 공개 시각이 지나도
 * DB를 다시 읽지 않고 "지금 보이는 마지막 회차 번호"를 계산한다. 회차 목록의 캐시 키가 이 번호를 버전으로 쓴다.
 * 같은 작품에서 회차 번호 순서와 공개 순서가 같다는 규칙(EpisodeRegistrationService가 검사한다)에 기댄다.
 * 그래서 이 번호 하나가 보이는 회차 집합을 정한다.
 *
 * @param exists 작품이 있는지. 없는 작품도 캐시해 404 요청이 DB로 가지 않게 한다
 * @param visibleNo 만든 시각에 보이던 마지막 회차 번호. 없으면 0
 * @param upcoming 만든 시각 뒤에 공개될 회차. 공개 시각 순
 */
record SeriesSchedule(boolean exists, int visibleNo, List<Upcoming> upcoming) {

	static final SeriesSchedule MISSING = new SeriesSchedule(false, 0, List.of());

	record Upcoming(int episodeNo, Instant publishAt) {
	}

	int visibleNoAt(Instant now) {
		int no = this.visibleNo;
		for (Upcoming next : this.upcoming) {
			if (Publication.visible(next.publishAt(), now)) {
				no = Math.max(no, next.episodeNo());
			}
		}
		return no;
	}

	/** now 뒤의 첫 공개 시각. 없으면 null */
	Instant nextAfter(Instant now) {
		Instant next = null;
		for (Upcoming u : this.upcoming) {
			if (u.publishAt().isAfter(now)) {
				next = Publication.earliest(next, u.publishAt());
			}
		}
		return next;
	}

}
