package com.study.serial.purchase;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.purchase")
public class PurchaseSettings {

	private volatile WalletLock lock = WalletLock.CONDITIONAL;

	/** 낙관적 락 충돌과 교착 상태를 합쳐 한 구매에 허용하는 최대 시도 횟수 */
	private volatile int maxAttempts = 10;

	/** 처리 중(IN_PROGRESS)으로 남은 멱등키를 버려진 것으로 보고 다시 처리하기까지의 시간 */
	private volatile Duration inProgressTimeout = Duration.ofSeconds(30);

	/**
	 * NONE 방식에서 잔액을 읽은 뒤 쓰기 전까지 기다리는 시간. 0이 기본이다.
	 * 갱신 누락을 테스트와 측정에서 확실히 재현하려고 경쟁 구간을 넓힐 때만 쓴다.
	 */
	private volatile Duration raceWindow = Duration.ZERO;

	public WalletLock getLock() {
		return this.lock;
	}

	public void setLock(WalletLock lock) {
		this.lock = lock;
	}

	public int getMaxAttempts() {
		return this.maxAttempts;
	}

	public void setMaxAttempts(int maxAttempts) {
		this.maxAttempts = maxAttempts;
	}

	public Duration getInProgressTimeout() {
		return this.inProgressTimeout;
	}

	public void setInProgressTimeout(Duration inProgressTimeout) {
		this.inProgressTimeout = inProgressTimeout;
	}

	public Duration getRaceWindow() {
		return this.raceWindow;
	}

	public void setRaceWindow(Duration raceWindow) {
		this.raceWindow = raceWindow;
	}

}
