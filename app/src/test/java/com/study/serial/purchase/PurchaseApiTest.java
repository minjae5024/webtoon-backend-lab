package com.study.serial.purchase;

import java.time.LocalDateTime;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.test.web.servlet.assertj.MvcTestResult;

import static org.assertj.core.api.Assertions.assertThat;

class PurchaseApiTest extends IntegrationTest {

	@BeforeEach
	void setUp() {
		this.fixtures.fridaySeries();
		this.fixtures.member(7, 1000);
	}

	@Test
	@DisplayName("구매하면 잔액이 줄고 구매·거래 내역이 남으며, 바로 본문을 볼 수 있다")
	void purchasesPaidEpisode() {
		assertThat(purchase(2, "key-1")).hasStatus(201)
			.bodyJson()
			.isLenientlyEqualTo("""
					{"episodeId": 2, "price": 300, "balance": 700}
					""");

		assertThat(this.fixtures.balance(7)).isEqualTo(700);
		assertThat(this.fixtures.ledgerTotal(7)).isEqualTo(700);
		assertThat(this.mvc.get().uri("/episodes/2").header("X-Member-Id", "7")).hasStatusOk();
		assertThat(this.mvc.get().uri("/members/me/wallet").header("X-Member-Id", "7")).bodyJson()
			.extractingPath("$.balance")
			.isEqualTo(700);
	}

	@Test
	@DisplayName("같은 키로 다시 보내면 처음 응답을 그대로 돌려주고 한 번만 차감한다")
	void replaysSameKey() throws Exception {
		String first = purchase(2, "key-1").getResponse().getContentAsString();

		MvcTestResult again = purchase(2, "key-1");

		assertThat(again).hasStatus(201).hasHeader("Idempotent-Replayed", "true");
		assertThat(again.getResponse().getContentAsString()).isEqualTo(first);
		assertThat(this.fixtures.purchases(7)).isEqualTo(1);
		assertThat(this.fixtures.balance(7)).isEqualTo(700);
	}

	@Test
	@DisplayName("같은 키로 다른 회차를 사려 하면 422다")
	void rejectsKeyReuseForDifferentRequest() {
		purchase(2, "key-1");

		assertThat(purchase(3, "key-1")).hasStatus(422).bodyJson().extractingPath("$.code")
			.isEqualTo("IDEMPOTENCY_KEY_REUSED");
	}

	@Test
	@DisplayName("같은 키의 요청을 처리하는 중이면 409이고, 처리하던 요청이 오래 버려졌으면 이어받아 처리한다")
	void handlesInProgressKey() {
		String hash = IdempotentPurchase.requestHash(2);
		insertInProgress("key-1", hash, LocalDateTime.of(2026, 11, 27, 11, 59, 50));
		assertThat(purchase(2, "key-1")).hasStatus(409).bodyJson().extractingPath("$.code")
			.isEqualTo("REQUEST_IN_PROGRESS");

		insertInProgress("key-2", hash, LocalDateTime.of(2026, 11, 27, 11, 50, 0));
		assertThat(purchase(2, "key-2")).hasStatus(201);
	}

	@Test
	@DisplayName("실패한 구매는 기록하지 않는다. 잔액을 채운 뒤 같은 키로 다시 시도할 수 있다")
	void failedPurchaseCanBeRetriedWithSameKey() {
		this.jdbc.sql("UPDATE wallet SET balance = 100 WHERE member_id = 7").update();
		assertThat(purchase(2, "key-1")).hasStatus(402).bodyJson().extractingPath("$.code")
			.isEqualTo("INSUFFICIENT_BALANCE");

		this.jdbc.sql("UPDATE wallet SET balance = 1000 WHERE member_id = 7").update();
		assertThat(purchase(2, "key-1")).hasStatus(201);
	}

	@Test
	@DisplayName("요청 검증: 키 없음, 회원 없음, 무료 회차, 공개 전 회차, 이미 산 회차")
	void validates() {
		assertThat(this.mvc.post().uri("/episodes/2/purchase").header("X-Member-Id", "7")).hasStatus(400)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
		assertThat(this.mvc.post().uri("/episodes/2/purchase").header("Idempotency-Key", "k")).hasStatus(401);
		assertThat(purchase(2, "공백 있는 키")).hasStatus(400);
		assertThat(purchase(1, "key-free")).hasStatus(400).bodyJson().extractingPath("$.code")
			.isEqualTo("FREE_EPISODE");
		assertThat(purchase(3, "key-future")).hasStatus(404);

		purchase(2, "key-1");
		assertThat(purchase(2, "key-2")).hasStatus(409).bodyJson().extractingPath("$.code")
			.isEqualTo("ALREADY_PURCHASED");
	}

	private MvcTestResult purchase(long episodeId, String key) {
		return this.mvc.post()
			.uri("/episodes/{id}/purchase", episodeId)
			.header("X-Member-Id", "7")
			.header("Idempotency-Key", key)
			.exchange();
	}

	private void insertInProgress(String key, String hash, LocalDateTime createdAt) {
		this.jdbc.sql("""
				INSERT INTO idempotency_record (member_id, idempotency_key, request_hash, status, created_at)
				VALUES (7, ?, ?, 'IN_PROGRESS', ?)
				""").params(key, hash, createdAt).update();
	}

}
