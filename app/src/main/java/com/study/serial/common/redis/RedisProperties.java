package com.study.serial.common.redis;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Redis는 용도별로 인스턴스를 나눈다. 캐시용은 메모리가 차면 키를 지우는 정책을 쓰고 영속화하지 않는다.
 * (docs/design.md 6.2)
 */
@ConfigurationProperties("app.redis")
public record RedisProperties(Instance cache) {

	public record Instance(String host, int port, String password, Duration timeout) {

		public Instance {
			host = (host == null || host.isBlank()) ? "localhost" : host;
			port = port == 0 ? 6379 : port;
			timeout = timeout == null ? Duration.ofMillis(200) : timeout;
		}

	}

}
