package com.study.serial.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.study.serial.search.SearchStore.Indexed;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;

/**
 * 분위기 검색. 벡터 검색(문장의 뜻이 가까운 작품)과 키워드 검색(검색어를 그대로 포함하는 작품)의 순위를
 * RRF(역순위 융합)로 합친다. 점수는 두 목록에서의 순위 r마다 1/(k + r)을 더한 값이다.
 *
 * 두 검색의 점수(코사인 거리, 트라이그램 유사도)는 단위가 달라 그대로 더할 수 없다. 순위만 쓰면 정규화가 필요 없다.
 */
@Service
@ConditionalOnBooleanProperty(name = "app.search.enabled")
public class MoodSearchService {

	public record MoodResult(long seriesId, String title, String genre, double score, Integer vectorRank,
			Integer keywordRank) {
	}

	private final SearchStore store;

	private final Embedder embedder;

	private final SearchSettings settings;

	MoodSearchService(SearchStore store, Embedder embedder, SearchSettings settings) {
		this.store = store;
		this.embedder = embedder;
		this.settings = settings;
	}

	public List<MoodResult> search(String query, int size) {
		int candidates = this.settings.getCandidates();
		List<Long> byVector = this.store.nearest(this.embedder.embed(query), candidates);
		List<Long> byKeyword = this.store.keyword(query, candidates);

		Map<Long, Integer> vectorRank = ranks(byVector);
		Map<Long, Integer> keywordRank = ranks(byKeyword);
		Map<Long, Double> scores = new HashMap<>();
		vectorRank.forEach((id, rank) -> scores.merge(id, rrf(rank), Double::sum));
		keywordRank.forEach((id, rank) -> scores.merge(id, rrf(rank), Double::sum));

		List<Long> top = scores.entrySet()
			.stream()
			.sorted(Map.Entry.<Long, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
			.limit(size)
			.map(Map.Entry::getKey)
			.toList();
		Map<Long, Indexed> details = this.store.find(top)
			.stream()
			.collect(Collectors.toMap(Indexed::seriesId, Function.identity()));

		List<MoodResult> results = new ArrayList<>();
		for (Long id : top) {
			Indexed d = details.get(id);
			if (d != null) {
				results.add(new MoodResult(id, d.title(), d.genre(), scores.get(id), vectorRank.get(id),
						keywordRank.get(id)));
			}
		}
		results.sort(Comparator.comparingDouble(MoodResult::score).reversed());
		return results;
	}

	private double rrf(int rank) {
		return 1.0 / (this.settings.getRrfK() + rank);
	}

	private static Map<Long, Integer> ranks(List<Long> ids) {
		Map<Long, Integer> ranks = new HashMap<>();
		for (int i = 0; i < ids.size(); i++) {
			ranks.put(ids.get(i), i + 1);
		}
		return ranks;
	}

}
