package com.study.serial.engagement;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.views")
public class ViewSettings {

	private volatile ViewCountMode mode = ViewCountMode.REDIS;

	/** 버킷이 닫힌 뒤 반영하기까지 기다리는 초. 늦게 도착한 증가분을 버리지 않기 위해서다. */
	private volatile long bucketGraceSeconds = 60;

	/**
	 * 반영 작업이 이만큼 갱신 없이 STARTED로 남아 있으면, 반영 중에 강제로 죽은 worker가 남긴 것으로 보고 정리한다.
	 * 버킷 하나의 반영은 보통 1초 안에 끝나고 청크마다 갱신 시각이 바뀌므로, 살아 있는 worker의 실행은 이 값에 닿지 않는다.
	 */
	private volatile Duration staleFlushAfter = Duration.ofMinutes(5);

	public ViewCountMode getMode() {
		return this.mode;
	}

	public void setMode(ViewCountMode mode) {
		this.mode = mode;
	}

	public long getBucketGraceSeconds() {
		return this.bucketGraceSeconds;
	}

	public void setBucketGraceSeconds(long bucketGraceSeconds) {
		this.bucketGraceSeconds = bucketGraceSeconds;
	}

	public Duration getStaleFlushAfter() {
		return this.staleFlushAfter;
	}

	public void setStaleFlushAfter(Duration staleFlushAfter) {
		this.staleFlushAfter = staleFlushAfter;
	}

}
