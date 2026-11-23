package com.study.serial.catalog;

import java.time.Instant;
import java.util.List;

/**
 * 카탈로그 API 응답. 시각은 모두 UTC Instant로 내보낸다.
 */
public final class CatalogDtos {

	private CatalogDtos() {
	}

	public record SeriesSummary(long id, String title, String authorName, String genre, String publishDay,
			String status, Instant lastPublishedAt) {
	}

	public record SeriesDetail(long id, String title, String authorName, String genre, String synopsis,
			String publishDay, String status) {
	}

	public record EpisodeSummary(long id, int episodeNo, String title, int price, Instant publishAt, long viewCount,
			long likeCount) {
	}

	public record TodayEpisode(long id, long seriesId, String seriesTitle, int episodeNo, String title, int price,
			Instant publishAt) {
	}

	public record EpisodeView(long id, long seriesId, int episodeNo, String title, int price, Instant publishAt,
			String contentUrl) {

		public boolean free() {
			return this.price == 0;
		}

	}

	/** 유료 회차를 구매하지 않았으면 contentUrl을 비우고 locked를 true로 둔다. */
	public record EpisodeDetail(long id, long seriesId, int episodeNo, String title, int price, Instant publishAt,
			boolean locked, String contentUrl) {

		static EpisodeDetail of(EpisodeView view, boolean readable) {
			return new EpisodeDetail(view.id(), view.seriesId(), view.episodeNo(), view.title(), view.price(),
					view.publishAt(), !readable, readable ? view.contentUrl() : null);
		}

	}

	public record Page<T>(List<T> items, int page, int size, boolean hasNext) {

		static <T> Page<T> of(List<T> fetched, int page, int size) {
			boolean hasNext = fetched.size() > size;
			return new Page<>(hasNext ? fetched.subList(0, size) : fetched, page, size, hasNext);
		}

	}

}
