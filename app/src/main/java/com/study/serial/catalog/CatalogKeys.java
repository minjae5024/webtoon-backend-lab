package com.study.serial.catalog;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.study.serial.common.cache.CacheSettings;
import com.study.serial.common.cache.CacheStrategy;

import org.springframework.stereotype.Component;

/**
 * 카탈로그 캐시 키.
 *
 * PREWARM에서는 키에 "공개 구간"을 넣는다. 공개 시각은 정각뿐이므로 구간은 현재 시각을 시 단위로 자른 값이다.
 * 정각이 되면 요청이 계산하는 구간이 바뀌어, 공개 직전에 만든 항목은 더 이상 쓰이지 않고 미리 채워 둔 다음 구간의
 * 항목을 읽는다. 다른 방식에서는 구간 없이 같은 키를 TTL 동안 쓴다.
 */
@Component
class CatalogKeys {

	private final CacheSettings settings;

	CatalogKeys(CacheSettings settings) {
		this.settings = settings;
	}

	static Instant windowOf(Instant at) {
		return at.truncatedTo(ChronoUnit.HOURS);
	}

	String seriesList(Instant at, String day, String genre, int page, int size) {
		return prefix(at) + "series-list:" + day + ":" + genre + ":" + page + ":" + size;
	}

	String series(Instant at, long seriesId) {
		return prefix(at) + "series:" + seriesId;
	}

	String episodes(Instant at, long seriesId, int page, int size) {
		return prefix(at) + "episodes:" + seriesId + ":" + page + ":" + size;
	}

	String today(Instant at) {
		return prefix(at) + "today";
	}

	String episode(Instant at, long episodeId) {
		return prefix(at) + "episode:" + episodeId;
	}

	private String prefix(Instant at) {
		if (this.settings.getStrategy() == CacheStrategy.PREWARM) {
			return "catalog:w" + windowOf(at).getEpochSecond() / 3600 + ":";
		}
		return "catalog:";
	}

}
