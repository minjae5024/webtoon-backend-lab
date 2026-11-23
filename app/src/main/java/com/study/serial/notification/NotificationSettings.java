package com.study.serial.notification;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.notification")
public class NotificationSettings {

	/** 분배 메시지 하나가 맡는 구독자 수 */
	private int batchSize = 1000;

	/** 릴레이가 한 번에 내보내는 아웃박스 이벤트 수 */
	private int relayBatchSize = 100;

	/** 실패한 메시지의 첫 재시도 대기 시간. 재시도마다 두 배가 된다. */
	private Duration retryInitialInterval = Duration.ofMillis(200);

	/** 첫 시도 뒤의 재시도 횟수. 넘으면 DLQ로 보낸다. */
	private int retryMaxAttempts = 3;

	public int getBatchSize() {
		return this.batchSize;
	}

	public void setBatchSize(int batchSize) {
		this.batchSize = batchSize;
	}

	public int getRelayBatchSize() {
		return this.relayBatchSize;
	}

	public void setRelayBatchSize(int relayBatchSize) {
		this.relayBatchSize = relayBatchSize;
	}

	public Duration getRetryInitialInterval() {
		return this.retryInitialInterval;
	}

	public void setRetryInitialInterval(Duration retryInitialInterval) {
		this.retryInitialInterval = retryInitialInterval;
	}

	public int getRetryMaxAttempts() {
		return this.retryMaxAttempts;
	}

	public void setRetryMaxAttempts(int retryMaxAttempts) {
		this.retryMaxAttempts = retryMaxAttempts;
	}

}
