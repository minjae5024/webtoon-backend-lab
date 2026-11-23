package com.study.serial.purchase;

import java.util.Map;

import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.CurrentMember;
import com.study.serial.common.web.ErrorCode;
import com.study.serial.purchase.PurchaseService.PurchaseResult;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PurchaseController {

	private final IdempotentPurchase purchases;

	private final JdbcClient jdbc;

	PurchaseController(IdempotentPurchase purchases, JdbcClient jdbc) {
		this.purchases = purchases;
		this.jdbc = jdbc;
	}

	@PostMapping("/episodes/{episodeId}/purchase")
	ResponseEntity<PurchaseResult> purchase(@CurrentMember long memberId, @PathVariable long episodeId,
			@RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
		IdempotentPurchase.Response response = this.purchases.purchase(memberId, episodeId, idempotencyKey);
		return ResponseEntity.status(response.status())
			.header("Idempotent-Replayed", String.valueOf(response.replayed()))
			.body(response.body());
	}

	/** 잔액은 원본에서 읽는다. 방금 한 구매가 바로 보여야 한다. */
	@GetMapping("/members/me/wallet")
	Map<String, Long> wallet(@CurrentMember long memberId) {
		long balance = this.jdbc.sql("SELECT balance FROM wallet WHERE member_id = ?")
			.param(memberId)
			.query(Long.class)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "지갑이 없다"));
		return Map.of("memberId", memberId, "balance", balance);
	}

}
