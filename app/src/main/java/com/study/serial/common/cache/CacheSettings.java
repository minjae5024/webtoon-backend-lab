package com.study.serial.common.cache;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 시작할 때 설정값으로 정하고, 테스트에서는 실행 중에 바꾼다.
 */
@ConfigurationProperties("app.cache")
public class CacheSettings {

	private volatile CacheStrategy strategy = CacheStrategy.PREWARM;

	/** 캐시 항목의 수명 */
	private volatile Duration ttl = Duration.ofSeconds(60);

	/** 락 보유 시간의 상한. 락을 잡은 인스턴스가 죽어도 이 시간이 지나면 풀린다. */
	private volatile Duration lockLease = Duration.ofSeconds(3);

	/** 락을 못 잡은 요청이 캐시가 채워지기를 기다리는 최대 시간. 넘으면 직접 DB를 읽는다. */
	private volatile Duration lockWait = Duration.ofSeconds(2);

	private volatile Duration lockPoll = Duration.ofMillis(25);

	/** 사전 적재: 공개까지 이만큼 남은 회차의 캐시를 채운다 */
	private volatile Duration prewarmLead = Duration.ofSeconds(60);

	/** 사전 적재: 한 번 돌 때 이만큼 앞까지 공개 예정 회차를 찾는다. 확인 간격(10초)이 밀려도 놓치지 않게 리드보다 길게 둔다 */
	private volatile Duration prewarmLookahead = Duration.ofMinutes(2);

	public CacheStrategy getStrategy() {
		return this.strategy;
	}

	public void setStrategy(CacheStrategy strategy) {
		this.strategy = strategy;
	}

	public Duration getTtl() {
		return this.ttl;
	}

	public void setTtl(Duration ttl) {
		this.ttl = ttl;
	}

	public Duration getLockLease() {
		return this.lockLease;
	}

	public void setLockLease(Duration lockLease) {
		this.lockLease = lockLease;
	}

	public Duration getLockWait() {
		return this.lockWait;
	}

	public void setLockWait(Duration lockWait) {
		this.lockWait = lockWait;
	}

	public Duration getPrewarmLead() {
		return this.prewarmLead;
	}

	public void setPrewarmLead(Duration prewarmLead) {
		this.prewarmLead = prewarmLead;
	}

	public Duration getPrewarmLookahead() {
		return this.prewarmLookahead;
	}

	public void setPrewarmLookahead(Duration prewarmLookahead) {
		this.prewarmLookahead = prewarmLookahead;
	}

	public Duration getLockPoll() {
		return this.lockPoll;
	}

	public void setLockPoll(Duration lockPoll) {
		this.lockPoll = lockPoll;
	}

}
