package com.study.serial.engagement;

/** 집계용 Redis의 키. */
final class CounterKeys {

	/** 분 단위 버킷. 해시 필드는 회차 번호, 값은 그 분 동안의 조회수다. */
	static final String BUCKET_PREFIX = "views:";

	/** 아직 DB에 반영하지 않은 버킷 목록. 정렬 집합의 점수와 멤버가 모두 버킷 시작 시각(초)이다. */
	static final String BUCKET_INDEX = "views:buckets";

	/** 시간대별 조회 순위. 정렬 집합의 멤버는 회차 번호, 점수는 그 시간대의 조회수다. */
	static final String RANK_PREFIX = "rank:";

	private CounterKeys() {
	}

	static String bucket(long bucketStart) {
		return BUCKET_PREFIX + bucketStart;
	}

}
