package com.study.serial.engagement;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.study.serial.common.cache.CacheAside;
import tools.jackson.core.type.TypeReference;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * 실시간 순위: 지금 시간대(Redis 서버 시각 기준 정시부터)의 조회수 상위 회차.
 * 정렬 집합의 ZREVRANGE는 상위 N개를 O(log M + N)에 꺼낸다. 제목을 붙인 결과는 캐시에 둔다.
 */
@Service
public class RankingService {

	public record RankedEpisode(int rank, long episodeId, long seriesId, String seriesTitle, int episodeNo,
			String title, long views) {
	}

	static final TypeReference<List<RankedEpisode>> RANKING = new TypeReference<>() {
	};

	@SuppressWarnings("rawtypes")
	static final RedisScript<List> TOP = new DefaultRedisScript<>("""
			local now = tonumber(redis.call('TIME')[1])
			local hour = now - (now % 3600)
			return redis.call('ZREVRANGE', 'rank:' .. hour, 0, tonumber(ARGV[1]) - 1, 'WITHSCORES')
			""", List.class);

	private final StringRedisTemplate redis;

	private final JdbcClient jdbc;

	private final CacheAside cache;

	RankingService(@Qualifier("counterRedis") StringRedisTemplate redis, JdbcClient jdbc, CacheAside cache) {
		this.redis = redis;
		this.jdbc = jdbc;
		this.cache = cache;
	}

	public List<RankedEpisode> top(int size) {
		return this.cache.get("ranking:" + size, RANKING, () -> load(size));
	}

	private List<RankedEpisode> load(int size) {
		List<?> raw;
		try {
			raw = this.redis.execute(TOP, List.of(), String.valueOf(size));
		}
		catch (DataAccessException e) {
			return List.of(); // 집계용 Redis가 멈추면 순위를 비운다. 회차 조회는 계속된다.
		}
		if (raw == null || raw.isEmpty()) {
			return List.of();
		}
		List<long[]> scored = new ArrayList<>();
		for (int i = 0; i + 1 < raw.size(); i += 2) {
			scored.add(new long[] { Long.parseLong(raw.get(i).toString()),
					(long) Double.parseDouble(raw.get(i + 1).toString()) });
		}
		Map<Long, Map<String, Object>> episodes = this.jdbc.sql("""
				SELECT e.id, e.series_id, s.title AS series_title, e.episode_no, e.title
				FROM episode e JOIN series s ON s.id = e.series_id
				WHERE e.id IN (:ids)
				""")
			.param("ids", scored.stream().map(s -> s[0]).toList())
			.query()
			.listOfRows()
			.stream()
			.collect(Collectors.toMap(row -> ((Number) row.get("id")).longValue(), Function.identity()));

		List<RankedEpisode> result = new ArrayList<>();
		for (long[] s : scored) {
			Map<String, Object> e = episodes.get(s[0]);
			if (e != null) {
				result.add(new RankedEpisode(result.size() + 1, s[0], ((Number) e.get("series_id")).longValue(),
						(String) e.get("series_title"), ((Number) e.get("episode_no")).intValue(),
						(String) e.get("title"), s[1]));
			}
		}
		return result;
	}

}
