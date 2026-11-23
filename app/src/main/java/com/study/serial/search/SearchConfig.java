package com.study.serial.search;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 분위기 검색용 PostgreSQL(pgvector). app.search.enabled=true일 때만 켠다.
 *
 * JdbcClient나 JdbcTemplate을 빈으로 만들지 않는다. 그 타입의 빈이 하나라도 있으면 Spring Boot가 기본(MySQL)
 * JdbcClient를 만들지 않아, 다른 모든 코드가 PostgreSQL을 쓰게 된다. 검색 DB 접근은 {@link SearchStore} 안에서만 한다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = "app.search.enabled")
@EnableConfigurationProperties(SearchSettings.class)
class SearchConfig {

	@Bean(destroyMethod = "close")
	@ConfigurationProperties("app.search.datasource")
	HikariDataSource searchDataSource() {
		HikariDataSource dataSource = new HikariDataSource();
		dataSource.setPoolName("search");
		return dataSource;
	}

	/** 검색 DB의 스키마는 원본 DB와 따로 Flyway로 관리한다. */
	@Bean
	SearchStore searchStore(HikariDataSource searchDataSource) {
		Flyway.configure()
			.dataSource(searchDataSource)
			.locations("classpath:db/search")
			.load()
			.migrate();
		return new SearchStore(searchDataSource);
	}

	@Bean
	Embedder embedder(SearchSettings settings, JsonMapper json) {
		return settings.getEmbeddingProvider() == SearchSettings.EmbeddingProvider.CLOVA
				? new ClovaEmbedder(settings, json) : new HashEmbedder();
	}

}
