package com.study.serial.common.web;

import org.springframework.http.HttpStatus;

public enum ErrorCode {

	INVALID_REQUEST(HttpStatus.BAD_REQUEST, "요청 값이 올바르지 않다"),
	MEMBER_ID_REQUIRED(HttpStatus.UNAUTHORIZED, "X-Member-Id 헤더에 회원 번호가 필요하다"),
	PURCHASE_REQUIRED(HttpStatus.PAYMENT_REQUIRED, "구매가 필요한 회차다"),
	NOT_FOUND(HttpStatus.NOT_FOUND, "대상을 찾을 수 없다"),
	CONFLICT(HttpStatus.CONFLICT, "현재 상태와 충돌한다");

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
