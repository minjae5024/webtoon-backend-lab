package com.study.serial.catalog;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.study.serial.catalog.CatalogDtos.EpisodeSummary;
import com.study.serial.catalog.CatalogDtos.EpisodeView;
import com.study.serial.catalog.CatalogDtos.Page;
import com.study.serial.catalog.CatalogDtos.SeriesDetail;
import com.study.serial.catalog.CatalogDtos.SeriesSummary;
import com.study.serial.catalog.CatalogDtos.TodayEpisode;
import com.study.serial.catalog.SeriesSchedule.Upcoming;
import com.study.serial.common.time.DbTime;
import com.study.serial.common.time.TimeConfig;

import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 카탈로그 조회 쿼리. (ADR 0005, 0017)
 *
 * 공개 여부는 status가 아니라 publish_at <= 현재 시각으로 판정한다. 상태 전환 작업이 늦어도 회차는 정시에 보여야 하기
 * 때문이다. 캐시에 넣을 값은 공개 예정분까지 담아 읽고, 무엇이 보이는지는 읽을 때 Publication이 거른다.
 *
 * 트랜잭션이 없다. CatalogService(읽기 전용 트랜잭션)를 거치면 복제본에서, 사전 적재처럼 바로 부르면 원본에서 읽는다.
 */
@Repository
class CatalogQueries {

	/** 작품 일정에 담는 앞으로의 공개 수. 공개 시각 순이라 가까운 것부터 담긴다 */
	static final int UPCOMING_LIMIT = 50;

	/** 하루 일정에 담는 회차 수의 상한. 그날 공개 예정분과 '오늘 공개' 응답 크기(500)를 더해도 남는다 */
	static final int DAY_LIMIT = 5000;

	private final JdbcClient jdbc;

