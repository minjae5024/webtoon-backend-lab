package com.study.serial.catalog;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import com.study.serial.catalog.CatalogDtos.EpisodeSummary;
import com.study.serial.catalog.CatalogDtos.EpisodeView;
import com.study.serial.catalog.CatalogDtos.Page;
import com.study.serial.catalog.CatalogDtos.SeriesDetail;
import com.study.serial.catalog.CatalogDtos.TodayEpisode;
import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 캐시가 없을 때의 DB 조회. 읽기 전용 트랜잭션이라 복제본에서 읽는다. 복제 지연만큼의 늦음을 허용한다.
 *
 * 돌려주는 값은 공개 예정분까지 담는다(ADR 0017). 그래서 공개 시각이 지나도 캐시 값을 다시 만들 필요가 없다.
 * 무엇이 보이는지는 CatalogReader가 읽을 때 정한다.
 */
@Service
@Transactional(readOnly = true)
public class CatalogService {

	private final CatalogQueries queries;

	CatalogService(CatalogQueries queries) {
		this.queries = queries;
	}

	public Page<SeriesListEntry> listSeries(String publishDay, String genre, int page, int size, LocalDateTime at,
			Duration horizon) {
		return this.queries.findSeriesPage(publishDay, genre, page, size, at, horizon);
	}

	public SeriesDetail getSeries(long seriesId) {
		return this.queries.findSeries(seriesId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

	public SeriesSchedule schedule(long seriesId, LocalDateTime at) {
		return this.queries.findSchedule(seriesId, at);
	}

	public Page<EpisodeSummary> listEpisodes(long seriesId, int version, int page, int size) {
		return this.queries.findEpisodePage(seriesId, version, page, size);
	}

	public List<TodayEpisode> daySchedule(LocalDate day) {
		return this.queries.findDaySchedule(day);
	}

	public Optional<EpisodeView> findEpisode(long episodeId) {
		return this.queries.findEpisode(episodeId);
	}

}
