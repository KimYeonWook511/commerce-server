package com.commerce.payment.domain.policy;

/** 새 결제 시작을 받았을 때의 판정 */
public enum PaymentStartDecision {

	/** 주문이 이미 결제됐다 */
	ALREADY_PAID,
	/** 그 주문에 결과를 확인 중인 시도가 있다 */
	RESULT_PENDING,
	/** 주문을 더는 결제할 수 없다 */
	NOT_PAYABLE,
	/** 앞 결제 대기를 끝내고 새 시도를 만든다 */
	NEW_ATTEMPT
}
