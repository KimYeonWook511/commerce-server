package com.commerce.payment.domain;

/** 테스트가 시도에 드러난 승인을 만드는 자리 */
public final class PgApprovalFixture {

	private PgApprovalFixture() {
	}

	/**
	 * 그 시도의 결제 번호로 드러난 카드 승인. 결제 키는 시도에 담긴 값이 있으면 그것을, 없으면 결제 번호에서
	 * 만든 값을 쓴다.
	 */
	public static PgApproval approvalOf(Payment payment, long approvedAmount, String pgTransactionId) {
		String pgPaymentKey = payment.getPgPaymentKey() != null
			? payment.getPgPaymentKey()
			: "pg-key-" + payment.getPaymentNumber();
		return PgApproval.of(payment.getPaymentNumber(), pgPaymentKey, approvedAmount, PgMethod.CARD, pgTransactionId);
	}
}
