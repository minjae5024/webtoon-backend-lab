package com.study.serial.common.web;

import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.TypeMismatchException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.util.DisconnectedClientHelper;

/**
 * 오류 응답은 RFC 9457 형식이다. 클라이언트가 분기할 수 있도록 code 필드를 더한다.
 */
@RestControllerAdvice
class ApiExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	@ExceptionHandler(ApiException.class)
	ResponseEntity<ProblemDetail> handle(ApiException e) {
		return problem(e.code(), e.getMessage());
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	ResponseEntity<ProblemDetail> handle(MethodArgumentNotValidException e) {
		String detail = e.getBindingResult()
			.getFieldErrors()
			.stream()
			.map(error -> error.getField() + ": " + error.getDefaultMessage())
			.collect(Collectors.joining(", "));
		return problem(ErrorCode.INVALID_REQUEST, detail);
	}

	@ExceptionHandler({ HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class })
	ResponseEntity<ProblemDetail> handleInvalidParameter(Exception e) {
		return problem(ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_REQUEST.defaultMessage());
	}

	/**
	 * 처리하지 못한 예외는 요청 식별자가 아직 MDC에 있는 여기서 로그로 남긴다. 그대로 던지면 필터를 빠져나간 뒤 Tomcat이
	 * 로그를 남기므로 식별자가 빠진다. Spring MVC의 표준 예외(404, 405, 415, 읽을 수 없는 본문 등)와 클라이언트가 끊은 연결은
	 * 다시 던져 기본 처리에 맡긴다.
	 */
	@ExceptionHandler(Exception.class)
	ResponseEntity<ProblemDetail> handleUnexpected(Exception e) throws Exception {
		if (e instanceof ErrorResponse || e instanceof HttpMessageNotReadableException
				|| e instanceof HttpMessageNotWritableException || e instanceof TypeMismatchException
				|| DisconnectedClientHelper.isClientDisconnectedException(e)) {
			throw e;
		}
		log.error("처리하지 못한 예외", e);
		return problem(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.defaultMessage());
	}

	static ResponseEntity<ProblemDetail> problem(ErrorCode code, String detail) {
		ProblemDetail body = ProblemDetail.forStatusAndDetail(code.status(), detail);
		body.setProperty("code", code.name());
		return ResponseEntity.status(code.status()).body(body);
	}

}
