package com.commerce.payment.domain;

/**
 * 결제가 왜 종결됐나. 상태가 종결의 종류를 말하고 이 값이 왜를 말한다.
 *
 * <p>값 집합이 종결 상태를 결정한다 — 값이 채워졌다는 것은 세 종착 중 하나라는 뜻이고, 어느 것인지는
 * 그 값이 어느 집합에 드는지가 가른다. 그래서 종결 코드만 봐도 어느 종착인지 안다.
 *
 * <p>이름이 {@code fail}이 아니라 {@code close}인 것은 만료와 반려가 실패가 아닌데도 이 값이 붙기
 * 때문이다. 이름이 실패를 가리키면 "실패 건 조회"를 이 값이 있는지로 짜는 사람이 나오고, 자리를 내준
 * 건까지 실패로 집계된다.
 */
public enum PaymentCloseCode {

	/** 결제사가 그 답만으로 승인되지 않았다는 것이 분명한 거절을 줬거나, 다시 확인이 더는 승인될 수 없다고 답했다 */
	PG_DECLINED(PaymentStatus.FAILED),
	/** 결제창 금액이 주문 금액과 달라 승인을 보내지 않았다 */
	WINDOW_AMOUNT_MISMATCH(PaymentStatus.FAILED),
	/** 이 시도로 보낸 결제 키가 다른 결제 번호의 것이다. 이유 없는 거절 뒤 다시 확인한 번호·금액이 다른 경우도 여기다 */
	PAYMENT_KEY_MISMATCH(PaymentStatus.FAILED),
	/** 승인 요청 시각부터 10분이 지난 뒤 다시 확인에서 그런 결제가 없다는 답을 받았다 */
	PG_PAYMENT_NOT_FOUND(PaymentStatus.FAILED),

	/** 승인 금액이 주문 금액과 다르다 */
	AMOUNT_MISMATCH(PaymentStatus.REJECTED),
	/** 결제수단이 카드나 간편결제가 아니다 */
	METHOD_NOT_ALLOWED(PaymentStatus.REJECTED),
	/** 승인이 드러났을 때 시도가 결제 대기·실패·중단이었다 */
	ATTEMPT_NOT_PENDING(PaymentStatus.REJECTED),
	/** 주문이 결제 전이 아니다 */
	ORDER_NOT_INIT(PaymentStatus.REJECTED),

	/** 새 결제 요청이 자리를 뺏었다 */
	SUPERSEDED(PaymentStatus.EXPIRED),
	/** 승인을 부르기 전에 주문이 만료되어 함께 닫혔다 */
	ORDER_EXPIRED(PaymentStatus.EXPIRED),
	/** 승인을 부르기 전에 회원이 주문을 포기해 함께 닫혔다 */
	ORDER_ABANDONED(PaymentStatus.EXPIRED);

	private final PaymentStatus closedStatus;

	PaymentCloseCode(PaymentStatus closedStatus) {
		this.closedStatus = closedStatus;
	}

	public PaymentStatus closedStatus() {
		return closedStatus;
	}
}
