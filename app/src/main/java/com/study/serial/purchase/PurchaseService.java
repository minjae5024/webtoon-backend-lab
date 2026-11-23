package com.study.serial.purchase;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 유료 회차 구매. 한 트랜잭션에서 잔액을 차감하고 구매와 거래 내역을 남긴다.
 *
 * 같은 회차의 중복 구매는 purchase의 유니크 제약이 마지막으로 막는다. 앞선 존재 확인은 빠른 실패를 위한 것이다.
 * 낙관적 락 충돌과 교착 상태는 트랜잭션 전체를 다시 시도한다.
 */
@Service
@EnableConfigurationProperties(PurchaseSettings.class)
public class PurchaseService {

	public record PurchaseResult(long purchaseId, long episodeId, int price, long balance) {
	}

	private final JdbcClient jdbc;

	private final WalletRepository wallets;

	private final TransactionTemplate tx;

	private final PurchaseSettings settings;

	private final Clock clock;

	private final MeterRegistry registry;

	PurchaseService(JdbcClient jdbc, WalletRepository wallets, TransactionTemplate tx,
			PurchaseSettings settings, Clock clock, MeterRegistry registry) {
		this.jdbc = jdbc;
		this.wallets = wallets;
		this.tx = tx;
		this.settings = settings;
		this.clock = clock;
		this.registry = registry;
	}

	/**
	 * @param withinTransaction 구매가 확정되기 직전, 같은 트랜잭션 안에서 실행한다. 멱등키 완료 기록에 쓴다.
	 */
	public PurchaseResult purchase(long memberId, long episodeId, Consumer<PurchaseResult> withinTransaction) {
		WalletLock lock = this.settings.getLock();
		Timer.Sample sample = Timer.start(this.registry);
		String result = "success";
		try {
			for (int attempt = 1;; attempt++) {
				try {
					return this.tx.execute(status -> purchaseOnce(lock, memberId, episodeId, withinTransaction));
				}
				catch (OptimisticLockingFailureException | PessimisticLockingFailureException e) {
					String reason = e instanceof OptimisticLockingFailureException ? "version_conflict" : "lock_failure";
					this.registry.counter("purchase.retry", "lock", lock.name(), "reason", reason).increment();
					if (attempt >= this.settings.getMaxAttempts()) {
						throw new ApiException(ErrorCode.WALLET_CONFLICT);
					}
					backoff(attempt);
				}
			}
		}
		catch (ApiException e) {
			result = e.code().name();
			throw e;
		}
		finally {
			sample.stop(this.registry.timer("purchase", "lock", lock.name(), "result", result));
		}
	}

	private PurchaseResult purchaseOnce(WalletLock lock, long memberId, long episodeId,
			Consumer<PurchaseResult> withinTransaction) {
		int price = paidPrice(episodeId);
		boolean purchased = this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM purchase WHERE member_id = ? AND episode_id = ?)")
			.params(memberId, episodeId)
			.query(Boolean.class)
			.single();
		if (purchased) {
			throw new ApiException(ErrorCode.ALREADY_PURCHASED);
		}

		long balance = switch (lock) {
			case NONE -> debitWithoutControl(memberId, price);
			case PESSIMISTIC -> debitEntity(memberId, price, this.wallets.findForUpdate(memberId).orElse(null));
			case OPTIMISTIC -> debitEntity(memberId, price, this.wallets.findById(memberId).orElse(null));
			case CONDITIONAL -> debitConditionally(memberId, price);
		};

		long purchaseId;
		try {
			KeyHolder key = new GeneratedKeyHolder();
			this.jdbc.sql("INSERT INTO purchase (member_id, episode_id, price) VALUES (?, ?, ?)")
				.params(memberId, episodeId, price)
				.update(key);
			purchaseId = key.getKey().longValue();
		}
		catch (DuplicateKeyException e) {
			// 존재 확인 뒤에 다른 요청이 먼저 샀다. 차감도 함께 취소된다.
			throw new ApiException(ErrorCode.ALREADY_PURCHASED);
		}
		this.jdbc.sql("INSERT INTO wallet_ledger (member_id, amount, reason, purchase_id) VALUES (?, ?, 'PURCHASE', ?)")
			.params(memberId, -price, purchaseId)
			.update();

