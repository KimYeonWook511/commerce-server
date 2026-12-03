package com.commerce.order.domain.exception;

import com.commerce.common.exception.ErrorCategory;
import com.commerce.common.exception.ErrorCode;

public enum OrderErrorCode implements ErrorCode {
	ORDER_ITEMS_EMPTY(ErrorCategory.INVALID, "ORDER-400-1", "주문 상품이 없습니다"),
	ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "ORDER-404", "주문을 찾을 수 없습니다"),
	ORDER_IDEMPOTENCY_IN_PROGRESS(ErrorCategory.CONFLICT, "ORDER-409-1", "주문 생성이 이미 처리 중입니다. 잠시 후 다시 시도해주세요."),
	ORDER_CANCEL_NOT_ALLOWED(ErrorCategory.CONFLICT, "ORDER-409-2", "주문을 취소할 수 없습니다"),
	// 같은 취소 요청이 겹쳤다. 서버 오류로 내보내면 회원이 진짜 장애와 구분하지 못하고, 돈은 돌아가는
	// 중인데 취소가 안 된 줄 알고 다시 요청한다.
	ORDER_CANCEL_IN_PROGRESS(ErrorCategory.CONFLICT, "ORDER-409-3",
		"같은 취소 요청이 이미 처리 중입니다. 잠시 후 다시 시도해 주세요."),
	ORDER_ALREADY_PAID(ErrorCategory.CONFLICT, "ORDER-409-6", "주문이 이미 결제 완료 상태입니다"),
	ORDER_CANCELED_FOR_PAYMENT(ErrorCategory.CONFLICT, "ORDER-409-7", "취소된 주문은 결제를 완료할 수 없습니다"),
	ORDER_INVALID_STATE_FOR_PAYMENT(ErrorCategory.CONFLICT, "ORDER-409-8", "현재 주문 상태에서는 결제를 완료할 수 없습니다"),
	// 요청 자체는 올바르고 그 사이 다른 요청이 먼저 취소했을 수 있다. 회원이 할 일이 "요청을 고쳐
	// 다시 보낸다"가 아니라 "현재 잔여를 다시 확인한다"라 잘못된 요청과 코드를 가른다.
	ORDER_CANCEL_QUANTITY_EXCEEDED(ErrorCategory.CONFLICT, "ORDER-409-9", "취소 수량이 잔여수량을 초과했습니다"),
	ORDER_REFUND_NOT_AVAILABLE(ErrorCategory.CONFLICT, "ORDER-409-5", "결제 확인 중인 주문은 지금 취소할 수 없습니다. 잠시 후 다시 시도해 주세요."),
	ORDER_REFUND_TARGET_NOT_FOUND(ErrorCategory.INTERNAL, "ORDER-500-1", "환불 대상 결제를 찾을 수 없습니다");

	private final ErrorCategory category;
	private final String code;
	private final String message;

	OrderErrorCode(ErrorCategory category, String code, String message) {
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
