package com.study.serial.catalog;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.study.serial.catalog.CatalogDtos.EpisodeSummary;
import com.study.serial.catalog.CatalogDtos.EpisodeView;
import com.study.serial.catalog.CatalogDtos.Page;
import com.study.serial.catalog.CatalogDtos.SeriesDetail;
import com.study.serial.catalog.CatalogDtos.SeriesSummary;
import com.study.serial.catalog.CatalogDtos.TodayEpisode;
import com.study.serial.common.cache.CacheAside;
import com.study.serial.common.cache.CacheSettings;
import com.study.serial.common.time.DbTime;
import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;
import tools.jackson.core.type.TypeReference;

import org.springframework.stereotype.Component;

/**
 * 캐시를 거친 카탈로그 조회. (ADR 0017)
 *
 * 공개 시각은 작품마다 분 단위로 다르다. 그래서 캐시 값은 공개 시각이 지나도 그대로 쓸 수 있게 만든다.
 * - 회차 행, 작품 일정, 하루 일정, 작품 목록: 공개 예정분까지 담아 두고, 무엇이 보이는지는 읽을 때 정한다.
 * - 작품의 회차 목록: 키에 "지금 보이는 마지막 회차 번호"를 넣는다. 그 작품의 회차가 공개되면 그 작품의 키만 바뀐다.
 * 보이는지는 모두 Publication 한 곳에서 판단한다. 캐시에 있으면 DB 커넥션을 쓰지 않는다.
 */
@Component
public class CatalogReader {

	/** 오늘 공개분 응답의 최대 개수 */
	static final int TODAY_LIMIT = 500;

	static final TypeReference<Page<SeriesListEntry>> SERIES_PAGE = new TypeReference<>() {
	};

	static final TypeReference<SeriesDetail> SERIES = new TypeReference<>() {
	};

	static final TypeReference<SeriesSchedule> SCHEDULE = new TypeReference<>() {
	};

	static final TypeReference<Page<EpisodeSummary>> EPISODE_PAGE = new TypeReference<>() {
	};

	static final TypeReference<List<TodayEpisode>> DAY = new TypeReference<>() {
	};

	static final TypeReference<EpisodeLookup> EPISODE = new TypeReference<>() {
	};

	/** 없는 회차도 캐시한다. view가 null이면 404다. 공개 전 회차도 행을 그대로 담는다. */
	record EpisodeLookup(EpisodeView view) {
	}

	/** 응답과, CDN이나 브라우저가 그 응답을 캐시해도 되는 시간 */
	public record Fresh<T>(T body, Duration maxAge) {
	}

	private final CatalogService catalog;

	private final CacheAside cache;

	private final CacheSettings settings;

	private final Clock clock;

	CatalogReader(CatalogService catalog, CacheAside cache, CacheSettings settings, Clock clock) {
		this.catalog = catalog;
		this.cache = cache;
		this.settings = settings;
		this.clock = clock;
	}

	public Fresh<Page<SeriesSummary>> listSeries(String day, String genre, int page, int size) {
		Instant now = this.clock.instant();
		Page<SeriesListEntry> cached = this.cache.get(CatalogKeys.seriesList(day, genre, page, size), SERIES_PAGE,
				() -> this.catalog.listSeries(day, genre, page, size, DbTime.fromInstant(now), seriesHorizon()));
		Instant next = null;
		for (SeriesListEntry entry : cached.items()) {
			next = Publication.earliest(next, entry.nextAfter(now));
		}
		List<SeriesSummary> items = cached.items().stream().map(entry -> entry.at(now)).toList();
		return fresh(new Page<>(items, page, size, cached.hasNext()), next, now);
	}

	public Fresh<SeriesDetail> getSeries(long seriesId) {
		SeriesDetail series = this.cache.get(CatalogKeys.series(seriesId), SERIES, () -> this.catalog.getSeries(seriesId));
		return new Fresh<>(series, this.settings.getTtl());
	}

	public Fresh<Page<EpisodeSummary>> listEpisodes(long seriesId, int page, int size) {
		Instant now = this.clock.instant();
		SeriesSchedule schedule = this.cache.get(CatalogKeys.schedule(seriesId), SCHEDULE,
				() -> this.catalog.schedule(seriesId, DbTime.fromInstant(now)));
		if (!schedule.exists()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		int version = schedule.visibleNoAt(now);
		Page<EpisodeSummary> cached = this.cache.get(CatalogKeys.episodes(seriesId, version, page, size), EPISODE_PAGE,
				() -> this.catalog.listEpisodes(seriesId, version, page, size));
		// 번호 규칙이 지켜지면 거를 것이 없다. 규칙이 깨진 데이터에서도 공개 전 회차를 내보내지 않기 위한 안전장치다
		List<EpisodeSummary> items = Publication.visibleOnly(cached.items(), EpisodeSummary::publishAt, now);
		return fresh(new Page<>(items, page, size, cached.hasNext()), schedule.nextAfter(now), now);
	}

	public Fresh<List<TodayEpisode>> todayEpisodes() {
		Instant now = this.clock.instant();
		LocalDate day = CatalogQueries.serviceDate(now);
		List<TodayEpisode> schedule = this.cache.get(CatalogKeys.today(day), DAY, () -> this.catalog.daySchedule(day));
		Instant next = CatalogQueries.dayStart(day.plusDays(1));
		for (TodayEpisode episode : schedule) {
			if (episode.publishAt().isAfter(now)) {
				next = Publication.earliest(next, episode.publishAt());
			}
		}
		List<TodayEpisode> visible = Publication.visibleOnly(schedule, TodayEpisode::publishAt, now);
		return fresh(visible.size() > TODAY_LIMIT ? visible.subList(0, TODAY_LIMIT) : visible, next, now);
	}

	/** 공개된 회차만 돌려준다. 없거나 공개 전이면 404 */
	public EpisodeView getVisibleEpisode(long episodeId) {
		Instant now = this.clock.instant();
		EpisodeLookup lookup = this.cache.get(CatalogKeys.episode(episodeId), EPISODE,
				() -> new EpisodeLookup(this.catalog.findEpisode(episodeId).orElse(null)));
		EpisodeView view = lookup.view();
		if (view == null || !Publication.visible(view.publishAt(), now)) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		return view;
	}

	/**
	 * 작품 목록 캐시가 담을 앞으로의 공개 범위. 값을 만든 뒤 캐시에 쓰기까지 걸린 시간과 CDN의 max-age까지 덮도록 TTL보다
	 * 넉넉히 잡는다.
	 */
	private Duration seriesHorizon() {
		return this.settings.getTtl().multipliedBy(3);
	}

	private <T> Fresh<T> fresh(T body, Instant nextChange, Instant now) {
		return new Fresh<>(body, Publication.maxAge(nextChange, now, this.settings.getTtl()));
	}

}