		PurchaseResult result = new PurchaseResult(purchaseId, episodeId, price, balance);
		withinTransaction.accept(result);
		return result;
	}

	/** 공개된 유료 회차의 가격. 원본에서 읽는다. */
	private int paidPrice(long episodeId) {
		LocalDateTime now = LocalDateTime.now(this.clock.withZone(ZoneOffset.UTC));
		Integer price = this.jdbc.sql("SELECT price FROM episode WHERE id = ? AND publish_at <= ?")
			.params(episodeId, now)
			.query(Integer.class)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "회차가 없다"));
		if (price == 0) {
			throw new ApiException(ErrorCode.FREE_EPISODE);
		}
		return price;
	}

	/** 읽은 잔액으로 새 잔액을 계산해 덮어쓴다. 그 사이 다른 트랜잭션의 차감은 사라진다. */
	private long debitWithoutControl(long memberId, int price) {
		Long balance = this.jdbc.sql("SELECT balance FROM wallet WHERE member_id = ?")
			.param(memberId)
			.query(Long.class)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "지갑이 없다"));
		if (balance < price) {
			throw new ApiException(ErrorCode.INSUFFICIENT_BALANCE);
		}
		sleep(this.settings.getRaceWindow());
		this.jdbc.sql("UPDATE wallet SET balance = ? WHERE member_id = ?").params(balance - price, memberId).update();
		return balance - price;
	}

	/**
	 * PESSIMISTIC은 잠근 채로, OPTIMISTIC은 잠그지 않고 읽은 엔티티다. 바로 flush해 충돌을 여기서 드러낸다.
	 * 저장소의 flush를 쓰는 이유: EntityManager.flush는 JPA 예외를 그대로 던지지만, 저장소는 Spring의
	 * OptimisticLockingFailureException으로 바꿔 주어 위의 재시도 로직이 잡을 수 있다.
	 */
	private long debitEntity(long memberId, int price, Wallet wallet) {
		if (wallet == null) {
			throw new ApiException(ErrorCode.NOT_FOUND, "지갑이 없다");
		}
		if (!wallet.canPay(price)) {
			throw new ApiException(ErrorCode.INSUFFICIENT_BALANCE);
		}
		wallet.debit(price);
		this.wallets.flush();
		return wallet.getBalance();
	}

	/** 확인과 차감이 한 문장이다. 이 UPDATE가 지갑 행을 잠그므로 이어지는 SELECT는 방금 쓴 값을 읽는다. */
	private long debitConditionally(long memberId, int price) {
		int changed = this.jdbc.sql("""
				UPDATE wallet SET balance = balance - ?, version = version + 1
				WHERE member_id = ? AND balance >= ?
				""").params(price, memberId, price).update();
		if (changed == 0) {
			boolean exists = this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM wallet WHERE member_id = ?)")
				.param(memberId)
				.query(Boolean.class)
				.single();
			throw exists ? new ApiException(ErrorCode.INSUFFICIENT_BALANCE)
					: new ApiException(ErrorCode.NOT_FOUND, "지갑이 없다");
		}
		return this.jdbc.sql("SELECT balance FROM wallet WHERE member_id = ?").param(memberId).query(Long.class).single();
	}

	/** 같은 순간에 충돌한 요청들이 같은 순간에 다시 부딪히지 않게 대기 시간을 흩뜨린다. */
	private static void backoff(int attempt) {
		long max = Math.min(50, 5L << Math.min(attempt, 4));
		sleep(Duration.ofMillis(ThreadLocalRandom.current().nextLong(1, max + 1)));
	}

	private static void sleep(Duration duration) {
		if (duration.isZero()) {
			return;
		}
		try {
			Thread.sleep(duration);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

}
