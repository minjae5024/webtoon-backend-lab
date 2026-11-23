package com.study.serial.catalog;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import com.study.serial.catalog.CatalogDtos.EpisodeSummary;
import com.study.serial.catalog.CatalogDtos.EpisodeView;
import com.study.serial.catalog.CatalogDtos.Page;
import com.study.serial.catalog.CatalogDtos.SeriesDetail;
import com.study.serial.catalog.CatalogDtos.SeriesSummary;
import com.study.serial.catalog.CatalogDtos.TodayEpisode;
import com.study.serial.common.cache.CacheAside;
import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;
import tools.jackson.core.type.TypeReference;

import org.springframework.stereotype.Component;

/**
 * 캐시를 거친 카탈로그 조회. 캐시에 있으면 트랜잭션도 DB 커넥션도 쓰지 않는다.
 */
@Component
public class CatalogReader {

	static final TypeReference<Page<SeriesSummary>> SERIES_PAGE = new TypeReference<>() {
	};

	static final TypeReference<SeriesDetail> SERIES = new TypeReference<>() {
	};

	static final TypeReference<Page<EpisodeSummary>> EPISODE_PAGE = new TypeReference<>() {
	};

	static final TypeReference<List<TodayEpisode>> TODAY = new TypeReference<>() {
	};

	static final TypeReference<EpisodeLookup> EPISODE = new TypeReference<>() {
	};

	/** 없는 회차도 캐시한다. view가 null이면 404다. */
	record EpisodeLookup(EpisodeView view) {
	}

	private final CatalogService catalog;

	private final CacheAside cache;

	private final CatalogKeys keys;

	CatalogReader(CatalogService catalog, CacheAside cache, CatalogKeys keys) {
		this.catalog = catalog;
		this.cache = cache;
		this.keys = keys;
	}

	public Page<SeriesSummary> listSeries(String day, String genre, int page, int size) {
		LocalDateTime now = this.catalog.now();
		return this.cache.get(this.keys.seriesList(instant(now), day, genre, page, size), SERIES_PAGE,
				() -> this.catalog.listSeries(day, genre, page, size, now));
	}

	public SeriesDetail getSeries(long seriesId) {
		return this.cache.get(this.keys.series(instant(this.catalog.now()), seriesId), SERIES,
				() -> this.catalog.getSeries(seriesId));
	}

	public Page<EpisodeSummary> listEpisodes(long seriesId, int page, int size) {
		LocalDateTime now = this.catalog.now();
		return this.cache.get(this.keys.episodes(instant(now), seriesId, page, size), EPISODE_PAGE,
				() -> this.catalog.listEpisodes(seriesId, page, size, now));
	}

	public List<TodayEpisode> todayEpisodes() {
		LocalDateTime now = this.catalog.now();
		return this.cache.get(this.keys.today(instant(now)), TODAY, () -> this.catalog.todayEpisodes(now));
	}

	public EpisodeView getVisibleEpisode(long episodeId) {
		LocalDateTime now = this.catalog.now();
		EpisodeLookup lookup = this.cache.get(this.keys.episode(instant(now), episodeId), EPISODE,
				() -> new EpisodeLookup(this.catalog.findVisibleEpisode(episodeId, now).orElse(null)));
		if (lookup.view() == null) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		return lookup.view();
	}

	static Instant instant(LocalDateTime utc) {
		return utc.toInstant(ZoneOffset.UTC);
	}

}
