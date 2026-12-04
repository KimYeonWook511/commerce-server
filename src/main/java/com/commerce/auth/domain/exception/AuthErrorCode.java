package com.commerce.auth.domain.exception;

import com.commerce.common.exception.ErrorCategory;
import com.commerce.common.exception.ErrorCode;

public enum AuthErrorCode implements ErrorCode {
	INVALID_CREDENTIALS(ErrorCategory.UNAUTHORIZED, "INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않습니다"),
	REFRESH_TOKEN_REJECTED(ErrorCategory.UNAUTHORIZED, "REFRESH_TOKEN_REJECTED", "로그인을 이어 갈 수 없습니다. 다시 로그인해 주세요"),
	LOGIN_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "LOGIN_UNAVAILABLE", "로그인을 일시적으로 처리할 수 없습니다"),
	MEMBER_CREATED_WITHOUT_LOGIN(ErrorCategory.INTERNAL, "MEMBER_CREATED_WITHOUT_LOGIN", "가입은 됐지만 로그인하지 못했습니다. 로그인해 주세요");

	private final ErrorCategory category;
	private final String code;
	private final String message;

	AuthErrorCode(ErrorCategory category, String code, String message) {
		this.category = category;
		this.code = code;
		this.message = message;
	}

	@Override
	public ErrorCategory getCategory() {
		return category;
	}

	@Override
	public String getCode() {
		return code;
	}

	@Override
	public String getMessage() {
		return message;
	}
}
