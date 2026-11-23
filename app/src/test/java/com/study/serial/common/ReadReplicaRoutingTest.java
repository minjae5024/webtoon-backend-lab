package com.study.serial.common;

import java.time.Instant;

import com.study.serial.TestcontainersConfiguration;
import com.study.serial.support.Fixtures;
import com.study.serial.support.MutableClock;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 복제를 걸지 않은 MySQL 두 개를 원본과 복제본으로 둔다. 한쪽에만 넣은 데이터가 보이는지로
 * 요청이 어느 쪽에서 읽었는지 확인한다.
 */
// 캐시를 끄고 DB 라우팅만 본다
@SpringBootTest(properties = { "app.worker.enabled=false", "app.scheduling.enabled=false", "app.cache.strategy=none",
		"app.views.mode=direct", "spring.kafka.admin.auto-create=false" })
@AutoConfigureMockMvc
@Import(ReadReplicaRoutingTest.TestClock.class)
class ReadReplicaRoutingTest {

	static final MySQLContainer primaryMysql = TestcontainersConfiguration.mysql();

	static final MySQLContainer replicaMysql = TestcontainersConfiguration.mysql();

	static {
		primaryMysql.start();
		replicaMysql.start();
	}

	/**
	 * 복제본 풀은 주소가 있을 때만 만든다(@ConditionalOnExpression). 조건은 빈 정의 단계에서 평가되므로,
	 * 빈으로 등록하는 DynamicPropertyRegistrar의 값은 조건에 보이지 않는다. 그래서 여기서는 정적 등록을 쓴다.
	 */
	@DynamicPropertySource
	static void twoDatabases(DynamicPropertyRegistry registry) {
		registry.add("app.datasource.primary.jdbc-url", primaryMysql::getJdbcUrl);
		registry.add("app.datasource.primary.username", primaryMysql::getUsername);
		registry.add("app.datasource.primary.password", primaryMysql::getPassword);
		registry.add("app.datasource.replica.jdbc-url", replicaMysql::getJdbcUrl);
		registry.add("app.datasource.replica.username", replicaMysql::getUsername);
		registry.add("app.datasource.replica.password", replicaMysql::getPassword);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class TestClock {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(TestcontainersConfiguration.DEFAULT_NOW);
		}

	}

	@Autowired
	MockMvcTester mvc;

	Fixtures primary;

	Fixtures replica;

	@BeforeEach
	void setUp() {
		// Flyway는 원본에만 돈다. 복제본에는 같은 스키마를 직접 만든다.
		Flyway.configure()
			.dataSource(replicaMysql.getJdbcUrl(), replicaMysql.getUsername(),
					replicaMysql.getPassword())
			.load()
			.migrate();
		JdbcClient primaryJdbc = jdbc(primaryMysql);
		JdbcClient replicaJdbc = jdbc(replicaMysql);
		for (JdbcClient db : new JdbcClient[] { primaryJdbc, replicaJdbc }) {
			for (String table : new String[] { "series", "episode", "episode_stat", "purchase" }) {
				db.sql("TRUNCATE TABLE " + table).update();
			}
		}
		this.primary = new Fixtures(primaryJdbc);
		this.replica = new Fixtures(replicaJdbc);
	}

	@Test
	@DisplayName("카탈로그 조회는 복제본에서 읽는다")
	void catalogReadsFromReplica() {
		this.replica.series(99, "MON");

		assertThat(this.mvc.get().uri("/series/99")).hasStatusOk();
	}

	@Test
	@DisplayName("구매 여부는 원본에서 읽는다. 복제본에 아직 없는 구매도 바로 반영된다")
	void purchaseCheckReadsFromPrimary() {
		for (Fixtures db : new Fixtures[] { this.primary, this.replica }) {
			db.series(1, "FRI");
			db.episode(10, 1, 1, 300, "2026-11-20T13:00:00Z");
		}
		this.primary.purchase(7, 10, 300);

		assertThat(this.mvc.get().uri("/episodes/10").header("X-Member-Id", "7")).hasStatusOk();
	}

	@Test
	@DisplayName("쓰기는 원본으로 간다")
	void writesGoToPrimary() {
		this.primary.series(1, "FRI");
		this.replica.series(1, "FRI");

		assertThat(this.mvc.post()
			.uri("/admin/episodes")
			.contentType("application/json")
			.content("""
					{"seriesId": 1, "title": "1화", "price": 0, "publishAt": "%s"}
					""".formatted(Instant.parse("2026-12-04T13:00:00Z")))).hasStatus(201);

		String count = "SELECT COUNT(*) FROM episode WHERE series_id = 1";
		assertThat(jdbc(primaryMysql).sql(count).query(Integer.class).single()).isEqualTo(1);
		assertThat(jdbc(replicaMysql).sql(count).query(Integer.class).single()).isZero();
	}

	private static JdbcClient jdbc(MySQLContainer mysql) {
		return JdbcClient.create(
				new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword()));
	}

}
