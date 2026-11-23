package com.study.serial.purchase;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

import com.study.serial.common.web.ApiException;
import com.study.serial.common.web.ErrorCode;
import com.study.serial.purchase.IdempotencyStore.Claim;
import com.study.serial.purchase.PurchaseService.PurchaseResult;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Component;

/**
 * 멱등키로 감싼 구매. 같은 키로 다시 오면 처음 응답을 그대로 돌려준다.
 * 실패한 구매는 기록하지 않는다. 잔액을 채운 뒤 같은 키로 다시 시도할 수 있다.
 */
@Component
class IdempotentPurchase {

	static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	record Response(int status, PurchaseResult body, boolean replayed) {
	}

	private final IdempotencyStore store;

	private final PurchaseService purchases;

	private final JsonMapper json;

	IdempotentPurchase(IdempotencyStore store, PurchaseService purchases, JsonMapper json) {
		this.store = store;
		this.purchases = purchases;
		this.json = json;
	}

	Response purchase(long memberId, long episodeId, String key) {
		if (key == null || !KEY.matcher(key).matches()) {
			throw new ApiException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED);
		}
		Claim claim = this.store.claim(memberId, key, requestHash(episodeId));
		switch (claim.outcome()) {
			case REPLAY -> {
				return new Response(claim.responseCode(),
						this.json.readValue(claim.responseBody(), PurchaseResult.class), true);
			}
			case IN_PROGRESS -> throw new ApiException(ErrorCode.REQUEST_IN_PROGRESS);
			case MISMATCH -> throw new ApiException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
			case NEW -> {
				// 아래에서 처리한다
			}
		}

		try {
			PurchaseResult result = this.purchases.purchase(memberId, episodeId, done -> {
				if (!this.store.complete(memberId, key, 201, this.json.writeValueAsString(done))) {
					throw new ApiException(ErrorCode.REQUEST_IN_PROGRESS);
				}
			});
			return new Response(201, result, false);
		}
		catch (RuntimeException e) {
			this.store.release(memberId, key);
			throw e;
		}
	}

	static String requestHash(long episodeId) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
				.digest(("POST /episodes/" + episodeId + "/purchase").getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
