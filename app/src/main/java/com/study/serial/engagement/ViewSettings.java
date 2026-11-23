package com.study.serial.engagement;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.views")
public class ViewSettings {

	private volatile ViewCountMode mode = ViewCountMode.REDIS;

	/** 버킷이 닫힌 뒤 반영하기까지 기다리는 초. 늦게 도착한 증가분을 버리지 않기 위해서다. */
	private volatile long bucketGraceSeconds = 60;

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

}
