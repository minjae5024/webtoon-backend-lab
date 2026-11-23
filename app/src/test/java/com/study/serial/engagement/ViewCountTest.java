package com.study.serial.engagement;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 조회수 반영 방식별 동작. 기본 데이터에서 1화(id 1)는 무료로 공개되어 있다.
 * Redis 버킷은 Redis 서버 시각으로 정해져 테스트 시계로 옮길 수 없다. 그래서 "닫힌 버킷"은 과거 시각의 키를 직접 만들어 흉내 낸다.
 */
class ViewCountTest extends IntegrationTest {

	/** 2020-01-01 00:00 UTC. 반드시 닫혀 있는 버킷 */
	static final long OLD_BUCKET = 1_577_836_800L;

	@Autowired
	ViewBucketFlusher flusher;

	@Autowired
	MemoryViewFlusher memoryFlusher;

	@Autowired
	@Qualifier("counterRedis")
	StringRedisTemplate counter;

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
	}

	@Test
	@DisplayName("DIRECT: 조회마다 DB에 바로 더한다")
	void directUpdatesDatabase() {
		this.viewSettings.setMode(ViewCountMode.DIRECT);

		view(1, 3);

		assertThat(viewCount(1)).isEqualTo(3);
	}

	@Test
	@DisplayName("REDIS: 조회는 지금 분의 버킷에만 쌓이고 DB는 그대로다")
	void redisAccumulatesInCurrentBucket() {
		view(1, 3);

		assertThat(viewCount(1)).isZero();
		String bucket = this.counter.opsForZSet().range(CounterKeys.BUCKET_INDEX, 0, -1).iterator().next();
		assertThat(this.counter.opsForHash().get(CounterKeys.bucket(Long.parseLong(bucket)), "1")).isEqualTo("3");
	}

	@Test
	@DisplayName("REDIS: 지금 분의 버킷은 닫히지 않았으므로 반영하지 않는다")
	void openBucketIsNotFlushed() {
		view(1, 3);

		assertThat(this.flusher.flushClosedBuckets()).isZero();
		assertThat(viewCount(1)).isZero();
	}

	@Test
	@DisplayName("REDIS: 닫힌 버킷을 반영하면 DB에 더하고 Redis에서 지운다")
	void flushesClosedBucket() {
		bucket(OLD_BUCKET, Map.of("1", "3", "2", "5"));

		assertThat(this.flusher.flushClosedBuckets()).isEqualTo(1);

		assertThat(viewCount(1)).isEqualTo(3);
		assertThat(viewCount(2)).isEqualTo(5);
		assertThat(this.counter.hasKey(CounterKeys.bucket(OLD_BUCKET))).isFalse();
		assertThat(this.counter.opsForZSet().size(CounterKeys.BUCKET_INDEX)).isZero();
	}

	@Test
	@DisplayName("REDIS: 반영을 마친 뒤 Redis 정리 전에 멈춰 같은 버킷이 다시 나와도 두 번 더하지 않는다")
	void completedBucketIsNotAppliedTwice() {
		bucket(OLD_BUCKET, Map.of("1", "3"));
		this.flusher.flushClosedBuckets();

		bucket(OLD_BUCKET, Map.of("1", "3"));

		assertThat(this.flusher.flushClosedBuckets()).isEqualTo(1);
		assertThat(viewCount(1)).isEqualTo(3);
		assertThat(this.counter.hasKey(CounterKeys.bucket(OLD_BUCKET))).isFalse();
	}

	@Test
	@DisplayName("REDIS: 이미 반영된 (버킷, 회차)는 건너뛰고 나머지만 더한다")
	void skipsRowsAlreadyApplied() {
		this.jdbc.sql("INSERT INTO episode_view_bucket (bucket_start, episode_id, view_count) VALUES (?, 1, 3)")
			.param(LocalDateTime.ofEpochSecond(OLD_BUCKET, 0, ZoneOffset.UTC))
			.update();
		bucket(OLD_BUCKET, Map.of("1", "3", "2", "5"));

		this.flusher.flushClosedBuckets();

		assertThat(viewCount(1)).isZero();
		assertThat(viewCount(2)).isEqualTo(5);
	}

	@Test
	@DisplayName("MEMORY: 인스턴스에 모았다가 반영할 때 한 번에 더한다")
	void memoryFlushesInBatch() {
		this.viewSettings.setMode(ViewCountMode.MEMORY);
		view(1, 3);
		assertThat(viewCount(1)).isZero();

		assertThat(this.memoryFlusher.flush()).isEqualTo(1);

		assertThat(viewCount(1)).isEqualTo(3);
		assertThat(this.memoryFlusher.flush()).isZero();
	}

	@Test
	@DisplayName("구매하지 않은 유료 회차는 세지 않는다")
	void lockedEpisodeIsNotCounted() {
		this.viewSettings.setMode(ViewCountMode.DIRECT);

		this.mvc.get().uri("/episodes/2").header("X-Member-Id", "7").exchange();

		assertThat(viewCount(2)).isZero();
	}

	@Test
	@DisplayName("실시간 순위는 이번 시간대의 조회수 순서다")
	void ranksByViewsInCurrentHour() {
		this.fixtures.purchase(7, 2, 300);
		view(1, 2);
		view(2, 5);

		assertThat(this.mvc.get().uri("/rankings/realtime?size=2")).hasStatusOk()
			.bodyJson()
			.isLenientlyEqualTo("""
					[{"rank": 1, "episodeId": 2, "seriesTitle": "작품 1", "views": 5},
					 {"rank": 2, "episodeId": 1, "views": 2}]
					""");
	}

	private void view(long episodeId, int times) {
		for (int i = 0; i < times; i++) {
			this.mvc.get().uri("/episodes/{id}", episodeId).header("X-Member-Id", "7").exchange();
		}
	}

	private void bucket(long bucketStart, Map<String, String> counts) {
		this.counter.opsForHash().putAll(CounterKeys.bucket(bucketStart), counts);
		this.counter.opsForZSet().add(CounterKeys.BUCKET_INDEX, String.valueOf(bucketStart), bucketStart);
	}

	private long viewCount(long episodeId) {
		return this.jdbc.sql("SELECT view_count FROM episode_stat WHERE episode_id = ?")
			.param(episodeId)
			.query(Long.class)
			.single();
	}

}
