package com.commerce.cart.domain.exception;

import com.commerce.common.exception.ErrorCategory;
import com.commerce.common.exception.ErrorCode;

public enum CartErrorCode implements ErrorCode {
	CART_QUANTITY_OUT_OF_RANGE(ErrorCategory.INVALID, "CART_QUANTITY_OUT_OF_RANGE", "장바구니 수량은 1개부터 99개까지입니다"),
	CART_PRODUCT_NOT_FOR_SALE(ErrorCategory.CONFLICT, "CART_PRODUCT_NOT_FOR_SALE", "판매하지 않는 상품입니다"),
	CART_PRODUCT_SOLD_OUT(ErrorCategory.CONFLICT, "CART_PRODUCT_SOLD_OUT", "품절된 상품입니다"),
	CART_FULL(ErrorCategory.CONFLICT, "CART_FULL", "장바구니에는 상품을 20개까지 담을 수 있습니다"),
	CART_ITEM_NOT_FOUND(ErrorCategory.NOT_FOUND, "CART_ITEM_NOT_FOUND", "장바구니에 없는 상품입니다"),
	// 담기·수량 변경·삭제를 다시 처리할 때마다 겹친 요청에 졌다.
	CART_CONTENTION_EXHAUSTED(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "장바구니 변경 경합에 모두 졌습니다");

	private final ErrorCategory category;
	private final String code;
	private final String message;

	CartErrorCode(ErrorCategory category, String code, String message) {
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
