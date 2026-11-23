package com.study.serial.common.cache;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import com.study.serial.TestcontainersConfiguration;
import com.study.serial.common.redis.RedisConfig;
import com.study.serial.common.redis.RedisProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 스프링 컨텍스트 없이 Redis 컨테이너 하나로 캐시 방식별 동작을 확인한다.
 */
class CacheAsideTest {

	static final GenericContainer<?> redisContainer = TestcontainersConfiguration.redis();

	static final TypeReference<String> STRING = new TypeReference<>() {
	};

	static LettuceConnectionFactory factory;

	CacheSettings settings;

	SimpleMeterRegistry registry;

	CacheAside cache;

	StringRedisTemplate redis;

	@BeforeAll
	static void startRedis() {
		redisContainer.start();
		factory = RedisConfig.connectionFactory(new RedisProperties.Instance(redisContainer.getHost(),
				redisContainer.getMappedPort(6379), null, Duration.ofMillis(500), 0));
		factory.start();
	}

	@AfterAll
	static void stopRedis() {
		factory.stop();
		redisContainer.stop();
	}

	@BeforeEach
	void setUp() {
		this.redis = new StringRedisTemplate(factory);
		this.redis.afterPropertiesSet();
		this.redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) c -> {
			c.serverCommands().flushAll();
			return null;
		});
		this.settings = new CacheSettings();
		this.registry = new SimpleMeterRegistry();
		this.cache = new CacheAside(this.redis, JsonMapper.builder().build(), this.settings, this.registry);
	}

	@Test
	@DisplayName("TTL: 두 번째 조회는 캐시에서 읽는다")
	void ttlCachesValue() {
		this.settings.setStrategy(CacheStrategy.TTL);
		AtomicInteger loads = new AtomicInteger();

		this.cache.get("k", STRING, () -> "v" + loads.incrementAndGet());
		String second = this.cache.get("k", STRING, () -> "v" + loads.incrementAndGet());

		assertThat(second).isEqualTo("v1");
		assertThat(loads).hasValue(1);
		assertThat(this.redis.getExpire("k")).isBetween(1L, 60L);
	}

	@Test
	@DisplayName("TTL: 캐시가 빈 순간 동시에 온 요청은 모두 DB를 읽는다")
	void ttlLetsConcurrentMissesThrough() throws Exception {
		this.settings.setStrategy(CacheStrategy.TTL);

		int loads = concurrentMisses(32);

		assertThat(loads).isGreaterThan(1);
	}

	@Test
	@DisplayName("LOCK: 캐시가 빈 순간 동시에 온 요청 중 하나만 DB를 읽고 나머지는 그 결과를 받는다")
	void lockLetsOnlyOneMissThrough() throws Exception {
		this.settings.setStrategy(CacheStrategy.LOCK);

		int loads = concurrentMisses(32);

		assertThat(loads).isEqualTo(1);
		assertThat(this.registry.counter("catalog.cache", "result", "wait_hit").count()).isPositive();
	}

	@Test
	@DisplayName("LOCK: 락을 잡은 쪽이 죽어 캐시가 끝내 채워지지 않으면, 기다리던 요청은 시간이 지난 뒤 직접 읽는다")
	void lockWaiterFallsBackWhenHolderDies() {
		this.settings.setStrategy(CacheStrategy.LOCK);
		this.settings.setLockWait(Duration.ofMillis(200));
		this.redis.opsForValue().set("lock:k", "someone-else", Duration.ofSeconds(10));

		String value = this.cache.get("k", STRING, () -> "fresh");

		assertThat(value).isEqualTo("fresh");
		assertThat(this.registry.counter("catalog.cache", "result", "wait_timeout").count()).isEqualTo(1);
	}

	@Test
	@DisplayName("락은 건 쪽만 푼다. 만료 뒤 다른 요청이 새로 건 락은 지우지 않는다")
	void unlockOnlyRemovesOwnLock() {
		this.settings.setStrategy(CacheStrategy.LOCK);

		this.cache.get("k", STRING, () -> {
			// 내 락이 만료되고 다른 요청이 락을 새로 잡은 상황
			this.redis.opsForValue().set("lock:k", "other-token", Duration.ofSeconds(10));
			return "v";
		});

		assertThat(this.redis.opsForValue().get("lock:k")).isEqualTo("other-token");
	}

	@Test
	@DisplayName("Redis에 닿지 않으면 오류 없이 DB에서 읽는다")
	void fallsBackToLoaderWhenRedisIsDown() {
		LettuceConnectionFactory broken = RedisConfig
			.connectionFactory(new RedisProperties.Instance("127.0.0.1", 1, null, Duration.ofMillis(200), 0));
		broken.start();
		try {
			StringRedisTemplate down = new StringRedisTemplate(broken);
			down.afterPropertiesSet();
			for (CacheStrategy strategy : List.of(CacheStrategy.TTL, CacheStrategy.LOCK, CacheStrategy.PREWARM)) {
				this.settings.setStrategy(strategy);
				CacheAside cache = new CacheAside(down, JsonMapper.builder().build(), this.settings, this.registry);

				assertThat(cache.get("k", STRING, () -> "from-db")).isEqualTo("from-db");
			}
			assertThat(this.registry.counter("catalog.cache", "result", "error").count()).isPositive();
		}
		finally {
			broken.stop();
		}
	}

	@Test
	@DisplayName("NONE은 Redis를 쓰지 않는다")
	void noneSkipsRedis() {
		this.settings.setStrategy(CacheStrategy.NONE);

		this.cache.get("k", STRING, () -> "v");

		assertThat(this.redis.hasKey("k")).isFalse();
	}

	/** 같은 키를 동시에 요청하고 DB를 몇 번 읽었는지 돌려준다. DB 조회는 200ms 걸린다고 가정한다. */
	private int concurrentMisses(int threads) throws Exception {
		AtomicInteger loads = new AtomicInteger();
		Supplier<String> slowLoader = () -> {
			loads.incrementAndGet();
			sleep(200);
			return "v";
		};
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<String>> results = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				results.add(pool.submit(() -> {
					start.await();
					return this.cache.get("hot", STRING, slowLoader);
				}));
			}
			start.countDown();
			for (Future<String> result : results) {
				assertThat(result.get()).isEqualTo("v");
			}
			return loads.get();
		}
		finally {
			pool.shutdownNow();
		}
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

}
