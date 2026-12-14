package com.commerce.payment.application.port.dto;

/**
 * 결제 키 조회의 결과. 호출 기록에 남기지 않는다.
 *
 * @param outcome               갈래
 * @param status                찾았을 때 그 결제의 상태
 * @param payment               찾았을 때 그 결제
 * @param failureMessage        찾았을 때 결제사가 실패 사유로 준 문구. 없을 수 있다
 * @param canceledAfterApproval 승인된 뒤 취소된 결제인가
 * @param gatewayFault          서킷이 실패로 셀 답인가
 */
public record PgLookupResult(
	Outcome outcome,
	Status status,
	PgPaymentSnapshot payment,
	String failureMessage,
	boolean canceledAfterApproval,
	boolean gatewayFault
) {

	public enum Outcome {
		FOUND,
		/** 결제사가 그런 결제가 없다고 답했다 */
		NOT_FOUND,
		/** 결과를 정할 답을 받지 못했다 */
		UNANSWERED
	}

	public enum Status {
		APPROVED,
		/** 더는 승인될 수 없다 */
		NOT_APPROVABLE,
		/** 승인 전이다. 구매자 인증이 끝났고 승인되지 않았다 */
		AWAITING_APPROVAL,
		/** 승인 전이 아니면서 아직 끝나지 않았다 */
		NOT_FINISHED
	}

	public static PgLookupResult found(
		Status status,
		PgPaymentSnapshot payment,
		String failureMessage,
		boolean canceledAfterApproval
	) {
		return new PgLookupResult(Outcome.FOUND, status, payment, failureMessage, canceledAfterApproval, false);
	}

	public static PgLookupResult notFound() {
		return new PgLookupResult(Outcome.NOT_FOUND, null, null, null, false, false);
	}

	public static PgLookupResult unanswered(boolean gatewayFault) {
		return new PgLookupResult(Outcome.UNANSWERED, null, null, null, false, gatewayFault);
	}
}
