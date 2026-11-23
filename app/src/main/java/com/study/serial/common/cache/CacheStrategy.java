package com.study.serial.common.cache;

/**
 * 정시 공개 트래픽 대응 방식. 같은 배포본에서 설정만 바꿔 번갈아 측정한다. (docs/design.md 6.1)
 */
public enum CacheStrategy {

	/** 캐시 없이 DB에서 읽는다. 참고용. */
	NONE,

	/** 고정 TTL 캐시만 둔다. 기준선. 만료 순간 같은 키의 요청이 모두 DB로 간다. */
	TTL,

	/** 캐시가 없으면 한 요청만 분산 락을 잡고 DB를 읽는다. 나머지는 캐시가 채워지기를 기다린다. */
	LOCK,

	/** 공개 구간을 키에 넣고, 다음 공개 시각 직전에 값을 미리 채운다. 미리 채우지 못한 키는 LOCK처럼 처리한다. */
	PREWARM

}
