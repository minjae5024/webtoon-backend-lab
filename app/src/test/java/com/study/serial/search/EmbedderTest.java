package com.study.serial.search;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class EmbedderTest {

	@Test
	@DisplayName("해시 임베딩은 같은 문장에 같은 벡터를 주고 길이가 1이며, 글자를 많이 공유할수록 가깝다")
	void hashEmbedding() {
		HashEmbedder embedder = new HashEmbedder();
		float[] a = embedder.embed("잔잔하고 따뜻한 바닷가 이야기");

		assertThat(embedder.embed("잔잔하고 따뜻한 바닷가 이야기")).containsExactly(a);
		assertThat(Math.sqrt(dot(a, a))).isCloseTo(1.0, within(1e-5));
		assertThat(dot(a, embedder.embed("따뜻한 바닷가 마을"))).isGreaterThan(dot(a, embedder.embed("긴장감 넘치는 추적극")));
	}

	@Test
	@DisplayName("CLOVA 임베딩 v2 형식의 응답에서 1,024차원 벡터를 읽는다")
	void clovaEmbedding() throws IOException {
		AtomicReference<String> path = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			path.set(exchange.getRequestURI().getPath());
			StringBuilder values = new StringBuilder();
			for (int i = 0; i < 1024; i++) {
				values.append(i == 0 ? "" : ",").append(i == 0 ? "0.5" : "0");
			}
			byte[] body = ("{\"status\":{\"code\":\"20000\"},\"result\":{\"embedding\":[" + values + "],\"inputTokens\":4}}")
				.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		try {
			SearchSettings settings = new SearchSettings();
			settings.setEmbeddingBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
			float[] vector = new ClovaEmbedder(settings, JsonMapper.builder().build()).embed("오늘 날씨");

			assertThat(path.get()).isEqualTo("/v1/api-tools/embedding/v2");
			assertThat(vector).hasSize(1024);
			assertThat(vector[0]).isEqualTo(0.5f);
		}
		finally {
			server.stop(0);
		}
	}

	private static double dot(float[] a, float[] b) {
		double sum = 0;
		for (int i = 0; i < a.length; i++) {
			sum += a[i] * b[i];
		}
		return sum;
	}

}
