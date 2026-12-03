package com.commerce.common.security.exception;

import com.commerce.common.exception.ErrorCategory;
import com.commerce.common.exception.ErrorCode;

/**
 * security가 막은 호출의 인증/인가 실패 코드. 토큰이 없거나 만료·무효여서 막으면 UNAUTHORIZED,
 * 인증은 됐지만 권한이 부족하면 FORBIDDEN이다.
 *
 * 클래스가 security에 있는 것은 leaf를 지키기 위한 정의 위치일 뿐, 코드는 인증/인가 문제 공간에 속한다.
 */
public enum SecurityErrorCode implements ErrorCode {

	UNAUTHORIZED(ErrorCategory.UNAUTHORIZED, "UNAUTHORIZED", "인증이 필요합니다"),
	FORBIDDEN(ErrorCategory.FORBIDDEN, "FORBIDDEN", "권한이 없습니다");

	private final ErrorCategory category;
	private final String code;
	private final String message;

	SecurityErrorCode(ErrorCategory category, String code, String message) {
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
