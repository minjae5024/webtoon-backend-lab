package com.study.serial.purchase;

import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface WalletRepository extends JpaRepository<Wallet, Long> {

	/** SELECT ... FOR UPDATE. 트랜잭션이 끝날 때까지 다른 트랜잭션의 잠금 읽기와 쓰기를 막는다. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select w from Wallet w where w.memberId = :memberId")
	Optional<Wallet> findForUpdate(@Param("memberId") long memberId);

}
