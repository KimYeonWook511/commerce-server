package com.commerce.payment.domain.exception;

import com.commerce.common.exception.ErrorCategory;
import com.commerce.common.exception.ErrorCode;

public enum PaymentErrorCode implements ErrorCode {

	PAYMENT_CONCURRENTLY_MODIFIED(ErrorCategory.CONFLICT, "PAYMENT-409-10",
		"다른 처리가 먼저 결제 상태를 변경했습니다"),
	REFUND_CONCURRENTLY_MODIFIED(ErrorCategory.CONFLICT, "PAYMENT-409-11",
		"다른 처리가 먼저 환불 상태를 변경했습니다"),
	// 승인을 부른 뒤 결과가 정해지지 않은 결제가 그 주문에 있다. 회원이 할 일은 결과를 기다리는 것이다.
	PAYMENT_RESULT_PENDING(ErrorCategory.CONFLICT, "PAYMENT_RESULT_PENDING",
		"결제 결과 확인 중입니다. 잠시 후 주문 내역에서 확인해 주세요."),
	ORDER_ALREADY_PAID(ErrorCategory.CONFLICT, "ORDER_ALREADY_PAID", "이미 결제된 주문입니다"),
	ORDER_NOT_PAYABLE(ErrorCategory.CONFLICT, "ORDER_NOT_PAYABLE", "더 결제할 수 없는 주문입니다. 다시 주문해 주세요."),
	// 앞서 만든 결제를 그대로 돌려주면 다른 주문을 결제하려던 요청에 앞 주문의 결제창 값이 나가고,
	// 회원이 그 창에서 인증해 엉뚱한 주문이 결제된다.
	PAYMENT_IDEMPOTENCY_KEY_CONFLICT(ErrorCategory.CONFLICT, "PAYMENT_IDEMPOTENCY_KEY_CONFLICT",
		"같은 멱등키로 다른 주문의 결제 요청이 왔습니다"),
	// 새 결제 시작에 자리를 내준 시도로 승인이 돌아왔다. 그 시도로는 더 진행할 것이 없으므로 결제사를 부르지
	// 않고 회원에게 다시 시작하라고 알린다.
	PAYMENT_ATTEMPT_CLOSED(ErrorCategory.CONFLICT, "PAYMENT_ATTEMPT_CLOSED",
		"종결된 결제 시도입니다. 결제를 다시 시작해 주세요."),
	// 그 결제에 딸린 모든 환불의 합이 승인 금액을 넘는다. 상태로 예외를 두지 않으므로 결과를 모르는
	// 환불도 자동 처리가 멈춘 환불도 이 한도를 잡고 있다.
	REFUND_LIMIT_EXCEEDED(ErrorCategory.CONFLICT, "PAYMENT-409-20",
		"환불 가능 금액을 넘는 요청입니다"),
	// 승인 금액이 정해지지 않으면 얼마를 돌려줘야 하는지 알 수 없다.
	REFUND_APPROVED_AMOUNT_MISSING(ErrorCategory.CONFLICT, "PAYMENT-409-21",
		"승인 금액이 정해지지 않아 환불할 수 없습니다"),
	// 아직 서버가 진행하는 환불이다. 운영자 환불 대상이 되기 전에는 서버가 스스로 결제사에 보내고 확인한다.
	REFUND_NOT_RETRYABLE(ErrorCategory.CONFLICT, "REFUND_NOT_RETRYABLE", "운영자 환불할 수 없는 환불입니다"),

	// 남의 결제 번호여도 같은 답이다.
	PAYMENT_NOT_FOUND(ErrorCategory.NOT_FOUND, "PAYMENT_NOT_FOUND", "결제를 찾을 수 없습니다"),
	// 남의 주문이어도 같은 답이다. 다르게 답하면 그 주문 번호가 있다는 것이 드러난다.
	ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "ORDER_NOT_FOUND", "주문을 찾을 수 없습니다"),
	REFUND_NOT_FOUND(ErrorCategory.NOT_FOUND, "REFUND_NOT_FOUND", "환불을 찾을 수 없습니다"),

	PAYMENT_PG_NOT_SUPPORTED(ErrorCategory.INVALID, "PAYMENT_PG_NOT_SUPPORTED", "지원하지 않는 결제 방식입니다"),
	REFUND_AMOUNT_INVALID(ErrorCategory.INVALID, "PAYMENT-400-20", "환불 금액은 0보다 커야 합니다"),
	REFUND_IDEMPOTENCY_KEY_REQUIRED(ErrorCategory.INVALID, "PAYMENT-400-21", "환불 요청 멱등키가 필요합니다"),
	// 앞서 만든 환불을 그대로 돌려주면 요청한 환불이 실행되지 않았는데 성공 응답이 나간다.
	REFUND_IDEMPOTENCY_KEY_CONFLICT(ErrorCategory.INVALID, "PAYMENT-400-23",
		"같은 환불 멱등키로 내용이 다른 요청이 왔습니다"),

	// 결제사 실패가 이어져 결제사를 부르지 않았다. 결제는 그대로라 회원이 같은 승인을 다시 보낼 수 있다.
	PAYMENT_PG_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "PAYMENT_PG_UNAVAILABLE",
		"결제사와의 연결이 원활하지 않습니다. 잠시 후 다시 시도해 주세요"),

	// 서버 오류는 응답에서 INTERNAL_ERROR 하나로 보이고, 원인은 상수 이름으로 로그에서 가른다.
	PAYMENT_STATUS_TRANSITION_NOT_ALLOWED(ErrorCategory.INTERNAL, "INTERNAL_ERROR",
		"결제 상태 전이가 허용되지 않습니다"),
	PAYMENT_CLOSE_CODE_NOT_ALLOWED(ErrorCategory.INTERNAL, "INTERNAL_ERROR",
		"그 종결 상태의 종결 코드가 아닙니다"),
	// 넘겨받은 기존 환불이 이 결제의 것이 아니다. 조회를 잘못 좁혔다는 뜻이며, 그대로 두면 남의 환불이
	// 이번 요청의 결과로 돌아간다.
	REFUND_NOT_OWNED_BY_PAYMENT(ErrorCategory.INTERNAL, "INTERNAL_ERROR",
		"그 결제의 환불이 아닙니다");

	private final ErrorCategory category;
	private final String code;
	private final String message;

	PaymentErrorCode(ErrorCategory category, String code, String message) {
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
