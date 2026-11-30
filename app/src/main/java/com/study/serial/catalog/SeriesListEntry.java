package com.study.serial.catalog;

import java.time.Instant;
import java.util.List;

import com.study.serial.catalog.CatalogDtos.SeriesSummary;

/**
 * 작품 목록 한 줄의 캐시 값. (ADR 0017)
 *
 * 목록의 "마지막 공개 시각"은 시각에 따라 바뀐다. 만든 시각의 값과, 캐시에 남아 있는 동안 공개될 시각들을 함께 담아
 * 읽을 때 정한다. 그래서 다른 작품이 공개돼도 이 키를 지우거나 다시 만들 필요가 없다.
 *
 * @param summary 만든 시각 기준의 한 줄
 * @param upcoming 만든 시각부터 캐시가 사라질 때까지의 사이에 공개될 시각
 */
record SeriesListEntry(SeriesSummary summary, List<Instant> upcoming) {

	SeriesSummary at(Instant now) {
		Instant last = this.summary.lastPublishedAt();
		for (Instant t : this.upcoming) {
			if (Publication.visible(t, now) && (last == null || t.isAfter(last))) {
				last = t;
			}
		}
		if (last == this.summary.lastPublishedAt()) {
			return this.summary;
		}
		SeriesSummary s = this.summary;
		return new SeriesSummary(s.id(), s.title(), s.authorName(), s.genre(), s.publishDay(), s.status(), last);
	}

	Instant nextAfter(Instant now) {
		Instant next = null;
		for (Instant t : this.upcoming) {
			if (t.isAfter(now)) {
				next = Publication.earliest(next, t);
			}
		}
		return next;
	}

}
