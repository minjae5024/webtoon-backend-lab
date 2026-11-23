package com.study.serial.common.web;

import org.springframework.http.HttpStatus;

public enum ErrorCode {

	INVALID_REQUEST(HttpStatus.BAD_REQUEST, "요청 값이 올바르지 않다"),
	MEMBER_ID_REQUIRED(HttpStatus.UNAUTHORIZED, "X-Member-Id 헤더에 회원 번호가 필요하다"),
	PURCHASE_REQUIRED(HttpStatus.PAYMENT_REQUIRED, "구매가 필요한 회차다"),
	NOT_FOUND(HttpStatus.NOT_FOUND, "대상을 찾을 수 없다"),
	CONFLICT(HttpStatus.CONFLICT, "현재 상태와 충돌한다"),
	FREE_EPISODE(HttpStatus.BAD_REQUEST, "무료 회차는 구매하지 않는다"),
	INSUFFICIENT_BALANCE(HttpStatus.PAYMENT_REQUIRED, "잔액이 부족하다"),
	ALREADY_PURCHASED(HttpStatus.CONFLICT, "이미 구매한 회차다"),
	WALLET_CONFLICT(HttpStatus.CONFLICT, "동시에 들어온 다른 구매와 충돌했다. 다시 시도한다"),
	IDEMPOTENCY_KEY_REQUIRED(HttpStatus.BAD_REQUEST, "Idempotency-Key 헤더가 필요하다 (영문, 숫자, -, _ 64자 이내)"),
	IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_CONTENT, "같은 Idempotency-Key로 다른 요청을 보냈다"),
	REQUEST_IN_PROGRESS(HttpStatus.CONFLICT, "같은 Idempotency-Key의 요청을 처리하는 중이다"),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "요청을 처리하지 못했다. X-Request-Id로 로그를 찾는다");

	private final HttpStatus status;

	private final String defaultMessage;

	ErrorCode(HttpStatus status, String defaultMessage) {
		this.status = status;
		this.defaultMessage = defaultMessage;
	}

	public HttpStatus status() {
		return this.status;
	}

	public String defaultMessage() {
		return this.defaultMessage;
	}

}
