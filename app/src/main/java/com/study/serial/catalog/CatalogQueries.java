package com.study.serial.catalog;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import com.study.serial.catalog.CatalogDtos.EpisodeSummary;
import com.study.serial.catalog.CatalogDtos.EpisodeView;
import com.study.serial.catalog.CatalogDtos.SeriesDetail;
import com.study.serial.catalog.CatalogDtos.SeriesSummary;
import com.study.serial.catalog.CatalogDtos.TodayEpisode;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 카탈로그 조회 쿼리. 공개 여부는 status가 아니라 publish_at <= 현재 시각으로 판정한다.
 * 상태 전환 작업이 늦어도 회차는 정시에 보여야 하기 때문이다. (docs/design.md 3.4)
 */
@Repository
class CatalogQueries {

	private final JdbcClient jdbc;

	CatalogQueries(JdbcClient jdbc) {
		this.jdbc = jdbc;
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
					instant(rs, "last_published_at")))
			.list();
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

	List<EpisodeSummary> findVisibleEpisodes(long seriesId, LocalDateTime now, int limit, int offset) {
		return this.jdbc.sql("""
				SELECT e.id, e.episode_no, e.title, e.price, e.publish_at,
				       COALESCE(st.view_count, 0) AS view_count, COALESCE(st.like_count, 0) AS like_count
				FROM episode e
				LEFT JOIN episode_stat st ON st.episode_id = e.id
				WHERE e.series_id = ? AND e.publish_at <= ?
				ORDER BY e.episode_no DESC
				LIMIT ? OFFSET ?
				""")
			.params(seriesId, now, limit, offset)
			.query((rs, i) -> new EpisodeSummary(rs.getLong("id"), rs.getInt("episode_no"), rs.getString("title"),
					rs.getInt("price"), instant(rs, "publish_at"), rs.getLong("view_count"), rs.getLong("like_count")))
			.list();
	}

	List<TodayEpisode> findPublishedBetween(LocalDateTime from, LocalDateTime now, int limit) {
		return this.jdbc.sql("""
				SELECT e.id, e.series_id, s.title AS series_title, e.episode_no, e.title, e.price, e.publish_at
				FROM episode e
				JOIN series s ON s.id = e.series_id
				WHERE e.publish_at >= ? AND e.publish_at <= ?
				ORDER BY e.publish_at DESC, e.id
				LIMIT ?
				""")
			.params(from, now, limit)
			.query((rs, i) -> new TodayEpisode(rs.getLong("id"), rs.getLong("series_id"), rs.getString("series_title"),
					rs.getInt("episode_no"), rs.getString("title"), rs.getInt("price"), instant(rs, "publish_at")))
			.list();
	}

	Optional<EpisodeView> findVisibleEpisode(long episodeId, LocalDateTime now) {
		return this.jdbc.sql("""
				SELECT id, series_id, episode_no, title, price, publish_at, content_url
				FROM episode WHERE id = ? AND publish_at <= ?
				""")
			.params(episodeId, now)
			.query((rs, i) -> new EpisodeView(rs.getLong("id"), rs.getLong("series_id"), rs.getInt("episode_no"),
					rs.getString("title"), rs.getInt("price"), instant(rs, "publish_at"), rs.getString("content_url")))
			.optional();
	}

	static Instant instant(ResultSet rs, String column) throws SQLException {
		Timestamp value = rs.getTimestamp(column);
		return value == null ? null : value.toLocalDateTime().toInstant(ZoneOffset.UTC);
	}

}
