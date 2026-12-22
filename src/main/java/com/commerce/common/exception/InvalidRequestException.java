package com.commerce.common.exception;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 요청 값이 틀린 필드마다 사유를 담아 거부한다. 응답의 {@code data}에 필드 이름과 사유의 표가 실린다.
 */
public class InvalidRequestException extends CustomException {

	private final Map<String, String> errors;

	public InvalidRequestException(Map<String, String> errors) {
		super(CommonErrorCode.INVALID_REQUEST);
		this.errors = Collections.unmodifiableMap(new LinkedHashMap<>(errors));
	}

	public Map<String, String> getErrors() {
		return errors;
	}
}
