package com.commerce.stock.domain.exception;

import com.commerce.common.exception.ErrorCategory;
import com.commerce.common.exception.ErrorCode;

public enum StockErrorCode implements ErrorCode {
	STOCK_NOT_ENOUGH(ErrorCategory.CONFLICT, "STOCK_NOT_ENOUGH", "재고가 부족합니다"),
	STOCK_LIMIT_EXCEEDED(ErrorCategory.CONFLICT, "STOCK_LIMIT_EXCEEDED", "재고 상한을 넘습니다"),
	STOCK_IDEMPOTENCY_KEY_CONFLICT(ErrorCategory.CONFLICT, "STOCK_IDEMPOTENCY_KEY_CONFLICT",
		"재고 멱등 키가 다른 재고 변경에 쓰였습니다"),
	STOCK_CONTENTION_EXHAUSTED(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "재고 변경 경합에 모두 졌습니다"),
	// 상품을 등록할 때 재고 행을 함께 만들므로 정상 흐름에서는 나지 않는다.
	STOCK_NOT_FOUND(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "재고 정보를 찾을 수 없습니다"),
	OPTIMISTIC_LOCK_FAILED(ErrorCategory.CONFLICT, "STOCK-409-1", "재고 차감 재시도에 실패했습니다"),
	INVALID_DECREASE_QUANTITY(ErrorCategory.INVALID, "STOCK-400", "차감 수량이 올바르지 않습니다"),
	INVALID_INCREASE_QUANTITY(ErrorCategory.INVALID, "STOCK-400-1", "증가 수량이 올바르지 않습니다");

	private final ErrorCategory category;
	private final String code;
	private final String message;

	StockErrorCode(ErrorCategory category, String code, String message) {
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
