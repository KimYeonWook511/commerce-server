package com.commerce.payment.domain;

/**
 * 결제사 취소로 환불을 완료하려 한 결과. 도메인은 로그를 남기지 않으므로 에러 로그를 남길 일은 이 값으로
 * 돌려주고 받은 쪽이 남긴다.
 *
 * @param outcome         갈래
 * @param duplicateCancel 이 환불의 결제사 취소가 둘 이상이었나. 완료했을 때만 켜진다
 */
public record RefundConfirmation(Outcome outcome, boolean duplicateCancel) {

	public enum Outcome {
		/** 완료하고 결제 행의 돌려준 금액을 올렸다 */
		CONFIRMED,
		/**
		 * 완료했지만 돌려준 금액이 환불 금액 합을 넘게 돼 결제 행의 금액은 올리지 않았다. 결제사에서 돈이 나갔으므로
		 * 환불은 완료이고, 어긋난 금액 기록만 남는다
		 */
		CONFIRMED_AMOUNT_NOT_RECORDED,
		/** 이 결제의 환불이 아니라 바꾸지 않았다 */
		NOT_OWNED,
		/** 환불이 기대한 상태가 아니거나 근거를 만든 뒤 바뀌어 바꾸지 않았다 */
		STALE,
		/** 넘겨받은 결제사 취소가 비었거나 이 환불의 결제사 취소가 아닌 항목이 있어 바꾸지 않았다 */
		CANCELS_MISMATCH
	}

	static RefundConfirmation confirmed(boolean amountRecorded, boolean duplicateCancel) {
		return new RefundConfirmation(
			amountRecorded ? Outcome.CONFIRMED : Outcome.CONFIRMED_AMOUNT_NOT_RECORDED, duplicateCancel);
	}

	static RefundConfirmation notApplied(Outcome outcome) {
		return new RefundConfirmation(outcome, false);
	}

	/** 환불이 완료됐나 */
	public boolean isConfirmed() {
		return outcome == Outcome.CONFIRMED || outcome == Outcome.CONFIRMED_AMOUNT_NOT_RECORDED;
	}

	/** 결제 행 금액 기록이 어긋났거나 결제사에서 두 번 취소돼 에러 로그를 남길 결과인가 */
	public boolean needsErrorLog() {
		return outcome == Outcome.CONFIRMED_AMOUNT_NOT_RECORDED || duplicateCancel;
	}
}
