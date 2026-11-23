package com.study.serial.engagement;

/**
 * 조회수를 DB에 반영하는 방식. 같은 배포본에서 설정만 바꿔 번갈아 측정한다. (docs/design.md 6.2)
 */
public enum ViewCountMode {

	/** 조회마다 UPDATE episode_stat SET view_count = view_count + 1. 기준선. 인기 회차 행에 쓰기가 몰린다. */
	DIRECT,

	/** 집계용 Redis의 분 단위 버킷에 쌓고, 닫힌 버킷을 Spring Batch로 반영한다. Redis가 멈추면 그동안의 조회수를 잃는다. */
	REDIS,

	/** 인스턴스 메모리에 모았다가 몇 초마다 반영한다. 가장 빠르지만 인스턴스가 죽으면 모은 만큼 잃는다. */
	MEMORY

}
