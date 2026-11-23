package com.study.serial.search;

import java.net.http.HttpClient;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** CLOVA Studio 임베딩 v2. POST /v1/api-tools/embedding/v2, 응답의 result.embedding이 1,024개의 실수다. */
class ClovaEmbedder implements Embedder {

	private final SearchSettings settings;

	private final JsonMapper json;

	private final RestClient http;

	ClovaEmbedder(SearchSettings settings, JsonMapper json) {
		this.settings = settings;
		this.json = json;
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newHttpClient());
		factory.setReadTimeout(settings.getReadTimeout());
		this.http = RestClient.builder().requestFactory(factory).build();
	}

	@Override
	public float[] embed(String text) {
		String response = this.http.post()
			.uri(this.settings.getEmbeddingBaseUrl() + "/v1/api-tools/embedding/v2")
			.header("Authorization", "Bearer " + this.settings.getApiKey())
			.header("X-NCP-CLOVASTUDIO-REQUEST-ID", UUID.randomUUID().toString())
			.contentType(MediaType.APPLICATION_JSON)
			.body(this.json.writeValueAsString(Map.of("text", text)))
			.retrieve()
			.body(String.class);
		JsonNode root = this.json.readTree(response);
		if (!"20000".equals(root.path("status").path("code").asString(""))) {
			throw new IllegalStateException("CLOVA Studio 임베딩 오류: " + root.path("status"));
		}
		JsonNode values = root.path("result").path("embedding");
		if (values.size() != DIMENSIONS) {
			throw new IllegalStateException("임베딩 차원이 " + DIMENSIONS + "이 아니다: " + values.size());
		}
		float[] vector = new float[DIMENSIONS];
		for (int i = 0; i < DIMENSIONS; i++) {
			vector[i] = (float) values.get(i).asDouble();
		}
		return vector;
	}

	@Override
	public String model() {
		return "clova-embedding-v2";
	}

}
