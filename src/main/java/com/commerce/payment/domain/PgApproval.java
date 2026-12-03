package com.commerce.payment.domain;

/**
 * 결제사 승인 답이나 다시 확인한 답이 보여 준 승인. 어느 결제 번호의 시도에 속하는지는 그 답의 결제 번호가
 * 정한다.
 *
 * <p>만드는 길은 {@link #of} 하나다. 승인 금액이 1 이상이고 결제 번호·결제 키가 있는 값만 승인으로
 * 받는다. 어댑터가 먼저 거르므로 정상 경로에서 이 검사에 걸리는 일은 없고, 걸리면 그런 값으로 돈을
 * 확정하지 않으려고 예외로 멈춘다.
 */
public final class PgApproval {

	private final String paymentNumber;
	private final String pgPaymentKey;
	private final int approvedAmount;
	private final PgMethod method;
	private final String pgTransactionId;

	private PgApproval(
		String paymentNumber,
		String pgPaymentKey,
		int approvedAmount,
		PgMethod method,
		String pgTransactionId
	) {
		this.paymentNumber = paymentNumber;
		this.pgPaymentKey = pgPaymentKey;
		this.approvedAmount = approvedAmount;
		this.method = method;
		this.pgTransactionId = pgTransactionId;
	}

	/**
	 * @param paymentNumber   답에 실린 우리 결제 번호
	 * @param pgPaymentKey    결제사가 발급한 결제 키
	 * @param approvedAmount  결제사가 승인한 금액
	 * @param method          결제수단
	 * @param pgTransactionId 결제사의 거래 키. 판정에 쓰지 않는다
	 */
	public static PgApproval of(
		String paymentNumber,
		String pgPaymentKey,
		Integer approvedAmount,
		PgMethod method,
		String pgTransactionId
	) {
		if (approvedAmount == null || approvedAmount < 1) {
			throw new IllegalArgumentException("승인 금액이 1 이상이 아니다: " + approvedAmount);
		}
		if (isBlank(paymentNumber)) {
			throw new IllegalArgumentException("승인에 결제 번호가 없다");
		}
		if (isBlank(pgPaymentKey)) {
			throw new IllegalArgumentException("승인에 결제 키가 없다");
		}
		return new PgApproval(paymentNumber, pgPaymentKey, approvedAmount, method, pgTransactionId);
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	public String paymentNumber() {
		return paymentNumber;
	}

	public String pgPaymentKey() {
		return pgPaymentKey;
	}

	public int approvedAmount() {
		return approvedAmount;
	}

	public PgMethod method() {
		return method;
	}

	public String pgTransactionId() {
		return pgTransactionId;
	}
}
