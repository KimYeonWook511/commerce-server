package com.commerce.payment.domain;

/**
 * 결제 키로 다시 확인한 답.
 *
 * @param outcome               갈래
 * @param orderId               답에 실린 결제 번호. 그런 결제가 없거나 답하지 않았으면 없다
 * @param amount                답에 실린 결제 금액. 없을 수 있다
 * @param failureMessage        결제사가 실패 사유로 준 문구. 없을 수 있다
 * @param approval              승인됐을 때만 있다
 * @param canceledAfterApproval 승인 뒤 결제사에서 취소된 결제인가. 판정에 쓰지 않는다
 */
public record PgLookupAnswer(
	PgLookupOutcome outcome,
	String orderId,
	Integer amount,
	String failureMessage,
	PgApproval approval,
	boolean canceledAfterApproval
) {

	public static PgLookupAnswer approved(PgApproval approval, String failureMessage, boolean canceledAfterApproval) {
		return new PgLookupAnswer(PgLookupOutcome.APPROVED, approval.paymentNumber(), approval.approvedAmount(),
			failureMessage, approval, canceledAfterApproval);
	}

	/** 더는 승인될 수 없다. 결제 번호는 반드시 있다 — 없으면 이 시도의 것인지 가를 수 없다 */
	public static PgLookupAnswer notApprovable(String orderId, Integer amount, String failureMessage) {
		return new PgLookupAnswer(PgLookupOutcome.NOT_APPROVABLE, requireOrderId(orderId), amount, failureMessage,
			null, false);
	}

	/** 승인 전이다. 결제 번호는 반드시 있다 */
	public static PgLookupAnswer awaitingApproval(String orderId, Integer amount, String failureMessage) {
		return new PgLookupAnswer(PgLookupOutcome.AWAITING_APPROVAL, requireOrderId(orderId), amount, failureMessage,
			null, false);
	}

	/** 끝나지 않았다. 결제 번호는 반드시 있다 */
	public static PgLookupAnswer notFinished(String orderId, Integer amount, String failureMessage) {
		return new PgLookupAnswer(PgLookupOutcome.NOT_FINISHED, requireOrderId(orderId), amount, failureMessage,
			null, false);
	}

	public static PgLookupAnswer notFound() {
		return new PgLookupAnswer(PgLookupOutcome.NOT_FOUND, null, null, null, null, false);
	}

	public static PgLookupAnswer unanswered() {
		return new PgLookupAnswer(PgLookupOutcome.UNANSWERED, null, null, null, null, false);
	}

	private static String requireOrderId(String orderId) {
		if (orderId == null || orderId.isBlank()) {
			throw new IllegalArgumentException("다시 확인한 답에 결제 번호가 없다");
		}
		return orderId;
	}
}
