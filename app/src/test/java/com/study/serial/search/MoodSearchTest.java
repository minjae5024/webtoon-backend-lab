package com.study.serial.search;

import java.util.List;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 테스트는 해시 임베딩을 쓴다. 의미가 아니라 겹치는 글자로 가까워지므로, 여기서는 색인·검색·순위 융합의 동작만 본다.
 */
class MoodSearchTest extends IntegrationTest {

	@Autowired
	SeriesIndexer indexer;

	@Autowired
	MoodSearchService search;

	@BeforeEach
	void setUp() {
		series(1, "바닷가 빵집", "일상", "작은 바닷가 마을의 빵집에서 벌어지는 잔잔하고 따뜻한 이야기.");
		series(2, "검은 안개", "스릴러", "안개가 낀 섬에서 연쇄 실종이 이어진다. 숨 막히는 긴장감의 추적극.");
		series(3, "탕비실 소동", "개그", "엉망진창 회사 탕비실에서 매일 터지는 유쾌한 사건들.");
	}

	@Test
	@DisplayName("작품을 색인하고, 이미 색인한 작품은 다시 만들지 않는다")
	void indexesOnce() {
		assertThat(this.indexer.reindex(true)).isEqualTo(3);
		assertThat(this.indexer.reindex(true)).isZero();
		assertThat(this.indexer.status().indexed()).isZero();
		assertThat(this.indexer.reindex(false)).isEqualTo(3);
	}

	@Test
	@DisplayName("분위기를 묘사한 검색어에 가까운 작품이 먼저 나온다")
	void findsByMood() {
		this.indexer.reindex(false);

		assertThat(ids("잔잔하고 따뜻한 바닷가")).first().isEqualTo(1L);
		assertThat(ids("긴장감 넘치는 실종 추적")).first().isEqualTo(2L);
	}

	@Test
	@DisplayName("검색어를 그대로 포함한 작품은 키워드 순위가 붙어 점수가 더해진다")
	void combinesKeywordRank() {
		this.indexer.reindex(false);

		assertThat(this.mvc.get().uri("/search/mood?q=탕비실")).hasStatusOk()
			.bodyJson()
			.extractingPath("$[0]")
			.convertTo(MoodSearchService.MoodResult.class)
			.satisfies(top -> {
				assertThat(top.seriesId()).isEqualTo(3);
				assertThat(top.keywordRank()).isEqualTo(1);
				assertThat(top.vectorRank()).isEqualTo(1);
			});
	}

	@Test
	@DisplayName("빈 검색어는 400이다")
	void rejectsBlankQuery() {
		assertThat(this.mvc.get().uri("/search/mood?q= ")).hasStatus(400);
	}

	private List<Long> ids(String query) {
		return this.search.search(query, 3).stream().map(MoodSearchService.MoodResult::seriesId).toList();
	}

	private void series(long id, String title, String genre, String synopsis) {
		this.jdbc.sql("""
				INSERT INTO series (id, title, author_name, genre, synopsis, publish_day, status)
				VALUES (?, ?, '작가', ?, ?, 'MON', 'ONGOING')
				""").params(id, title, genre, synopsis).update();
	}

}
