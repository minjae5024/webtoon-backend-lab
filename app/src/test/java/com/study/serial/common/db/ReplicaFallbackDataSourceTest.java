package com.study.serial.common.db;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import com.study.serial.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.jdbc.datasource.AbstractDataSource;

import static org.assertj.core.api.Assertions.assertThat;

class ReplicaFallbackDataSourceTest {

	final MutableClock clock = new MutableClock(Instant.parse("2026-11-27T13:00:00Z"));

	final StubDataSource replica = new StubDataSource();

	final StubDataSource primary = new StubDataSource();

	final ReplicaFallbackDataSource dataSource = new ReplicaFallbackDataSource(this.replica, this.primary,
			Duration.ofSeconds(5), new SimpleMeterRegistry(), this.clock);

	@Test
	@DisplayName("복제본이 살아 있으면 복제본에서 커넥션을 얻는다")
	void usesReplicaWhileHealthy() throws SQLException {
		assertThat(this.dataSource.getConnection()).isSameAs(this.replica.connection);
		assertThat(this.primary.calls).hasValue(0);
	}

	@Test
	@DisplayName("복제본이 실패하면 원본을 주고, 정한 시간 동안은 복제본을 시도하지 않는다")
	void skipsReplicaAfterFailure() throws SQLException {
		this.replica.failing = true;

		assertThat(this.dataSource.getConnection()).isSameAs(this.primary.connection);
		this.clock.advance(Duration.ofSeconds(4));
		assertThat(this.dataSource.getConnection()).isSameAs(this.primary.connection);

		assertThat(this.replica.calls).hasValue(1);
		assertThat(this.primary.calls).hasValue(2);
	}

	@Test
	@DisplayName("시간이 지나면 복제본을 다시 시도하고, 살아났으면 복제본으로 돌아간다")
	void retriesReplicaAfterWindow() throws SQLException {
		this.replica.failing = true;
		this.dataSource.getConnection();

		this.replica.failing = false;
		this.clock.advance(Duration.ofSeconds(5));

		assertThat(this.dataSource.getConnection()).isSameAs(this.replica.connection);
		assertThat(this.dataSource.skipping()).isFalse();
	}

	static class StubDataSource extends AbstractDataSource {

		final Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> null);

		final AtomicInteger calls = new AtomicInteger();

		volatile boolean failing;

		@Override
		public Connection getConnection() throws SQLException {
			this.calls.incrementAndGet();
			if (this.failing) {
				throw new SQLTransientConnectionException("Connection is not available, request timed out");
			}
			return this.connection;
		}

		@Override
		public Connection getConnection(String username, String password) throws SQLException {
			return getConnection();
		}

	}

}
