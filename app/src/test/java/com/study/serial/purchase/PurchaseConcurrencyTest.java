package com.study.serial.purchase;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.study.serial.common.web.ApiException;
import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 같은 순간에 들어온 구매를 방식별로 확인한다. (docs/design.md 6.3)
 *
 * - 같은 회원이 서로 다른 회차를 동시에 산다: 지갑 하나에 차감이 몰린다. 갱신 누락이 생기는지 본다.
 * - 같은 회원이 같은 회차를 동시에 산다: 연속 클릭. 한 번만 사져야 한다.
 */
class PurchaseConcurrencyTest extends IntegrationTest {

	static final int THREADS = 10;

	@Autowired
	PurchaseService purchases;

	@Autowired
	IdempotentPurchase idempotentPurchase;

	@BeforeEach
	void setUp() {
		this.fixtures.paidEpisodes(THREADS);
		this.fixtures.member(7, 300L * THREADS);
		this.purchaseSettings.setMaxAttempts(30);
	}

	@ParameterizedTest
	@EnumSource(value = WalletLock.class, names = { "PESSIMISTIC", "OPTIMISTIC", "CONDITIONAL" })
	@DisplayName("동시성 제어가 있으면 지갑 하나에 몰린 차감이 모두 반영되고 잔액과 거래 내역 합계가 같다")
	void controlledLocksKeepBalanceConsistent(WalletLock lock) throws Exception {
		this.purchaseSettings.setLock(lock);

		Map<String, Long> outcomes = concurrently(i -> buy(7, 101 + i));

		assertThat(outcomes).containsEntry("success", (long) THREADS);
		assertThat(this.fixtures.purchases(7)).isEqualTo(THREADS);
		assertThat(this.fixtures.balance(7)).isZero();
		assertThat(this.fixtures.ledgerTotal(7)).isEqualTo(this.fixtures.balance(7));
	}

	@Test
	@DisplayName("동시성 제어가 없으면 차감이 서로를 덮어써 잔액이 실제 구매보다 많이 남는다 (기준선)")
	void noLockLosesUpdates() throws Exception {
		this.purchaseSettings.setLock(WalletLock.NONE);
		this.purchaseSettings.setRaceWindow(Duration.ofMillis(100));

		Map<String, Long> outcomes = concurrently(i -> buy(7, 101 + i));

		assertThat(outcomes).containsEntry("success", (long) THREADS);
		assertThat(this.fixtures.purchases(7)).isEqualTo(THREADS);
		assertThat(this.fixtures.balance(7)).isGreaterThan(0);
		assertThat(this.fixtures.ledgerTotal(7)).isNotEqualTo(this.fixtures.balance(7));
	}

	@ParameterizedTest
	@EnumSource(WalletLock.class)
	@DisplayName("같은 회차를 다른 키로 동시에 사면 어느 방식이든 하나만 성공하고 한 번만 차감한다")
	void sameEpisodeIsPurchasedOnce(WalletLock lock) throws Exception {
		this.purchaseSettings.setLock(lock);

		Map<String, Long> outcomes = concurrently(i -> buy(7, 101));

		assertThat(outcomes).containsEntry("success", 1L);
		assertThat(outcomes.get("ALREADY_PURCHASED")).isEqualTo(THREADS - 1L);
		assertThat(this.fixtures.purchases(7)).isEqualTo(1);
		assertThat(this.fixtures.balance(7)).isEqualTo(300L * THREADS - 300);
		assertThat(this.fixtures.ledgerTotal(7)).isEqualTo(this.fixtures.balance(7));
	}

	@Test
	@DisplayName("같은 키로 동시에 보내면 하나만 처리하고 나머지는 처리 중이거나 처음 응답을 받는다")
	void sameKeyIsProcessedOnce() throws Exception {
		Map<String, Long> outcomes = concurrently(i -> {
			try {
				IdempotentPurchase.Response response = this.idempotentPurchase.purchase(7, 101, "double-click");
				return response.replayed() ? "replayed" : "success";
			}
			catch (ApiException e) {
				return e.code().name();
			}
		});

		assertThat(outcomes).containsEntry("success", 1L);
		assertThat(outcomes.keySet()).isSubsetOf("success", "replayed", "REQUEST_IN_PROGRESS");
		assertThat(this.fixtures.purchases(7)).isEqualTo(1);
	}

	private String buy(long memberId, long episodeId) {
		try {
			this.purchases.purchase(memberId, episodeId, result -> {
			});
			return "success";
		}
		catch (ApiException e) {
			return e.code().name();
		}
	}

	/** 스레드 THREADS개가 한꺼번에 시작해 task(i)를 실행하고, 결과별 개수를 돌려준다. */
	private Map<String, Long> concurrently(Function<Integer, String> task) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(THREADS);
		try {
			List<Future<String>> futures = new ArrayList<>();
			for (int i = 0; i < THREADS; i++) {
				int index = i;
				futures.add(pool.submit(() -> {
					start.await();
					return task.apply(index);
				}));
			}
			start.countDown();
			List<String> results = new ArrayList<>();
			for (Future<String> future : futures) {
				results.add(future.get());
			}
			return results.stream().collect(Collectors.groupingBy(r -> r, Collectors.counting()));
		}
		finally {
			pool.shutdownNow();
		}
	}

}
