package com.commerce.order.domain.exception;

import com.commerce.common.exception.ErrorCategory;
import com.commerce.common.exception.ErrorCode;

public enum OrderErrorCode implements ErrorCode {
	// 주문에 묶인 주문 멱등 키에 다른 상품·수량·본 금액·주문 경로가 실려 왔다. 앞 주문을 돌려주면 요청한
	// 주문이 만들어지지 않았는데 성공 응답이 나간다.
	ORDER_IDEMPOTENCY_KEY_CONFLICT(ErrorCategory.CONFLICT, "ORDER_IDEMPOTENCY_KEY_CONFLICT",
		"주문 멱등 키가 다른 주문에 쓰였습니다"),
	// 없거나 삭제됐거나 판매 중지인 상품. 셋을 가르지 않는다.
	ORDER_PRODUCT_NOT_ORDERABLE(ErrorCategory.CONFLICT, "ORDER_PRODUCT_NOT_ORDERABLE", "살 수 없는 상품이 있습니다"),
	// 품절 상태이거나 재고가 주문 수량보다 적거나 재고 정보가 없는 상품.
	ORDER_OUT_OF_STOCK(ErrorCategory.CONFLICT, "ORDER_OUT_OF_STOCK", "주문 수량만큼 살 수 없는 상품이 있습니다"),
	ORDER_AMOUNT_CHANGED(ErrorCategory.CONFLICT, "ORDER_AMOUNT_CHANGED", "주문 금액이 바뀌었습니다"),
	// 주문 금액이 int라 담을 수 없는 합계다. 계약은 이 주문도 만든다고 정하지만 금액 타입을 넓히기 전까지 서버 오류로 끝낸다.
	ORDER_AMOUNT_OVERFLOW(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "주문 금액이 처리할 수 있는 범위를 넘었습니다"),
	// 남의 주문이어도 같은 답이다. 다르게 답하면 그 주문 번호가 있다는 것이 드러난다.
	ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "ORDER_NOT_FOUND", "주문을 찾을 수 없습니다"),
	// 그 회원에게 만료 시점 전이거나 확인 중인 결제가 있는 결제 전 주문이 있다.
	ORDER_IN_PROGRESS(ErrorCategory.CONFLICT, "ORDER_IN_PROGRESS", "진행 중인 주문이 있습니다"),
	// 주문 행의 버전 충돌. 부르는 흐름이 잡아 처음부터 다시 판정한다.
	ORDER_CONCURRENTLY_MODIFIED(ErrorCategory.CONFLICT, "ORDER-409-9", "주문이 다른 요청으로 바뀌었습니다"),
	// 주문 생성을 다시 판정할 때마다 경합에 졌다.
	ORDER_CREATE_CONTENTION_EXHAUSTED(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "주문 생성 경합에 모두 졌습니다"),
	// 포기하려는 주문이 결제 완료다. 결제 완료 뒤의 상태(접수·처리 완료)도 같다.
	ABANDON_ORDER_ALREADY_PAID(ErrorCategory.CONFLICT, "ORDER_ALREADY_PAID", "이미 결제된 주문입니다"),
	// 포기하려는 주문에 승인을 부른 뒤 결과가 정해지지 않은 결제가 있다. 회원이 할 일은 결과를 기다리는 것이다.
	ABANDON_PAYMENT_RESULT_PENDING(ErrorCategory.CONFLICT, "PAYMENT_RESULT_PENDING",
		"결제 결과 확인 중입니다. 잠시 후 주문 내역에서 확인해 주세요."),
	// 포기를 다시 판정할 때마다 경합에 졌다.
	ABANDON_CONTENTION_EXHAUSTED(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "기존 주문 포기 경합에 모두 졌습니다"),
	ORDER_CANCEL_NOT_ALLOWED(ErrorCategory.CONFLICT, "ORDER-409-2", "주문을 취소할 수 없습니다"),
	// 결제 완료가 아닌 주문의 회원 취소. 이미 모두 취소됐거나 결제 전이다.
	ORDER_NOT_CANCELLABLE(ErrorCategory.CONFLICT, "ORDER_NOT_CANCELLABLE", "이미 취소됐거나 취소할 수 없는 주문입니다"),
	// 취소 멱등 키가 이미 다른 주문이나 다른 품목·수량의 환불에 묶였다. 앞 결과를 돌려주면 요청한 취소가
	// 실행되지 않았는데 성공 응답이 나간다.
	CANCEL_IDEMPOTENCY_KEY_CONFLICT(ErrorCategory.CONFLICT, "CANCEL_IDEMPOTENCY_KEY_CONFLICT",
		"같은 취소 멱등키로 다른 취소 요청이 왔습니다"),
	CANCEL_ITEMS_INVALID(ErrorCategory.INVALID, "CANCEL_ITEMS_INVALID", "취소할 품목이 올바르지 않습니다"),
	ORDER_ALREADY_PAID(ErrorCategory.CONFLICT, "ORDER-409-6", "주문이 이미 결제 완료 상태입니다"),
	ORDER_CANCELED_FOR_PAYMENT(ErrorCategory.CONFLICT, "ORDER-409-7", "취소된 주문은 결제를 완료할 수 없습니다"),
	ORDER_INVALID_STATE_FOR_PAYMENT(ErrorCategory.CONFLICT, "ORDER-409-8", "현재 주문 상태에서는 결제를 완료할 수 없습니다"),
	// 요청 자체는 올바르고 그 사이 다른 요청이 먼저 취소했을 수 있다. 회원이 할 일이 "요청을 고쳐
	// 다시 보낸다"가 아니라 "현재 잔여를 다시 확인한다"라 잘못된 요청과 코드를 가른다.
	CANCEL_QUANTITY_EXCEEDED(ErrorCategory.CONFLICT, "CANCEL_QUANTITY_EXCEEDED", "취소 수량이 남은 수량을 넘었습니다"),
	// 결제 완료 주문에 승인 결과를 모르는 결제가 함께 걸렸다. 지금은 생기지 않는 조합이라 서버 오류로 답한다.
	ORDER_REFUND_NOT_AVAILABLE(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "환불 금액을 정할 수 없는 주문입니다"),
	ORDER_REFUND_TARGET_NOT_FOUND(ErrorCategory.INTERNAL, "INTERNAL_ERROR", "환불 대상 결제를 찾을 수 없습니다"),
	// 취소를 다시 판정할 때마다 경합에 졌다. 원인은 마지막에 진 경합으로 가른다.
	CANCEL_IDEMPOTENCY_KEY_CONTENTION_EXHAUSTED(ErrorCategory.INTERNAL, "INTERNAL_ERROR",
		"같은 취소 멱등 키의 환불 경합에 모두 졌습니다"),
	CANCEL_PAYMENT_CONTENTION_EXHAUSTED(ErrorCategory.INTERNAL, "INTERNAL_ERROR",
		"결제 행 경합에 모두 졌습니다");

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
