package com.commerce.common.exception;

public enum CommonErrorCode implements ErrorCode {
	INVALID_REQUEST(ErrorCategory.INVALID, "INVALID_REQUEST", "요청 값이 올바르지 않습니다"),
	// 서버 오류는 응답에서 모두 INTERNAL_ERROR 하나로 보이고, 원인은 상수 이름으로 로그에서 가른다.
	INTERNAL_ERROR(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "예상치 못한 오류가 발생했습니다"),
	DATA_INTEGRITY_VIOLATION(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "예상치 못한 오류가 발생했습니다"),
	DATA_ACCESS_ERROR(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "예상치 못한 오류가 발생했습니다"),
	// 락 경합이 쌓이는지가 재고 복구를 주문 취소 트랜잭션 밖으로 뺄지 판단하는 근거라, 다른 DB 오류와 섞이지 않게 둔다.
	LOCK_ACQUISITION_FAILED(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "예상치 못한 오류가 발생했습니다"),
	OPTIMISTIC_LOCK_CONFLICT(ErrorCategory.CONFLICT, "COMMON-409-1", "동시 요청으로 인한 충돌이 발생했습니다");

	private final ErrorCategory category;
	private final String code;
	private final String message;

	CommonErrorCode(ErrorCategory category, String code, String message) {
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
