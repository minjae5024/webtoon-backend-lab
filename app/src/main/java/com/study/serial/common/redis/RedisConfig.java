package com.study.serial.common.redis;

import io.lettuce.core.ClientOptions;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RedisProperties.class)
public class RedisConfig {

	@Bean
	@Primary
	LettuceConnectionFactory cacheRedisConnectionFactory(RedisProperties properties) {
		return connectionFactory(properties.cache());
	}

	@Bean
	@Primary
	StringRedisTemplate cacheRedis(@Qualifier("cacheRedisConnectionFactory") RedisConnectionFactory factory) {
		return new StringRedisTemplate(factory);
	}

	@Bean
	LettuceConnectionFactory counterRedisConnectionFactory(RedisProperties properties) {
		return connectionFactory(properties.counter());
	}

	@Bean
	StringRedisTemplate counterRedis(@Qualifier("counterRedisConnectionFactory") RedisConnectionFactory factory) {
		return new StringRedisTemplate(factory);
	}

	/**
	 * 명령 시간 제한을 짧게 두고, 연결이 끊긴 동안의 명령은 쌓아 두지 않고 바로 실패시킨다.
	 * Redis가 멈췄을 때 요청이 Redis를 기다리느라 묶이지 않고 곧바로 DB로 넘어가게 하기 위해서다.
	 */
	public static LettuceConnectionFactory connectionFactory(RedisProperties.Instance instance) {
		RedisStandaloneConfiguration server = new RedisStandaloneConfiguration(instance.host(), instance.port());
		server.setDatabase(instance.database());
		if (instance.password() != null && !instance.password().isBlank()) {
			server.setPassword(instance.password());
		}
		LettuceClientConfiguration client = LettuceClientConfiguration.builder()
			.commandTimeout(instance.timeout())
			.clientOptions(ClientOptions.builder()
				.disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
				.build())
			.build();
		return new LettuceConnectionFactory(server, client);
	}

}
