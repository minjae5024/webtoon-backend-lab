package com.study.serial.search;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.search")
public class SearchSettings {

	public enum EmbeddingProvider {

		/** API 없이 글자 조합을 해시해 만드는 결정적 벡터. 개발과 테스트용. 의미가 아니라 겹치는 글자로 가까워진다. */
		HASH,

		/** CLOVA Studio 임베딩 v2 */
		CLOVA

	}

	private EmbeddingProvider embeddingProvider = EmbeddingProvider.HASH;

	private String embeddingBaseUrl = "https://clovastudio.stream.ntruss.com";

	private String apiKey = "";

	private Duration readTimeout = Duration.ofSeconds(3);

	/** CLOVA로 색인할 때 호출 사이 간격. 임베딩 v2 테스트 앱 한도(분당 60회) 아래로 둔다. */
	private Duration indexCallInterval = Duration.ofMillis(1100);

	/** 벡터 검색과 키워드 검색이 각각 가져오는 후보 수 */
	private int candidates = 50;

	/** RRF(역순위 융합)의 상수 k. 순위 점수 1/(k + 순위)에서 상위 몇 개가 지나치게 앞서지 않게 한다. */
	private int rrfK = 60;

	public EmbeddingProvider getEmbeddingProvider() {
		return this.embeddingProvider;
	}

	public void setEmbeddingProvider(EmbeddingProvider embeddingProvider) {
		this.embeddingProvider = embeddingProvider;
	}

	public String getEmbeddingBaseUrl() {
		return this.embeddingBaseUrl;
	}

	public void setEmbeddingBaseUrl(String embeddingBaseUrl) {
		this.embeddingBaseUrl = embeddingBaseUrl;
	}

	public String getApiKey() {
		return this.apiKey;
	}

	public void setApiKey(String apiKey) {
		this.apiKey = apiKey;
	}

	public Duration getReadTimeout() {
		return this.readTimeout;
	}

	public void setReadTimeout(Duration readTimeout) {
		this.readTimeout = readTimeout;
	}

	public Duration getIndexCallInterval() {
		return this.indexCallInterval;
	}

	public void setIndexCallInterval(Duration indexCallInterval) {
		this.indexCallInterval = indexCallInterval;
	}

	public int getCandidates() {
		return this.candidates;
	}

	public void setCandidates(int candidates) {
		this.candidates = candidates;
	}

	public int getRrfK() {
		return this.rrfK;
	}

	public void setRrfK(int rrfK) {
		this.rrfK = rrfK;
	}

}
