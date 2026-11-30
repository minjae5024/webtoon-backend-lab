package com.study.serial.catalog;

import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 카탈로그 응답에서 테스트가 보는 값을 꺼낸다. */
final class CatalogPages {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private CatalogPages() {
	}

	/** 작품의 회차 목록 첫 쪽(크기 20)의 회차 번호 */
	static List<Integer> episodeNos(MockMvcTester mvc, long seriesId) throws Exception {
		JsonNode body = read(mvc, "/series/" + seriesId + "/episodes");
		return body.get("items").valueStream().map(node -> node.get("episodeNo").asInt()).toList();
	}

	/** 오늘 공개분의 회차 ID */
	static List<Integer> todayIds(MockMvcTester mvc) throws Exception {
		return read(mvc, "/updates/today").valueStream().map(node -> node.get("id").asInt()).toList();
	}

	/** 요일 작품 목록에서 그 작품의 마지막 공개 시각 */
	static String lastPublishedAt(MockMvcTester mvc, String day, long seriesId) throws Exception {
		return read(mvc, "/series?day=" + day).get("items")
			.valueStream()
			.filter(node -> node.get("id").asLong() == seriesId)
			.findFirst()
			.map(node -> node.get("lastPublishedAt").asString())
			.orElseThrow();
	}

	static MvcTestResult episode(MockMvcTester mvc, long episodeId) {
		return mvc.get().uri("/episodes/" + episodeId).header("X-Member-Id", "7").exchange();
	}

	private static JsonNode read(MockMvcTester mvc, String uri) throws Exception {
		return JSON.readTree(mvc.get().uri(uri).exchange().getResponse().getContentAsString());
	}

}
