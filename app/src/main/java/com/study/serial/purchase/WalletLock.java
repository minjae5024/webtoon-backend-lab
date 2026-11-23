package com.study.serial.purchase;

/**
 * 지갑 잔액 차감의 동시성 제어 방식. 같은 배포본에서 설정만 바꿔 번갈아 측정한다. (docs/design.md 6.3)
 */
public enum WalletLock {

	/** 읽고 계산해서 쓴다. 동시 요청이 서로의 차감을 덮어써 갱신이 누락된다. 기준선. */
	NONE,

	/** SELECT ... FOR UPDATE로 지갑 행을 잠근다. 같은 회원의 구매는 한 줄로 선다. */
	PESSIMISTIC,

	/** version 컬럼으로 충돌을 감지하고 트랜잭션을 다시 시도한다. */
	OPTIMISTIC,

	/** UPDATE ... SET balance = balance - ? WHERE balance >= ? 한 문장으로 확인과 차감을 같이 한다. */
	CONDITIONAL

}
