package com.study.serial.catalog;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import com.study.serial.catalog.CatalogDtos.EpisodeSummary;
import com.study.serial.catalog.CatalogDtos.EpisodeView;
import com.study.serial.catalog.CatalogDtos.Page;
import com.study.serial.catalog.CatalogDtos.SeriesDetail;
import com.study.serial.catalog.CatalogDtos.SeriesSummary;
import com.study.serial.catalog.CatalogDtos.TodayEpisode;
import com.study.serial.common.time.DbTime;
import com.study.serial.common.time.TimeConfig;
import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DB 조회. 읽기 전용 트랜잭션이라 복제본에서 읽는다. 목록과 회차 정보는 복제 지연만큼의 늦음을 허용한다.
 *
 * 각 조회는 기준 시각(at)을 받는다. 평소에는 현재 시각이고, 사전 적재는 다음 공개 시각을 넣어
 * "공개 직후의 모습"을 미리 계산한다.
 */
@Service
@Transactional(readOnly = true)
public class CatalogService {

	static final int TODAY_LIMIT = 500;

	private final CatalogQueries queries;

	private final Clock clock;

	CatalogService(CatalogQueries queries, Clock clock) {
		this.queries = queries;
		this.clock = clock;
	}

	public Page<SeriesSummary> listSeries(String publishDay, String genre, int page, int size, LocalDateTime at) {
		return Page.of(this.queries.findSeries(publishDay, genre, at, size + 1, page * size), page, size);
	}

	public SeriesDetail getSeries(long seriesId) {
		return this.queries.findSeries(seriesId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

	public Page<EpisodeSummary> listEpisodes(long seriesId, int page, int size, LocalDateTime at) {
		getSeries(seriesId);
		return Page.of(this.queries.findVisibleEpisodes(seriesId, at, size + 1, page * size), page, size);
	}

	/** 서비스 지역(KST) 기준 그날 0시부터 at까지 공개된 회차. */
	public List<TodayEpisode> todayEpisodes(LocalDateTime at) {
		LocalDate today = at.atOffset(ZoneOffset.UTC).atZoneSameInstant(TimeConfig.SERVICE_ZONE).toLocalDate();
		LocalDateTime from = today.atStartOfDay(TimeConfig.SERVICE_ZONE)
			.withZoneSameInstant(ZoneOffset.UTC)
			.toLocalDateTime();
		return this.queries.findPublishedBetween(from, at, TODAY_LIMIT);
	}

	public Optional<EpisodeView> findVisibleEpisode(long episodeId, LocalDateTime at) {
		return this.queries.findVisibleEpisode(episodeId, at);
	}

	public LocalDateTime now() {
		return DbTime.now(this.clock);
	}

}
