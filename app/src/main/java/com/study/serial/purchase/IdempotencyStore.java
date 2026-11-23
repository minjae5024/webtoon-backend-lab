package com.study.serial.purchase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 멱등키 기록. (member_id, idempotency_key)가 기본 키다.
 *
 * 1. 구매 전에 IN_PROGRESS로 먼저 넣고 바로 확정한다. 같은 키가 동시에 오면 둘째는 기본 키 중복으로 실패한다.
 * 2. 구매 트랜잭션 안에서 COMPLETED와 응답을 기록한다. 구매와 기록은 함께 확정되거나 함께 취소된다.
 * 3. 구매가 실패하면 기록을 지워, 클라이언트가 같은 키로 다시 시도할 수 있게 한다.
 */
@Component
class IdempotencyStore {

	enum Outcome {

		NEW, REPLAY, IN_PROGRESS, MISMATCH

	}

	record Claim(Outcome outcome, int responseCode, String responseBody) {

		static Claim of(Outcome outcome) {
			return new Claim(outcome, 0, null);
		}

	}

	record Row(String requestHash, String status, Integer responseCode, String responseBody,
			LocalDateTime createdAt) {
	}

	private final JdbcClient jdbc;

	private final Clock clock;

	private final PurchaseSettings settings;

	IdempotencyStore(JdbcClient jdbc, Clock clock, PurchaseSettings settings) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.settings = settings;
	}

	/** 트랜잭션 밖에서 부른다. 넣는 즉시 확정되어 같은 키의 다른 요청에 보여야 한다. */
	Claim claim(long memberId, String key, String requestHash) {
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				this.jdbc.sql("""
						INSERT INTO idempotency_record (member_id, idempotency_key, request_hash, status, created_at)
						VALUES (?, ?, ?, 'IN_PROGRESS', ?)
						""").params(memberId, key, requestHash, now()).update();
				return Claim.of(Outcome.NEW);
			}
			catch (DuplicateKeyException e) {
				Row row = find(memberId, key);
				if (row == null) {
					continue; // 그 사이 지워졌다. 다시 넣어 본다.
				}
				if (!row.requestHash().equals(requestHash)) {
					return Claim.of(Outcome.MISMATCH);
				}
				if ("COMPLETED".equals(row.status())) {
					return new Claim(Outcome.REPLAY, row.responseCode(), row.responseBody());
				}
				if (!abandoned(row) || !takeOver(memberId, key, row)) {
					return Claim.of(Outcome.IN_PROGRESS);
				}
			}
		}
		return Claim.of(Outcome.IN_PROGRESS);
	}

	/** 구매 트랜잭션 안에서 부른다. 그 사이 다른 요청이 키를 가져갔으면 구매를 취소시킨다. */
	@Transactional(propagation = Propagation.MANDATORY)
	boolean complete(long memberId, String key, int responseCode, String responseBody) {
		return this.jdbc.sql("""
				UPDATE idempotency_record SET status = 'COMPLETED', response_code = ?, response_body = ?
				WHERE member_id = ? AND idempotency_key = ? AND status = 'IN_PROGRESS'
				""").params(responseCode, responseBody, memberId, key).update() == 1;
	}

	void release(long memberId, String key) {
		this.jdbc.sql("""
				DELETE FROM idempotency_record WHERE member_id = ? AND idempotency_key = ? AND status = 'IN_PROGRESS'
				""").params(memberId, key).update();
	}

	private Row find(long memberId, String key) {
		return this.jdbc.sql("""
				SELECT request_hash, status, response_code, response_body, created_at
				FROM idempotency_record WHERE member_id = ? AND idempotency_key = ?
				""")
			.params(memberId, key)
			.query((rs, i) -> new Row(rs.getString("request_hash"), rs.getString("status"),
					(Integer) rs.getObject("response_code", Integer.class), rs.getString("response_body"),
					rs.getTimestamp("created_at").toLocalDateTime()))
			.optional()
			.orElse(null);
	}

	private boolean abandoned(Row row) {
		return row.createdAt().plus(this.settings.getInProgressTimeout()).isBefore(now());
	}

	/** 처리하던 요청이 죽어 남은 기록을 지운다. 그 사이 다른 요청이 먼저 가져갔으면 지우지 않는다. */
	private boolean takeOver(long memberId, String key, Row row) {
		return this.jdbc.sql("""
				DELETE FROM idempotency_record
				WHERE member_id = ? AND idempotency_key = ? AND status = 'IN_PROGRESS' AND created_at = ?
				""").params(memberId, key, row.createdAt()).update() == 1;
	}

	private LocalDateTime now() {
		return LocalDateTime.now(this.clock.withZone(ZoneOffset.UTC));
	}

}
