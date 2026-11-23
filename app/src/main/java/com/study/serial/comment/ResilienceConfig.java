package com.study.serial.comment;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * LLM 호출 격리. 서킷 브레이커는 최근 10번 중 절반 이상이 실패하거나 2초보다 느리면 연다.
 * 열려 있는 동안은 호출하지 않고 바로 포기한다. 정해진 시간이 지나면 두 번만 시험해 보고 닫을지 정한다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ModerationSettings.class)
class ResilienceConfig {

	@Bean
	CircuitBreaker clovaCircuitBreaker(ModerationSettings settings, MeterRegistry meterRegistry) {
		CircuitBreakerConfig config = CircuitBreakerConfig.custom()
			.slidingWindowSize(10)
			.minimumNumberOfCalls(5)
			.failureRateThreshold(50)
			.slowCallDurationThreshold(java.time.Duration.ofSeconds(2))
			.slowCallRateThreshold(50)
			.waitDurationInOpenState(settings.getCircuitWait())
			.permittedNumberOfCallsInHalfOpenState(2)
			.automaticTransitionFromOpenToHalfOpenEnabled(true)
			.build();
		CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(config);
		TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(meterRegistry);
		return registry.circuitBreaker("clova");
	}

	/** 허가가 없으면 기다리지 않는다. 남은 댓글은 다음 실행에서 처리한다. */
	@Bean
	RateLimiter clovaRateLimiter(ModerationSettings settings, MeterRegistry meterRegistry) {
		RateLimiterConfig config = RateLimiterConfig.custom()
			.limitForPeriod(settings.getCallsPerMinute())
			.limitRefreshPeriod(java.time.Duration.ofMinutes(1))
			.timeoutDuration(java.time.Duration.ZERO)
			.build();
		RateLimiterRegistry registry = RateLimiterRegistry.of(config);
		TaggedRateLimiterMetrics.ofRateLimiterRegistry(registry).bindTo(meterRegistry);
		return registry.rateLimiter("clova");
	}

}
