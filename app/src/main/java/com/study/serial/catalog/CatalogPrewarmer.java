package com.study.serial.catalog;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;

import com.study.serial.catalog.CatalogReader.EpisodeLookup;
import com.study.serial.common.cache.CacheAside;
import com.study.serial.common.cache.CacheSettings;
import com.study.serial.common.cache.CacheStrategy;
import com.study.serial.common.time.TimeConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 다음 공개 시각 직전에, 그 시각에 요청이 몰릴 항목을 다음 구간의 키로 미리 채운다. (docs/design.md 6.1)
 *
 * 채우는 항목: 오늘 공개분, 그 요일의 작품 목록 첫 쪽, 그 시각에 공개되는 회차마다 회차 정보·회차 목록 첫 쪽·작품 정보.
 * 나머지 키는 처음 요청될 때 분산 락으로 한 번만 DB를 읽는다.
 */
@Component
public class CatalogPrewarmer {

	static final int FIRST_PAGE_SIZE = 20;

	private static final Logger log = LoggerFactory.getLogger(CatalogPrewarmer.class);

	private final CatalogService catalog;

	private final CacheAside cache;

	private final CatalogKeys keys;

	private final CacheSettings settings;

	private final JdbcClient jdbc;

	CatalogPrewarmer(CatalogService catalog, CacheAside cache, CatalogKeys keys, CacheSettings settings,
			JdbcClient jdbc) {
		this.catalog = catalog;
		this.cache = cache;
		this.keys = keys;
		this.settings = settings;
		this.jdbc = jdbc;
	}

	record Publishing(long episodeId, long seriesId) {
	}

	/** 다음 정각 구간을 채우고 채운 키 수를 돌려준다. PREWARM이 아니면 아무것도 하지 않는다. */
	public int prewarmNextWindow() {
		if (this.settings.getStrategy() != CacheStrategy.PREWARM) {
			return 0;
		}
		LocalDateTime now = this.catalog.now();
		Instant window = CatalogKeys.windowOf(now.toInstant(ZoneOffset.UTC)).plus(Duration.ofHours(1));
		LocalDateTime at = LocalDateTime.ofInstant(window, ZoneOffset.UTC);
		// 공개 시각이 지나도 TTL만큼은 살아 있어야 한다
		Duration ttl = Duration.between(now.toInstant(ZoneOffset.UTC), window).plus(this.settings.getTtl());

		// 원본에서 읽는다. 방금 등록한 회차도 빠지지 않아야 한다.
		List<Publishing> publishing = this.jdbc.sql("SELECT id, series_id FROM episode WHERE publish_at = ?")
			.param(at)
			.query((rs, i) -> new Publishing(rs.getLong("id"), rs.getLong("series_id")))
			.list();

		String day = window.atZone(TimeConfig.SERVICE_ZONE)
			.getDayOfWeek()
			.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
			.toUpperCase(Locale.ROOT);
		int count = 0;
		this.cache.put(this.keys.today(window), this.catalog.todayEpisodes(at), ttl);
		this.cache.put(this.keys.seriesList(window, day, null, 0, FIRST_PAGE_SIZE),
				this.catalog.listSeries(day, null, 0, FIRST_PAGE_SIZE, at), ttl);
		count += 2;
		for (Publishing p : publishing) {
			this.cache.put(this.keys.episode(window, p.episodeId()),
					new EpisodeLookup(this.catalog.findVisibleEpisode(p.episodeId(), at).orElse(null)), ttl);
			this.cache.put(this.keys.episodes(window, p.seriesId(), 0, FIRST_PAGE_SIZE),
					this.catalog.listEpisodes(p.seriesId(), 0, FIRST_PAGE_SIZE, at), ttl);
			this.cache.put(this.keys.series(window, p.seriesId()), this.catalog.getSeries(p.seriesId()), ttl);
			count += 3;
		}
		log.info("prewarmed {} keys for window {} ({} episodes)", count, window, publishing.size());
		return count;
	}

}
