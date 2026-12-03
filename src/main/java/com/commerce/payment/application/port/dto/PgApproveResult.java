package com.commerce.payment.application.port.dto;

/**
 * 승인 호출의 결과. 어댑터가 결제사 답을 세 갈래로 나눠 담는다.
 *
 * @param outcome               갈래
 * @param payment               승인됐을 때만 있다
 * @param reason                거절 사유로 쓸 결제사 문구. 바로 실패면 있고, 판단할 수 없음이면 없을 수 있다
 * @param answered              결제사 답을 받았나. 판단할 수 없음일 때 그 자리에서 다시 확인할지가 이 값으로 갈린다
 * @param declinedWithoutReason 결제사가 이유를 밝히지 않고 거절했나
 * @param gatewayFault          서킷이 실패로 셀 답인가
 * @param callRecord            호출 기록에 담을 값
 */
public record PgApproveResult(
	Outcome outcome,
	PgPaymentSnapshot payment,
	String reason,
	boolean answered,
	boolean declinedWithoutReason,
	boolean gatewayFault,
	PgCallRecord callRecord
) {

	public enum Outcome {
		/** 승인됐다 */
		APPROVED,
		/** 그 답만으로 승인되지 않았다는 것을 안다 */
		DECLINED,
		/** 승인됐는지 모른다. 결제 키로 다시 확인해 끝낸다 */
		UNDETERMINED
	}

	public static PgApproveResult approved(PgPaymentSnapshot payment, PgCallRecord callRecord) {
		return new PgApproveResult(Outcome.APPROVED, payment, null, true, false, false, callRecord);
	}

	public static PgApproveResult declined(String reason, PgCallRecord callRecord) {
		return new PgApproveResult(Outcome.DECLINED, null, reason, true, false, false, callRecord);
	}

	public static PgApproveResult undetermined(
		boolean answered,
		boolean declinedWithoutReason,
		String reason,
		boolean gatewayFault,
		PgCallRecord callRecord
	) {
		return new PgApproveResult(
			Outcome.UNDETERMINED, null, reason, answered, declinedWithoutReason, gatewayFault, callRecord);
	}
}
