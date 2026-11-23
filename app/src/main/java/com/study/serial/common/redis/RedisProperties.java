package com.study.serial.common.redis;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Redis는 용도별로 인스턴스를 나눈다. (docs/design.md 6.2)
 * 캐시용은 메모리가 차면 키를 지우고 영속화하지 않는다. 집계용은 아직 DB에 반영하지 않은 조회수를 들고 있어
 * 키를 지우지 않고 AOF로 남긴다. 한 인스턴스에 섞으면 캐시용 축출 정책이 조회수를 지울 수 있다.
 */
@ConfigurationProperties("app.redis")
public record RedisProperties(Instance cache, Instance counter) {

	public record Instance(String host, int port, String password, Duration timeout, int database) {

		// 생성자를 하나만 둔다. 생성자가 여럿이면 설정 바인딩이 어느 것을 쓸지 정하지 못해 값이 비어 버린다.
		public Instance {
			host = (host == null || host.isBlank()) ? "localhost" : host;
			port = port == 0 ? 6379 : port;
			timeout = timeout == null ? Duration.ofMillis(200) : timeout;
		}

	}

}
