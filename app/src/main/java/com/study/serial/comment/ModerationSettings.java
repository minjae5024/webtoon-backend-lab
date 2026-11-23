package com.study.serial.comment;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.moderation")
public class ModerationSettings {

	/** CLOVA Studio 주소. 부하 테스트와 장애 주입에서는 가짜 서버 주소를 넣는다. */
	private volatile String baseUrl = "https://clovastudio.stream.ntruss.com";

	/** Authorization: Bearer 값. 클라우드 세션에서는 프록시가 실제 키로 바꿔 넣는다. */
	private volatile String apiKey = "";

	private volatile String model = "HCX-DASH-002";

	private Duration connectTimeout = Duration.ofSeconds(1);

	/** 응답을 기다리는 최대 시간. 넘으면 실패로 보고 댓글은 PENDING으로 남는다. */
	private volatile Duration readTimeout = Duration.ofSeconds(3);

	/** 한 번의 호출로 판별하는 댓글 수 */
	private volatile int batchSize = 20;

	/** 한 번의 작업에서 처리하는 최대 묶음 수 */
	private volatile int maxBatchesPerRun = 10;

	/** 분당 최대 호출 수. CLOVA Studio 테스트 앱 한도(HCX-DASH-002 분당 90회) 아래로 둔다. */
	private int callsPerMinute = 60;

	/** 서킷이 열린 뒤 다시 시험해 보기까지의 시간 */
	private Duration circuitWait = Duration.ofSeconds(30);

	/** 판별 전(PENDING) 댓글을 목록에 보여 줄지. 먼저 보여 주고 판별 뒤 내리는 방식이 기본이다. */
	private volatile boolean showPending = true;

	public String getBaseUrl() {
		return this.baseUrl;
	}

	public void setBaseUrl(String baseUrl) {
		this.baseUrl = baseUrl;
	}

	public String getApiKey() {
		return this.apiKey;
	}

	public void setApiKey(String apiKey) {
		this.apiKey = apiKey;
	}

	public String getModel() {
		return this.model;
	}

	public void setModel(String model) {
		this.model = model;
	}

	public Duration getConnectTimeout() {
		return this.connectTimeout;
	}

	public void setConnectTimeout(Duration connectTimeout) {
		this.connectTimeout = connectTimeout;
	}

	public Duration getReadTimeout() {
		return this.readTimeout;
	}

	public void setReadTimeout(Duration readTimeout) {
		this.readTimeout = readTimeout;
	}

	public int getBatchSize() {
		return this.batchSize;
	}

	public void setBatchSize(int batchSize) {
		this.batchSize = batchSize;
	}

	public int getMaxBatchesPerRun() {
		return this.maxBatchesPerRun;
	}

	public void setMaxBatchesPerRun(int maxBatchesPerRun) {
		this.maxBatchesPerRun = maxBatchesPerRun;
	}

	public int getCallsPerMinute() {
		return this.callsPerMinute;
	}

	public void setCallsPerMinute(int callsPerMinute) {
		this.callsPerMinute = callsPerMinute;
	}

	public Duration getCircuitWait() {
		return this.circuitWait;
	}

	public void setCircuitWait(Duration circuitWait) {
		this.circuitWait = circuitWait;
	}

	public boolean isShowPending() {
		return this.showPending;
	}

	public void setShowPending(boolean showPending) {
		this.showPending = showPending;
	}

}
