package com.commerce.payment.domain.policy;

import com.commerce.payment.domain.PaymentCloseCode;

/** 다시 확인한 답으로 정한 다음 할 일 */
public enum PgLookupAction {

	/** 이 시도의 승인이다. 시도 상태와 상관없이 승인 확정으로 넘긴다 */
	CONFIRM_APPROVAL(null),
	/** 다른 결제 번호의 승인이다. 그 번호의 시도를 승인 확정하고 이 시도를 실패로 끝내는 것을 함께 한다 */
	CONFIRM_OTHER_AND_FAIL(null),
	/** 이 결제 번호로 더는 승인될 수 없다 */
	FAIL_DECLINED(PaymentCloseCode.PG_DECLINED),
	/** 이 시도의 결제 키가 다른 결제 번호의 것이다 */
	FAIL_KEY_MISMATCH(PaymentCloseCode.PAYMENT_KEY_MISMATCH),
	/** 승인 요청 시각부터 10분이 지나도 그런 결제가 없다 */
	FAIL_NOT_FOUND(PaymentCloseCode.PG_PAYMENT_NOT_FOUND),
	/** 아무것도 하지 않는다. 확인 중이면 확인 중으로 둔다 */
	NONE(null);

	private final PaymentCloseCode closeCode;

	PgLookupAction(PaymentCloseCode closeCode) {
		this.closeCode = closeCode;
	}

	/** 이 시도를 실패로 끝낼 때의 종결 코드. 실패로 끝내는 할 일에만 있다 */
	public PaymentCloseCode closeCode() {
		return closeCode;
	}
}
