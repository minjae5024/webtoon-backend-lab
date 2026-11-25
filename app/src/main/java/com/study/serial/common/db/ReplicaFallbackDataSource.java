package com.study.serial.common.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import javax.sql.DataSource;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * 복제본에서 커넥션을 얻지 못하면 원본에서 읽는다. (docs/experiment-plan.md 실험 D5)
 *
 * 복제본이 멈추면 풀이 새 커넥션을 만들지 못해 connectionTimeout(HikariCP 기본 30초)만큼 기다린 뒤 실패한다.
 * 그동안 읽기 요청 스레드가 모두 묶인다(로컬 예행에서 검색 DB를 멈췄을 때 30초 대기를 봤다).
 * 이 클래스는 복제본 실패를 한 번 보면 retryAfter 동안 복제본을 건너뛰고 원본을 쓴다. 그 뒤 첫 요청이 복제본을 다시 시도한다.
 * 첫 실패까지 기다리는 시간은 복제본 풀의 connection-timeout으로 줄인다.
 *
 * 원본이 복제본의 읽기까지 받으므로, 원본이 버틸 여유가 있을 때만 켠다. 그래서 기본값은 꺼져 있다.
 */
public class ReplicaFallbackDataSource extends DelegatingDataSource {

	private static final Logger log = LoggerFactory.getLogger(ReplicaFallbackDataSource.class);

	private final DataSource primary;

	private final Duration retryAfter;

	private final Clock clock;

	private final Counter failed;

	private final Counter skipped;

	private volatile Instant skipUntil = Instant.MIN;

	public ReplicaFallbackDataSource(DataSource replica, DataSource primary, Duration retryAfter, MeterRegistry registry) {
		this(replica, primary, retryAfter, registry, Clock.systemUTC());
	}

	ReplicaFallbackDataSource(DataSource replica, DataSource primary, Duration retryAfter, MeterRegistry registry,
			Clock clock) {
		super(replica);
		this.primary = primary;
		this.retryAfter = retryAfter;
		this.clock = clock;
		this.failed = Counter.builder("datasource.replica.fallback")
			.description("복제본 대신 원본에서 커넥션을 얻은 횟수")
			.tag("reason", "unavailable")
			.register(registry);
		this.skipped = Counter.builder("datasource.replica.fallback").tag("reason", "skipped").register(registry);
	}

	@Override
	public Connection getConnection() throws SQLException {
		if (skipping()) {
			this.skipped.increment();
			return this.primary.getConnection();
		}
		try {
			return obtainTargetDataSource().getConnection();
		}
		catch (SQLException ex) {
			return fallBack(ex);
		}
	}

	@Override
	public Connection getConnection(String username, String password) throws SQLException {
		if (skipping()) {
			this.skipped.increment();
			return this.primary.getConnection(username, password);
		}
		try {
			return obtainTargetDataSource().getConnection(username, password);
		}
		catch (SQLException ex) {
			return fallBack(ex);
		}
	}

	boolean skipping() {
		return this.clock.instant().isBefore(this.skipUntil);
	}

	private Connection fallBack(SQLException ex) throws SQLException {
		this.skipUntil = this.clock.instant().plus(this.retryAfter);
		this.failed.increment();
		log.warn("복제본에서 커넥션을 얻지 못해 {} 동안 원본에서 읽는다: {}", this.retryAfter, ex.getMessage());
		return this.primary.getConnection();
	}

}
