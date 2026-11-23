package com.study.serial;

import java.time.Instant;

import com.study.serial.support.MutableClock;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	/** 테스트의 기본 현재 시각. 2026-11-27(금) 21:00 KST */
	public static final Instant DEFAULT_NOW = Instant.parse("2026-11-27T12:00:00Z");

	@Bean
	MySQLContainer mysqlContainer() {
		return mysql();
	}

	@Bean
	DynamicPropertyRegistrar primaryDatabaseProperties(MySQLContainer mysqlContainer) {
		return registry -> {
			registry.add("app.datasource.primary.jdbc-url", mysqlContainer::getJdbcUrl);
			registry.add("app.datasource.primary.username", mysqlContainer::getUsername);
			registry.add("app.datasource.primary.password", mysqlContainer::getPassword);
		};
	}

	@Bean
	GenericContainer<?> redisContainer() {
		return redis();
	}

	@Bean
	DynamicPropertyRegistrar redisProperties(GenericContainer<?> redisContainer) {
		return registry -> {
			registry.add("app.redis.cache.host", redisContainer::getHost);
			registry.add("app.redis.cache.port", () -> redisContainer.getMappedPort(6379));
			// 집계용은 같은 컨테이너의 1번 DB를 쓴다
			registry.add("app.redis.counter.host", redisContainer::getHost);
			registry.add("app.redis.counter.port", () -> redisContainer.getMappedPort(6379));
			registry.add("app.redis.counter.database", () -> 1);
		};
	}

	@Bean
	@ServiceConnection
	KafkaContainer kafkaContainer() {
		return new KafkaContainer(DockerImageName.parse("apache/kafka:4.0.0"));
	}

	@Bean
	PostgreSQLContainer searchContainer() {
		return new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
			.withDatabaseName("search");
	}

	@Bean
	DynamicPropertyRegistrar searchDatabaseProperties(PostgreSQLContainer searchContainer) {
		return registry -> {
			registry.add("app.search.datasource.jdbc-url", searchContainer::getJdbcUrl);
			registry.add("app.search.datasource.username", searchContainer::getUsername);
			registry.add("app.search.datasource.password", searchContainer::getPassword);
		};
	}

	@Bean
	@Primary
	MutableClock testClock() {
		return new MutableClock(DEFAULT_NOW);
	}

	public static GenericContainer<?> redis() {
		return new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
	}

	public static MySQLContainer mysql() {
		return new MySQLContainer(DockerImageName.parse("mysql:8.4")).withDatabaseName("serial")
			.withUrlParam("connectionTimeZone", "UTC")
			.withUrlParam("characterEncoding", "UTF-8");
	}

}
