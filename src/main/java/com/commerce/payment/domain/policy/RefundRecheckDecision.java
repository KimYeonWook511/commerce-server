package com.commerce.payment.domain.policy;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.commerce.payment.domain.PgRefundCancel;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundSendKey;

/**
 * 결제사 답이나 조회 결과로 정한 환불의 다음 행동.
 *
 * @param action        갈래
 * @param cancels       완료일 때 이 환불의 결제사 취소
 * @param reviewCode    사람이 처리일 때 그 까닭
 * @param pendingAnswer 보류일 때 남길 결제사 답의 뜻
 * @param errorLog      판정 표가 에러 로그를 남기라고 한 줄인가. 도메인은 로그를 남기지 않아 받은 쪽이 남긴다
 */
public record RefundRecheckDecision(
	Action action,
	List<PgRefundCancel> cancels,
	RefundReviewCode reviewCode,
	RefundPendingAnswer pendingAnswer,
	boolean errorLog
) {

	public enum Action {
		/** 이 환불의 결제사 취소로 완료한다 */
		SUCCEED,
		/** 사람이 처리로 넘긴다 */
		MANUAL_REVIEW,
		/** 결과를 모르는 채로 두고 결제사 답의 뜻을 남긴다 */
		HOLD,
		/** 같은 결제사 멱등 키로 다시 보낸다 */
		RESEND_SAME_KEY,
		/** 시도 번호를 올린 새 결제사 멱등 키로 보낸다 */
		RESEND_NEW_KEY,
		/** 아무것도 바꾸지 않는다 */
		LEAVE
	}

	public RefundRecheckDecision {
		cancels = cancels == null ? List.of() : List.copyOf(cancels);
	}

	static RefundRecheckDecision succeed(List<PgRefundCancel> cancels) {
		return new RefundRecheckDecision(Action.SUCCEED, cancels, null, null, false);
	}

	static RefundRecheckDecision manualReview(RefundReviewCode reviewCode, boolean errorLog) {
		return new RefundRecheckDecision(Action.MANUAL_REVIEW, List.of(), Objects.requireNonNull(reviewCode), null,
			errorLog);
	}

	static RefundRecheckDecision hold(RefundPendingAnswer pendingAnswer, boolean errorLog) {
		return new RefundRecheckDecision(Action.HOLD, List.of(), null, Objects.requireNonNull(pendingAnswer),
			errorLog);
	}

	static RefundRecheckDecision resend(RefundSendKey key) {
		return new RefundRecheckDecision(
			key == RefundSendKey.SAME ? Action.RESEND_SAME_KEY : Action.RESEND_NEW_KEY, List.of(), null, null, false);
	}

	static RefundRecheckDecision leave() {
		return new RefundRecheckDecision(Action.LEAVE, List.of(), null, null, false);
	}

	/** 다시 보내라는 판정이면 쓸 키. 시도 번호를 올릴지는 이 값으로만 정한다 */
	public Optional<RefundSendKey> sendKey() {
		return switch (action) {
			case RESEND_SAME_KEY -> Optional.of(RefundSendKey.SAME);
			case RESEND_NEW_KEY -> Optional.of(RefundSendKey.NEW);
			default -> Optional.empty();
		};
	}
}
