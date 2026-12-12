package com.commerce.payment.domain;

import java.util.List;
import java.util.Objects;

/**
 * 결제사가 환불 취소 요청에 한 답의 뜻. 결제사 코드를 뜻으로 옮기는 일은 어댑터가 하고, 다음 전이는 이 뜻으로만 정한다.
 *
 * @param outcome       갈래
 * @param cancels       성립일 때 이 환불의 결제사 취소. 둘 이상이면 결제사에서 두 번 취소된 것이다
 * @param reviewCode    취소될 수 없을 때 그 까닭
 * @param pendingAnswer 판단할 수 없을 때 결제사 답의 뜻
 */
public record PgCancelAnswer(
	Outcome outcome,
	List<PgRefundCancel> cancels,
	RefundReviewCode reviewCode,
	RefundPendingAnswer pendingAnswer
) {

	public enum Outcome {
		/** 답에 이 환불의 결제사 취소가 있다 */
		SUCCEEDED,
		/** 기다리거나 다시 보내도 이 결제는 결제사로 취소되지 않는다 */
		NOT_CANCELABLE,
		/** 결제사가 처리했다고 답했는데 이 환불의 표시가 붙은 끝난 취소의 금액이 환불 금액과 다르다 */
		AMOUNT_MISMATCH,
		/** 성립했는지 모른다. 다음 차례에 조회해 정한다 */
		UNDETERMINED
	}

	public PgCancelAnswer {
		cancels = cancels == null ? List.of() : List.copyOf(cancels);
	}

	public static PgCancelAnswer succeeded(List<PgRefundCancel> cancels) {
		if (cancels == null || cancels.isEmpty()) {
			throw new IllegalArgumentException("성립한 답에는 이 환불의 결제사 취소가 있어야 한다");
		}
		return new PgCancelAnswer(Outcome.SUCCEEDED, cancels, null, null);
	}

	public static PgCancelAnswer notCancelable(RefundReviewCode reviewCode) {
		return new PgCancelAnswer(Outcome.NOT_CANCELABLE, List.of(), Objects.requireNonNull(reviewCode), null);
	}

	public static PgCancelAnswer amountMismatch() {
		return new PgCancelAnswer(Outcome.AMOUNT_MISMATCH, List.of(), null, null);
	}

	public static PgCancelAnswer undetermined(RefundPendingAnswer pendingAnswer) {
		return new PgCancelAnswer(Outcome.UNDETERMINED, List.of(), null, Objects.requireNonNull(pendingAnswer));
	}
}
