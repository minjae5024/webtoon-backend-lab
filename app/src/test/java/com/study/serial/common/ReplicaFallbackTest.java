package com.study.serial.common;

import java.time.Duration;

import com.study.serial.TestcontainersConfiguration;
import com.study.serial.support.Fixtures;
import com.study.serial.support.MutableClock;
import io.micrometer.core.instrument.MeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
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
 * 복제본이 멈추면 읽기가 원본으로 넘어가는지 본다(실험 D5의 수정). 복제를 걸지 않은 MySQL 두 개를 쓰고,
 * 한쪽에만 넣은 작품이 보이는지로 어느 쪽에서 읽었는지 가린다. 복제본 컨테이너를 멈추므로 클래스를 따로 둔다.
 */
@SpringBootTest(properties = { "app.worker.enabled=false", "app.scheduling.enabled=false", "app.cache.strategy=none",
		"app.views.mode=direct", "spring.kafka.admin.auto-create=false", "app.datasource.replica-fallback.enabled=true",
		"app.datasource.replica-fallback.retry-after=1m", "app.datasource.replica.connection-timeout=1000" })
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import(ReplicaFallbackTest.TestClock.class)
class ReplicaFallbackTest {

	static final MySQLContainer primaryMysql = TestcontainersConfiguration.mysql();

	static final MySQLContainer replicaMysql = TestcontainersConfiguration.mysql();

	static {
		primaryMysql.start();
		replicaMysql.start();
		Flyway.configure()
			.dataSource(replicaMysql.getJdbcUrl(), replicaMysql.getUsername(), replicaMysql.getPassword())
			.load()
			.migrate();
	}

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

	@Autowired
	MeterRegistry registry;

	@Test
	@DisplayName("복제본이 멈추면 곧 원본에서 읽고, 그다음 요청은 복제본을 기다리지 않는다")
	void fallsBackToPrimaryWhenReplicaStops() {
		new Fixtures(jdbc(primaryMysql)).series(98, "MON");
		new Fixtures(jdbc(replicaMysql)).series(99, "MON");
		// 처음에는 복제본에서 읽는다: 복제본에만 있는 99가 보이고 원본에만 있는 98은 없다
		assertThat(this.mvc.get().uri("/series/99")).hasStatusOk();
		assertThat(this.mvc.get().uri("/series/98")).hasStatus(404);

		replicaMysql.stop();

		// 풀에 남은 커넥션은 쓰는 순간에야 끊긴 것을 알게 되어, 그 요청은 실패한다(이 클래스가 막지 못하는 부분이다).
		// 끊긴 커넥션이 풀에서 빠지면 새 커넥션을 만들다 실패하고, 그때부터 원본으로 넘어간다.
		long started = System.nanoTime();
		int failed = 0;
		while (this.mvc.get().uri("/series/98").exchange().getResponse().getStatus() != 200) {
			failed++;
			assertThat(Duration.ofNanos(System.nanoTime() - started)).as("원본으로 넘어가기까지").isLessThan(Duration.ofSeconds(10));
		}
		Duration recovered = Duration.ofNanos(System.nanoTime() - started);
		started = System.nanoTime();
		assertThat(this.mvc.get().uri("/series/98")).hasStatusOk();
		Duration next = Duration.ofNanos(System.nanoTime() - started);

		System.out.printf("복제본 중지 뒤: 실패 %d건, 원본으로 넘어가기까지 %d ms, 다음 요청 %d ms%n", failed, recovered.toMillis(),
				next.toMillis());
		// 기본 설정(대기 한도 30초, 넘기기 없음)이면 이 요청들이 30초씩 기다린 뒤 실패한다
		assertThat(recovered).isLessThan(Duration.ofSeconds(5));
		assertThat(next).isLessThan(Duration.ofMillis(500));
		assertThat(fallbacks("unavailable")).isGreaterThanOrEqualTo(1);
		assertThat(fallbacks("skipped")).isGreaterThanOrEqualTo(1);
	}

	private double fallbacks(String reason) {
		var counter = this.registry.find("datasource.replica.fallback").tag("reason", reason).counter();
		return counter == null ? 0 : counter.count();
	}

	private static JdbcClient jdbc(MySQLContainer mysql) {
		return JdbcClient.create(
				new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword()));
	}

}
