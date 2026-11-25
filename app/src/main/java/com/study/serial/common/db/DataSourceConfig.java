package com.study.serial.common.db;

import java.time.Duration;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

/**
 * 읽기 전용 트랜잭션은 복제본으로, 나머지는 원본으로 보낸다. (docs/design.md 3.3)
 *
 * LazyConnectionDataSourceProxy는 실제 커넥션을 첫 SQL을 실행할 때까지 미룬다. 그 사이에 트랜잭션 매니저가
 * 커넥션에 setReadOnly(true)를 호출하면, 그 기록을 보고 읽기 전용 DataSource에서 커넥션을 꺼낸다.
 * 트랜잭션 밖의 조회는 원본으로 간다. 복제본 주소가 없으면 모든 요청이 원본으로 간다.
 */
@Configuration(proxyBeanMethods = false)
public class DataSourceConfig {

	@Bean(destroyMethod = "close")
	@ConfigurationProperties("app.datasource.primary")
	HikariDataSource primaryDataSource() {
		HikariDataSource dataSource = new HikariDataSource();
		dataSource.setPoolName("primary");
		return dataSource;
	}

	@Bean(destroyMethod = "close")
	@ConfigurationProperties("app.datasource.replica")
	@ConditionalOnExpression("!'${app.datasource.replica.jdbc-url:}'.isBlank()")
	HikariDataSource replicaDataSource() {
		HikariDataSource dataSource = new HikariDataSource();
		dataSource.setPoolName("replica");
		return dataSource;
	}

	/**
	 * 복제본 실패 시 원본으로 넘기기는 app.datasource.replica-fallback.enabled로 켠다(ReplicaFallbackDataSource).
	 */
	@Bean
	@Primary
	DataSource dataSource(@Qualifier("primaryDataSource") DataSource primary,
			@Qualifier("replicaDataSource") ObjectProvider<DataSource> replica,
			@Value("${app.datasource.replica-fallback.enabled:false}") boolean fallback,
			@Value("${app.datasource.replica-fallback.retry-after:5s}") Duration retryAfter,
			ObjectProvider<MeterRegistry> registry) {
		LazyConnectionDataSourceProxy proxy = new LazyConnectionDataSourceProxy(primary);
		replica.ifAvailable(r -> proxy.setReadOnlyDataSource(fallback ? new ReplicaFallbackDataSource(r, primary,
				retryAfter, registry.getIfAvailable(SimpleMeterRegistry::new)) : r));
		return proxy;
	}

}
