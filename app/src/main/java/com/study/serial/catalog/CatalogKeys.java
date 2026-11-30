package com.study.serial.catalog;

import java.time.LocalDate;

/**
 * 카탈로그 캐시 키. (ADR 0017)
 *
 * 공개 시각이 작품마다 분 단위로 다르므로, 키에 전역 "공개 구간"을 넣지 않는다.
 * 회차 행, 작품 일정, 하루 일정, 작품 목록은 공개 예정분까지 담은 값이라 공개 시각이 지나도 그대로 쓴다.
 * 작품의 회차 목록만 "지금 보이는 마지막 회차 번호"를 키에 넣어, 그 작품의 회차가 공개될 때 그 작품의 키만 바뀐다.
 *
 * 측정 때(ADR 0006) 쓰던 키와 이름을 겹치지 않게 했다. 값의 모양과 뜻이 달라, 배포 중에 옛 값을 읽으면 안 된다.
 */
final class CatalogKeys {

	private CatalogKeys() {
	}

	static String episode(long episodeId) {
		return "catalog:episode-row:" + episodeId;
	}

	static String schedule(long seriesId) {
		return "catalog:schedule:" + seriesId;
	}

	/** version은 그 작품에서 지금 보이는 마지막 회차 번호다 */
	static String episodes(long seriesId, int version, int page, int size) {
		return "catalog:episodes:" + seriesId + ":v" + version + ":" + page + ":" + size;
	}

	static String series(long seriesId) {
		return "catalog:series:" + seriesId;
	}

	static String seriesList(String day, String genre, int page, int size) {
		return "catalog:series-page:" + day + ":" + genre + ":" + page + ":" + size;
	}

	/** day는 서비스 지역(KST)의 날짜다 */
	static String today(LocalDate day) {
		return "catalog:day:" + day;
	}

}
