package com.study.serial.common.web;

import java.util.stream.Collectors;

import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 오류 응답은 RFC 9457 형식이다. 클라이언트가 분기할 수 있도록 code 필드를 더한다.
 */
@RestControllerAdvice
class ApiExceptionHandler {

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

	static ResponseEntity<ProblemDetail> problem(ErrorCode code, String detail) {
		ProblemDetail body = ProblemDetail.forStatusAndDetail(code.status(), detail);
		body.setProperty("code", code.name());
		return ResponseEntity.status(code.status()).body(body);
	}

}
