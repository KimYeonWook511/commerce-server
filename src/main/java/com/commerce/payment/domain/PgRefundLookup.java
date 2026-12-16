package com.commerce.payment.domain;

import java.util.List;

/**
 * 결제 키로 조회한 결제의 취소 내역에서 이 환불에 대해 알아낸 것.
 *
 * @param outcome       갈래
 * @param cancels       이 환불의 결제사 취소가 있을 때 그 항목들. 둘 이상이면 결제사에서 두 번 취소된 것이다
 * @param balanceAmount 결제의 남은 금액. 답을 받았을 때 있고, 이 환불의 취소가 없을 때는 반드시 있다
 * @param foreignCancelExists 그 결제의 취소 내역에 서버가 보내지 않은 취소가 상태와 관계없이 하나라도 있다. 답을 받지
 *                            못했으면 거짓이다
 */
public record PgRefundLookup(
	Outcome outcome,
	List<PgRefundCancel> cancels,
	Long balanceAmount,
	boolean foreignCancelExists
) {

	public enum Outcome {
		/** 이 환불의 결제사 취소가 있다 */
		FOUND,
		/** 이 환불의 표시가 붙은 끝난 취소가 있는데 금액이 환불 금액과 다르다 */
		AMOUNT_MISMATCH,
		/** 이 환불의 표시가 붙은 취소가 있는데 끝나지 않았다 */
		NOT_DONE,
		/** 이 환불의 표시가 붙은 취소가 없다 */
		NONE,
		/** 답을 받지 못했거나 결제를 찾지 못했다. 아무것도 정하지 않는다 */
		UNANSWERED
	}

	public PgRefundLookup {
		cancels = cancels == null ? List.of() : List.copyOf(cancels);
	}

	public static PgRefundLookup found(List<PgRefundCancel> cancels, Long balanceAmount) {
		if (cancels == null || cancels.isEmpty()) {
			throw new IllegalArgumentException("찾은 조회에는 이 환불의 결제사 취소가 있어야 한다");
		}
		return new PgRefundLookup(Outcome.FOUND, cancels, balanceAmount, false);
	}

	public static PgRefundLookup amountMismatch(Long balanceAmount) {
		return new PgRefundLookup(Outcome.AMOUNT_MISMATCH, List.of(), balanceAmount, false);
	}

	public static PgRefundLookup notDone(Long balanceAmount) {
		return new PgRefundLookup(Outcome.NOT_DONE, List.of(), balanceAmount, false);
	}

	public static PgRefundLookup none(long balanceAmount) {
		return new PgRefundLookup(Outcome.NONE, List.of(), balanceAmount, false);
	}

	public static PgRefundLookup unanswered() {
		return new PgRefundLookup(Outcome.UNANSWERED, List.of(), null, false);
	}

	/** 답을 받은 조회에 그 결제의 서버가 보내지 않은 취소가 있는지를 싣는다 */
	public PgRefundLookup withForeignCancelExists(boolean exists) {
		if (outcome == Outcome.UNANSWERED) {
			throw new IllegalStateException("답을 받지 못한 조회에는 취소 내역이 없다");
		}
		return new PgRefundLookup(outcome, cancels, balanceAmount, exists);
	}
}
