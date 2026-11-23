package com.study.serial.purchase;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * 지갑. 낙관적·비관적 락 비교에 JPA를 쓴다.
 * 수정하면 Hibernate가 UPDATE wallet SET balance = ?, version = ? WHERE member_id = ? AND version = ? 를 보낸다.
 * 바뀐 행이 0이면 다른 트랜잭션이 먼저 고친 것이고, OptimisticLockException이 난다.
 */
@Entity
@Table(name = "wallet")
public class Wallet {

	@Id
	@Column(name = "member_id")
	private Long memberId;

	private long balance;

	@Version
	private long version;

	protected Wallet() {
	}

	public long getBalance() {
		return this.balance;
	}

	public long getVersion() {
		return this.version;
	}

	boolean canPay(long amount) {
		return this.balance >= amount;
	}

	void debit(long amount) {
		if (!canPay(amount)) {
			throw new IllegalStateException("잔액보다 큰 금액을 차감할 수 없다");
		}
		this.balance -= amount;
	}

}
