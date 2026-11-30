package com.study.serial.catalog;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;

/**
 * 회차가 공개됐는지 판단하는 유일한 곳. (ADR 0017)
 *
 * 캐시에는 공개 예정인 회차도 들어 있다. 응답으로 나가는 회차는 모두 여기를 거쳐 publish_at <= 지금인 것만 남긴다.
 * 판단을 읽을 때 하므로 앱 서버의 시계가 맞아야 한다. 시계가 3초 앞선 서버는 3초 먼저 공개한다(실험 M2).
 */
final class Publication {

	private Publication() {
	}

	static boolean visible(Instant publishAt, Instant now) {
		return publishAt != null && !publishAt.isAfter(now);
	}

	static <T> List<T> visibleOnly(List<T> items, Function<T, Instant> publishAt, Instant now) {
		return items.stream().filter(item -> visible(publishAt.apply(item), now)).toList();
	}

	/**
	 * CDN이나 브라우저가 이 응답을 캐시해도 되는 시간. 다음 공개 전에 만료되게 해, 공개 뒤에 옛 목록을 주지 않게 한다.
	 *
	 * @param nextChange 응답이 바뀌는 다음 시각. 모르면 null
	 */
	static Duration maxAge(Instant nextChange, Instant now, Duration ttl) {
		if (nextChange == null) {
			return ttl;
		}
		Duration untilChange = Duration.between(now, nextChange);
		if (untilChange.isNegative()) {
			return Duration.ZERO;
		}
		return untilChange.compareTo(ttl) < 0 ? untilChange : ttl;
	}

	static Instant earliest(Instant a, Instant b) {
		if (a == null) {
			return b;
		}
		if (b == null) {
			return a;
		}
		return a.isBefore(b) ? a : b;
	}

}