	CatalogQueries(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** 서비스 지역(KST)의 날짜 */
	static LocalDate serviceDate(Instant at) {
		return at.atZone(TimeConfig.SERVICE_ZONE).toLocalDate();
	}

	/** 서비스 지역 날짜가 시작하는 시점 */
	static Instant dayStart(LocalDate day) {
		return day.atStartOfDay(TimeConfig.SERVICE_ZONE).toInstant();
	}

	List<SeriesSummary> findSeries(String publishDay, String genre, LocalDateTime now, int limit, int offset) {
		return this.jdbc.sql("""
				SELECT s.id, s.title, s.author_name, s.genre, s.publish_day, s.status,
				       (SELECT MAX(e.publish_at) FROM episode e WHERE e.series_id = s.id AND e.publish_at <= :now)
				         AS last_published_at
				FROM series s
				WHERE (:day IS NULL OR s.publish_day = :day)
				  AND (:genre IS NULL OR s.genre = :genre)
				ORDER BY s.id
				LIMIT :limit OFFSET :offset
				""")
			.param("now", now)
			.param("day", publishDay)
			.param("genre", genre)
			.param("limit", limit)
			.param("offset", offset)
			.query((rs, i) -> new SeriesSummary(rs.getLong("id"), rs.getString("title"), rs.getString("author_name"),
					rs.getString("genre"), rs.getString("publish_day"), rs.getString("status"),
					DbTime.readInstant(rs, "last_published_at")))
			.list();
	}

	/** 작품 목록 한 쪽. 줄마다 now 뒤 horizon 안에 공개될 시각을 함께 담는다 */
	Page<SeriesListEntry> findSeriesPage(String publishDay, String genre, int page, int size, LocalDateTime now,
			Duration horizon) {
		Page<SeriesSummary> rows = Page.of(findSeries(publishDay, genre, now, size + 1, page * size), page, size);
		Map<Long, List<Instant>> upcoming = findPublishing(rows.items().stream().map(SeriesSummary::id).toList(), now,
				now.plus(horizon));
		List<SeriesListEntry> entries = rows.items()
			.stream()
			.map(s -> new SeriesListEntry(s, upcoming.getOrDefault(s.id(), List.of())))
			.toList();
		return new Page<>(entries, page, size, rows.hasNext());
	}

	/** 작품마다 after 뒤, until까지 공개되는 시각. 공개 시각 인덱스의 좁은 범위만 읽는다 */
	Map<Long, List<Instant>> findPublishing(Collection<Long> seriesIds, LocalDateTime after, LocalDateTime until) {
		if (seriesIds.isEmpty()) {
			return Map.of();
		}
		Map<Long, List<Instant>> result = new HashMap<>();
		this.jdbc.sql("""
				SELECT series_id, publish_at FROM episode
				WHERE publish_at > :after AND publish_at <= :until AND series_id IN (:ids)
				ORDER BY publish_at
				""")
			.param("after", after)
			.param("until", until)
			.param("ids", seriesIds)
			.query((RowCallbackHandler) rs -> {
				result.computeIfAbsent(rs.getLong("series_id"), k -> new ArrayList<>())
					.add(DbTime.readInstant(rs, "publish_at"));
			});
		return result;
	}

	Optional<SeriesDetail> findSeries(long seriesId) {
		return this.jdbc.sql("""
				SELECT id, title, author_name, genre, synopsis, publish_day, status FROM series WHERE id = ?
				""")
			.param(seriesId)
			.query((rs, i) -> new SeriesDetail(rs.getLong("id"), rs.getString("title"), rs.getString("author_name"),
					rs.getString("genre"), rs.getString("synopsis"), rs.getString("publish_day"),
					rs.getString("status")))
			.optional();
	}

	/** now 기준의 작품 일정. 작품이 없으면 MISSING */
	SeriesSchedule findSchedule(long seriesId, LocalDateTime now) {
		Optional<Integer> visibleNo = this.jdbc.sql("""
				SELECT (SELECT COALESCE(MAX(e.episode_no), 0) FROM episode e
				        WHERE e.series_id = s.id AND e.publish_at <= ?) AS visible_no
				FROM series s WHERE s.id = ?
				""")
			.params(now, seriesId)
			.query(Integer.class)
			.optional();
		if (visibleNo.isEmpty()) {
			return SeriesSchedule.MISSING;
		}
		List<Upcoming> upcoming = this.jdbc.sql("""
				SELECT episode_no, publish_at FROM episode
				WHERE series_id = ? AND publish_at > ?
				ORDER BY publish_at, episode_no
				LIMIT ?
				""")
			.params(seriesId, now, UPCOMING_LIMIT)
			.query((rs, i) -> new Upcoming(rs.getInt("episode_no"), DbTime.readInstant(rs, "publish_at")))
			.list();
		return new SeriesSchedule(true, visibleNo.get(), upcoming);
	}

	/**
	 * 회차 번호가 version 이하인 회차 목록 한 쪽. 최신 회차부터.
	 * 공개 시각 대신 번호로 자르므로 결과가 시각과 무관하다. 같은 version이면 언제 만들어도 같은 목록이다.
	 */
	Page<EpisodeSummary> findEpisodePage(long seriesId, int version, int page, int size) {
		List<EpisodeSummary> rows = this.jdbc.sql("""
				SELECT e.id, e.episode_no, e.title, e.price, e.publish_at,
				       COALESCE(st.view_count, 0) AS view_count, COALESCE(st.like_count, 0) AS like_count
				FROM episode e
				LEFT JOIN episode_stat st ON st.episode_id = e.id
				WHERE e.series_id = ? AND e.episode_no <= ?
				ORDER BY e.episode_no DESC
				LIMIT ? OFFSET ?
				""")
			.params(seriesId, version, size + 1, page * size)
			.query((rs, i) -> new EpisodeSummary(rs.getLong("id"), rs.getInt("episode_no"), rs.getString("title"),
					rs.getInt("price"), DbTime.readInstant(rs, "publish_at"), rs.getLong("view_count"), rs.getLong("like_count")))
			.list();
		return Page.of(rows, page, size);
	}

	/** 서비스 지역 날짜 하루에 공개되는(될) 회차. 최근 공개 시각부터 */
	List<TodayEpisode> findDaySchedule(LocalDate day) {
		LocalDateTime from = LocalDateTime.ofInstant(dayStart(day), ZoneOffset.UTC);
		LocalDateTime to = LocalDateTime.ofInstant(dayStart(day.plusDays(1)), ZoneOffset.UTC);
		return this.jdbc.sql("""
				SELECT e.id, e.series_id, s.title AS series_title, e.episode_no, e.title, e.price, e.publish_at
				FROM episode e
				JOIN series s ON s.id = e.series_id
				WHERE e.publish_at >= ? AND e.publish_at < ?
				ORDER BY e.publish_at DESC, e.id
				LIMIT ?
				""")
			.params(from, to, DAY_LIMIT)
			.query((rs, i) -> new TodayEpisode(rs.getLong("id"), rs.getLong("series_id"), rs.getString("series_title"),
					rs.getInt("episode_no"), rs.getString("title"), rs.getInt("price"), DbTime.readInstant(rs, "publish_at")))
			.list();
	}

	/** 공개 여부와 관계없이 회차 행. 공개 전이면 읽는 쪽이 거른다 */
	Optional<EpisodeView> findEpisode(long episodeId) {
		return this.jdbc.sql("""
				SELECT id, series_id, episode_no, title, price, publish_at, content_url
				FROM episode WHERE id = ?
				""")
			.param(episodeId)
			.query((rs, i) -> new EpisodeView(rs.getLong("id"), rs.getLong("series_id"), rs.getInt("episode_no"),
					rs.getString("title"), rs.getInt("price"), DbTime.readInstant(rs, "publish_at"), rs.getString("content_url")))
			.optional();
	}

}
