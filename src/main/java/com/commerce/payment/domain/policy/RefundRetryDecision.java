package com.commerce.payment.domain.policy;

import java.util.List;
import java.util.Objects;

import com.commerce.payment.domain.PgRefundCancel;
import com.commerce.payment.domain.RefundReviewCode;

/**
 * 운영자 환불이 조회 결과나 취소 답으로 정한 다음 행동.
 *
 * @param action     갈래
 * @param cancels    완료일 때 이 환불의 결제사 취소
 * @param reviewCode 조회 결과로 보내지 않고 끝낼 때 그 까닭. 취소 답으로 끝낼 때는 환불이 그 답으로 까닭을 정해 없다
 * @param errorLog   판정 표가 에러 로그를 남기라고 한 줄인가. 도메인은 로그를 남기지 않아 받은 쪽이 남긴다
 */
public record RefundRetryDecision(
	Action action,
	List<PgRefundCancel> cancels,
	RefundReviewCode reviewCode,
	boolean errorLog
) {

	public enum Action {
		/** 이 환불의 결제사 취소로 완료한다 */
		SUCCEED,
		/** 완료하지 않고 운영자 환불 대상으로 남긴다 */
		SETTLE,
		/** 결제사에 취소를 보낸다. 조회 결과로만 정한다 */
		SEND
	}

	public RefundRetryDecision {
		cancels = cancels == null ? List.of() : List.copyOf(cancels);
	}

	static RefundRetryDecision succeed(List<PgRefundCancel> cancels) {
		return new RefundRetryDecision(Action.SUCCEED, cancels, null, false);
	}

	static RefundRetryDecision settleWithoutSend(RefundReviewCode reviewCode, boolean errorLog) {
		return new RefundRetryDecision(Action.SETTLE, List.of(), Objects.requireNonNull(reviewCode), errorLog);
	}

	static RefundRetryDecision send() {
		return new RefundRetryDecision(Action.SEND, List.of(), null, false);
	}

	static RefundRetryDecision settleAnswer(boolean errorLog) {
		return new RefundRetryDecision(Action.SETTLE, List.of(), null, errorLog);
	}
}
