package com.study.serial.support;

import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import javax.sql.DataSource;

import com.study.serial.TestcontainersConfiguration;
import com.study.serial.comment.ModerationSettings;
import com.study.serial.common.cache.CacheSettings;
import com.study.serial.common.cache.CacheStrategy;
import com.study.serial.engagement.ViewCountMode;
import com.study.serial.engagement.ViewCounter;
import com.study.serial.engagement.ViewSettings;
import com.study.serial.notification.FakePushSender;
import com.study.serial.purchase.PurchaseSettings;
import com.study.serial.search.SearchStore;
import com.study.serial.purchase.WalletLock;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * 실제 MySQL과 Redis 컨테이너 위에서 애플리케이션 전체를 띄운다. 테스트마다 표와 Redis를 비우고 시각을 기본값으로 돌린다.
 * 스케줄 작업은 끄고, 테스트가 필요한 작업을 직접 호출한다. 지표 내보내기는 테스트에서 기본으로 꺼져 있어 켠다.
 */
@SpringBootTest(properties = { "app.worker.enabled=false", "app.scheduling.enabled=false",
		"app.notification.retry-initial-interval=50ms", "app.moderation.read-timeout=500ms",
		"app.moderation.circuit-wait=300ms", "app.moderation.calls-per-minute=1000", "app.search.enabled=true" })
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

	static final List<String> TABLES = List.of("member", "series", "episode", "subscription", "wallet", "wallet_ledger",
			"purchase", "idempotency_record", "episode_stat", "episode_view_bucket", "episode_like", "episode_comment",
			"notification", "outbox_event", "BATCH_STEP_EXECUTION_CONTEXT", "BATCH_STEP_EXECUTION",
			"BATCH_JOB_EXECUTION_CONTEXT", "BATCH_JOB_EXECUTION_PARAMS", "BATCH_JOB_EXECUTION", "BATCH_JOB_INSTANCE");

	@Autowired
	protected MockMvcTester mvc;

	@Autowired
	protected JdbcClient jdbc;

	@Autowired
	protected MutableClock clock;

	@Autowired
	protected CacheSettings cacheSettings;

	@Autowired
	protected StringRedisTemplate redis;

	@Autowired
	protected PurchaseSettings purchaseSettings;

	@Autowired
	protected ViewSettings viewSettings;

	@Autowired
	protected ViewCounter viewCounter;

	@Autowired
	protected DataSource dataSource;

	@Autowired
	protected FakePushSender fakePush;

	@Autowired
	protected CircuitBreaker circuitBreaker;

	@Autowired
	protected ModerationSettings moderationSettings;

	@Autowired
	protected SearchStore searchStore;

	protected Fixtures fixtures;

	@BeforeEach
	void resetDatabaseAndClock() {
		// 배치 메타데이터 표는 외래 키로 묶여 있다. 검사를 끄는 설정은 커넥션 단위라 한 커넥션에서 비운다.
		new JdbcTemplate(this.dataSource).execute((ConnectionCallback<Void>) connection -> {
			try (Statement statement = connection.createStatement()) {
				statement.execute("SET FOREIGN_KEY_CHECKS = 0");
				for (String table : TABLES) {
					statement.execute("TRUNCATE TABLE " + table);
				}
				statement.execute("SET FOREIGN_KEY_CHECKS = 1");
			}
			return null;
		});
		this.viewCounter.drainPending();
		this.clock.set(TestcontainersConfiguration.DEFAULT_NOW);
		this.redis.execute((RedisCallback<Object>) connection -> {
			connection.serverCommands().flushAll();
			return null;
		});
		// 캐시를 다루지 않는 테스트는 DB를 바로 읽는다. 캐시 테스트가 방식을 직접 고른다.
		this.cacheSettings.setStrategy(CacheStrategy.NONE);
		this.cacheSettings.setTtl(Duration.ofSeconds(60));
		this.cacheSettings.setLockWait(Duration.ofSeconds(2));
		this.cacheSettings.setPrewarmLead(Duration.ofSeconds(60));
		this.cacheSettings.setPrewarmLookahead(Duration.ofMinutes(2));
		this.purchaseSettings.setLock(WalletLock.CONDITIONAL);
		this.purchaseSettings.setMaxAttempts(10);
		this.purchaseSettings.setRaceWindow(Duration.ZERO);
		this.viewSettings.setMode(ViewCountMode.REDIS);
		this.fakePush.reset();
		this.circuitBreaker.reset();
		this.searchStore.clear();
		this.moderationSettings.setShowPending(true);
		this.fixtures = new Fixtures(this.jdbc);
	}

}
