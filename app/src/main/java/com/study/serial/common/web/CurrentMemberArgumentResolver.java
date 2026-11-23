package com.study.serial.common.web;

import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

class CurrentMemberArgumentResolver implements HandlerMethodArgumentResolver {

	static final String HEADER = "X-Member-Id";

	@Override
	public boolean supportsParameter(MethodParameter parameter) {
		return parameter.hasParameterAnnotation(CurrentMember.class)
				&& (parameter.getParameterType() == long.class || parameter.getParameterType() == Long.class);
	}

	@Override
	public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
			NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
		String value = webRequest.getHeader(HEADER);
		try {
			long memberId = Long.parseLong(value == null ? "" : value.trim());
			if (memberId > 0) {
				return memberId;
			}
		}
		catch (NumberFormatException ignored) {
			// 아래에서 같은 오류로 처리한다
		}
		throw new ApiException(ErrorCode.MEMBER_ID_REQUIRED);
	}

}
