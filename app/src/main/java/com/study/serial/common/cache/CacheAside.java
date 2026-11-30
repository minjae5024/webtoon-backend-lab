package com.study.serial.common.cache;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 캐시 우선 조회. 방식은 {@link CacheSettings#getStrategy()}를 따른다.
 *
 * Redis 오류는 삼키고 DB에서 읽는다. 캐시가 멈춰도 응답은 느려질 뿐 실패하지 않아야 한다.
 * 결과는 지표 catalog.cache{result}로, DB를 읽은 횟수와 시간은 catalog.cache.load로 남긴다.
 */
@Component
@EnableConfigurationProperties(CacheSettings.class)
public class CacheAside {

	/** 내가 건 락일 때만 지운다. 락이 만료된 뒤 다른 요청이 새로 건 락을 지우지 않기 위해서다. */
	private static final RedisScript<Long> UNLOCK = new DefaultRedisScript<>(
			"if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
			Long.class);

	private static final Logger log = LoggerFactory.getLogger(CacheAside.class);

	private final StringRedisTemplate redis;

	private final JsonMapper json;

	private final CacheSettings settings;

	private final MeterRegistry registry;

	private final Timer load;

	public CacheAside(StringRedisTemplate redis, JsonMapper json, CacheSettings settings, MeterRegistry registry) {
		this.redis = redis;
		this.json = json;
		this.settings = settings;
		this.registry = registry;
		this.load = Timer.builder("catalog.cache.load").register(registry);
	}

	public <T> T get(String key, TypeReference<T> type, Supplier<T> loader) {
		CacheStrategy strategy = this.settings.getStrategy();
		if (strategy == CacheStrategy.NONE) {
			return load(loader);
		}
		String cached = read(key);
		if (cached != null) {
			record("hit");
			return this.json.readValue(cached, type);
		}
		record("miss");
		if (strategy == CacheStrategy.TTL) {
			T value = load(loader);
			write(key, value, this.settings.getTtl());
			return value;
		}
		return loadWithLock(key, type, loader);
	}

	/**
	 * 키가 keep 이상 남아 있으면 그대로 두고, 아니면 loader의 값을 ttl로 넣는다. 사전 적재에서 쓴다.
	 * 값은 DB 상태만으로 정해지므로 여러 서버가 동시에 넣어도 결과가 같다. loader가 null을 주면 넣지 않는다.
	 *
	 * @return 새로 넣었으면 true
	 */
	public boolean ensure(String key, Duration keep, Duration ttl, Supplier<?> loader) {
		Long remaining;
		try {
			remaining = this.redis.getExpire(key, TimeUnit.MILLISECONDS);
		}
		catch (DataAccessException e) {
			redisError("ensure", e);
			return false;
		}
		// -2는 키가 없음, -1은 만료 시각이 없음
		if (remaining != null && (remaining == -1 || remaining >= keep.toMillis())) {
			return false;
		}
		Object value = loader.get();
		return value != null && write(key, value, ttl);
	}

	/** 키를 지운다. 지우지 못하면 TTL이 지나 사라질 때까지 남는다. */
	public void evict(Collection<String> keys) {
		try {
			this.redis.delete(keys);
		}
		catch (DataAccessException e) {
			redisError("evict", e);
		}
	}

	private <T> T loadWithLock(String key, TypeReference<T> type, Supplier<T> loader) {
		String lockKey = "lock:" + key;
		String token = UUID.randomUUID().toString();
		Boolean acquired = tryLock(lockKey, token);
		if (acquired == null) {
			return load(loader);
		}
		if (acquired) {
			try {
				// 락을 기다리는 사이 다른 요청이 이미 채웠을 수 있다
				String cached = read(key);
				if (cached != null) {
					return this.json.readValue(cached, type);
				}
				T value = load(loader);
				write(key, value, this.settings.getTtl());
				return value;
			}
			finally {
				unlock(lockKey, token);
			}
		}

		long deadline = System.nanoTime() + this.settings.getLockWait().toNanos();
		while (System.nanoTime() < deadline) {
			sleep(this.settings.getLockPoll());
			String cached = read(key);
			if (cached != null) {
				record("wait_hit");
				return this.json.readValue(cached, type);
			}
		}
		// 락을 잡은 요청이 느리거나 죽었다. 더 기다리지 않고 직접 읽는다.
		record("wait_timeout");
		return load(loader);
	}

	private <T> T load(Supplier<T> loader) {
		return this.load.record(loader);
	}

	private String read(String key) {
		try {
			return this.redis.opsForValue().get(key);
		}
		catch (DataAccessException e) {
			redisError("read", e);
			return null;
		}
	}

	private boolean write(String key, Object value, Duration ttl) {
		try {
			this.redis.opsForValue().set(key, this.json.writeValueAsString(value), ttl);
			return true;
		}
		catch (DataAccessException e) {
			redisError("write", e);
			return false;
		}
	}

	private Boolean tryLock(String lockKey, String token) {
		try {
			return this.redis.opsForValue().setIfAbsent(lockKey, token, this.settings.getLockLease());
		}
		catch (DataAccessException e) {
			redisError("lock", e);
			return null;
		}
	}

	private void unlock(String lockKey, String token) {
		try {
			this.redis.execute(UNLOCK, List.of(lockKey), token);
		}
		catch (DataAccessException e) {
			redisError("unlock", e);
		}
	}

	private void redisError(String operation, DataAccessException e) {
		record("error");
		log.debug("cache {} failed: {}", operation, e.getMessage());
	}

	private void record(String result) {
		this.registry.counter("catalog.cache", "result", result).increment();
	}

	private static void sleep(Duration duration) {
		try {
			Thread.sleep(duration);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

}
