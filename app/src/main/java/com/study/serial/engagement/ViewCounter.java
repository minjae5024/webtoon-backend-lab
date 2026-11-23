package com.study.serial.engagement;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 회차 조회를 센다. DB 반영 방식은 {@link ViewSettings#getMode()}를 따른다.
 * 실시간 순위는 방식과 관계없이 집계용 Redis의 시간대별 정렬 집합에 쌓는다.
 */
@Component
@EnableConfigurationProperties(ViewSettings.class)
public class ViewCounter {

	/**
	 * 버킷 시각은 앱 서버가 아니라 Redis 서버 시각(TIME)으로 정한다. 앱 서버마다 시계가 달라도 같은 분의 조회는
	 * 같은 버킷에 들어간다. 버킷 증가, 버킷 목록 등록, 순위 증가를 한 번의 왕복으로 처리한다.
	 */
	static final RedisScript<Long> RECORD_VIEW = new DefaultRedisScript<>("""
			local now = tonumber(redis.call('TIME')[1])
			local bucket = now - (now % 60)
			local hour = now - (now % 3600)
			local key = 'views:' .. bucket
			redis.call('HINCRBY', key, ARGV[1], 1)
			redis.call('EXPIRE', key, 86400)
			redis.call('ZADD', 'views:buckets', bucket, bucket)
			redis.call('ZINCRBY', 'rank:' .. hour, 1, ARGV[1])
			redis.call('EXPIRE', 'rank:' .. hour, 7200)
			return bucket
			""", Long.class);

	static final RedisScript<Long> RECORD_RANK = new DefaultRedisScript<>("""
			local now = tonumber(redis.call('TIME')[1])
			local hour = now - (now % 3600)
			redis.call('ZINCRBY', 'rank:' .. hour, 1, ARGV[1])
			redis.call('EXPIRE', 'rank:' .. hour, 7200)
			return hour
			""", Long.class);

	private static final Logger log = LoggerFactory.getLogger(ViewCounter.class);

	private final StringRedisTemplate redis;

	private final JdbcClient jdbc;

	private final ViewSettings settings;

	private final MeterRegistry registry;

	private final Map<Long, LongAdder> pending = new ConcurrentHashMap<>();

	ViewCounter(@Qualifier("counterRedis") StringRedisTemplate redis, JdbcClient jdbc, ViewSettings settings,
			MeterRegistry registry) {
		this.redis = redis;
		this.jdbc = jdbc;
		this.settings = settings;
		this.registry = registry;
	}

	public void record(long episodeId) {
		ViewCountMode mode = this.settings.getMode();
		switch (mode) {
			case DIRECT -> {
				// 트랜잭션 없이 원본에 바로 쓴다. 인기 회차의 같은 행을 모든 요청이 잠그고 고친다.
				this.jdbc.sql("UPDATE episode_stat SET view_count = view_count + 1 WHERE episode_id = ?")
					.param(episodeId)
					.update();
				redis(RECORD_RANK, episodeId, "rank");
			}
			case REDIS -> {
				if (!redis(RECORD_VIEW, episodeId, "bucket")) {
					this.registry.counter("views.lost", "mode", mode.name()).increment();
				}
			}
			case MEMORY -> {
				this.pending.computeIfAbsent(episodeId, id -> new LongAdder()).increment();
				redis(RECORD_RANK, episodeId, "rank");
			}
		}
		this.registry.counter("views.recorded", "mode", mode.name()).increment();
	}

	/** MEMORY 방식에서 모은 조회수를 꺼낸다. 꺼낸 만큼은 0으로 돌아간다. */
	public Map<Long, Long> drainPending() {
		Map<Long, Long> drained = new java.util.HashMap<>();
		this.pending.forEach((episodeId, adder) -> {
			long count = adder.sumThenReset();
			if (count > 0) {
				drained.put(episodeId, count);
			}
		});
		return drained;
	}

	private boolean redis(RedisScript<Long> script, long episodeId, String purpose) {
		try {
			this.redis.execute(script, List.of(), String.valueOf(episodeId));
			return true;
		}
		catch (DataAccessException e) {
			this.registry.counter("views.redis.error", "purpose", purpose).increment();
			log.debug("counter redis failed: {}", e.getMessage());
			return false;
		}
	}

}
