package com.commerce.payment.domain.policy;

import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.RefundStatus;

/**
 * 결제사 취소 답과 조회 결과로 환불의 다음 행동을 정한다. 자동 흐름과 운영자 환불이 각자의 표를 쓴다. 돈이 두 번
 * 나가느냐가 이 판정에 걸려 있어 한 자리에 모으고, 표마다 위에서부터 처음 맞는 줄이 답이다. 자동 흐름이 시도 번호를
 * 올릴지도 이 판정으로만 정한다.
 */
public final class RefundRecheckPolicy {

	private RefundRecheckPolicy() {
	}

	/**
	 * 보낸 취소에 결제사가 한 답으로 정한다. 답을 기다리는 환불에만 반영하고, 그 밖의 상태면 그사이 다른 흐름이
	 * 정한 것이라 그대로 둔다.
	 *
	 * @param status 지금 환불 상태
	 * @param answer 결제사 답의 뜻
	 */
	public static RefundRecheckDecision decideOnAnswer(RefundStatus status, PgCancelAnswer answer) {
		if (status != RefundStatus.IN_PROGRESS) {
			return RefundRecheckDecision.leave();
		}
		return switch (answer.outcome()) {
			case SUCCEEDED -> RefundRecheckDecision.succeed(answer.cancels());
			case AMOUNT_MISMATCH -> RefundRecheckDecision.manualReview(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH, true);
			case NOT_CANCELABLE -> RefundRecheckDecision.manualReview(answer.reviewCode(), false);
			// 결제사가 처리했다고 답했는데 이 환불의 취소가 안 보이면 가르는 코드의 결함일 수 있어 알린다.
			case UNDETERMINED -> RefundRecheckDecision.hold(
				answer.pendingAnswer(), answer.pendingAnswer() == RefundPendingAnswer.ANSWER_MISMATCH);
		};
	}

	/**
	 * 결제 키로 조회한 결과로 정한다. 결과를 모르는 환불만 결과를 모르게 된 까닭(보류한 답)과 함께 보고, 그 밖의
	 * 상태면 그대로 둔다.
	 *
	 * @param status        지금 환불 상태
	 * @param pendingAnswer 결과를 모르게 된 까닭. 결과를 모르는 환불에만 있다
	 * @param refundAmount  이 환불 금액
	 * @param lookup        조회 결과
	 * @param sendStopped   열린 지 55분이 지나 새 취소를 보내지 않는가
	 */
	public static RefundRecheckDecision decideOnLookup(
		RefundStatus status,
		RefundPendingAnswer pendingAnswer,
		long refundAmount,
		PgRefundLookup lookup,
		boolean sendStopped
	) {
		return switch (status) {
			case UNKNOWN -> decideUnknown(pendingAnswer, refundAmount, lookup, sendStopped);
			case READY, IN_PROGRESS, MANUAL_REVIEW, SUCCEEDED -> RefundRecheckDecision.leave();
		};
	}

	/**
	 * 운영자 환불이 결제 키로 조회한 결과로 정한다. 이 환불의 결제사 취소가 없음을 확인했고 그 결제에 서버가 보내지 않은
	 * 취소가 없을 때만 보낸다. 상점관리자에서 직접 한 취소 위에 서버가 또 보내면 돈이 두 번 나갈 수 있다.
	 */
	public static RefundRetryDecision decideOnRetryLookup(PgRefundLookup lookup) {
		return switch (lookup.outcome()) {
			case FOUND -> RefundRetryDecision.succeed(lookup.cancels());
			case UNANSWERED -> RefundRetryDecision.settleWithoutSend(RefundReviewCode.PG_LOOKUP_UNANSWERED, false);
			case AMOUNT_MISMATCH -> RefundRetryDecision.settleWithoutSend(
				RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH, true);
			case NOT_DONE -> RefundRetryDecision.settleWithoutSend(RefundReviewCode.PG_CANCEL_NOT_DONE, true);
			case NONE -> lookup.foreignCancelExists()
				? RefundRetryDecision.settleWithoutSend(RefundReviewCode.FOREIGN_CANCEL_EXISTS, false)
				: RefundRetryDecision.send();
		};
	}

	/**
	 * 운영자 환불이 보낸 취소에 결제사가 한 답으로 정한다. 이 환불의 결제사 취소가 실린 답만 완료이고, 그 밖에는 답의
	 * 뜻을 남긴 채 운영자 환불 대상으로 둔다.
	 */
	public static RefundRetryDecision decideOnRetryAnswer(PgCancelAnswer answer) {
		return switch (answer.outcome()) {
			case SUCCEEDED -> RefundRetryDecision.succeed(answer.cancels());
			case AMOUNT_MISMATCH -> RefundRetryDecision.settleAnswer(true);
			case NOT_CANCELABLE -> RefundRetryDecision.settleAnswer(false);
			// 결제사가 처리했다고 답했는데 이 환불의 취소가 안 보이면 가르는 코드의 결함일 수 있어 알린다.
			case UNDETERMINED -> RefundRetryDecision.settleAnswer(
				answer.pendingAnswer() == RefundPendingAnswer.ANSWER_MISMATCH);
		};
	}

	private static RefundRecheckDecision decideUnknown(
		RefundPendingAnswer pendingAnswer,
		long refundAmount,
		PgRefundLookup lookup,
		boolean sendStopped
	) {
		switch (lookup.outcome()) {
			case FOUND:
				return RefundRecheckDecision.succeed(lookup.cancels());
			case AMOUNT_MISMATCH:
				return RefundRecheckDecision.manualReview(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH, true);
			case NOT_DONE:
				return RefundRecheckDecision.hold(RefundPendingAnswer.ANSWER_MISMATCH, true);
			case UNANSWERED:
				return RefundRecheckDecision.leave();
			case NONE:
				break;
		}
		// 결제사가 이 요청을 처리하지 않았다고 답했는데 이 환불의 취소가 없고 잔액이 모자라면 다른 경로의 취소가
		// 잔액을 먹은 것이라 몇 번을 보내도 받아들여지지 않는다. 처리했다고 답했거나 답이 없었으면 잔액이 준
		// 까닭이 이 환불의 취소일 수 있어 이 줄을 쓰지 않는다.
		boolean saidNotProcessed = pendingAnswer == RefundPendingAnswer.REJECTED
			|| pendingAnswer == RefundPendingAnswer.CLAIMED_CANCELED;
		if (saidNotProcessed && isShort(lookup.balanceAmount(), refundAmount)) {
			return RefundRecheckDecision.manualReview(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED, false);
		}
		if (pendingAnswer == null) {
			// 결과를 모르게 되는 전이는 늘 까닭을 남긴다. 없으면 어느 키로 보낼지 정할 근거가 없어 보내지 않는다.
			return RefundRecheckDecision.leave();
		}
		return switch (pendingAnswer) {
			case CLAIMED_CANCELED -> RefundRecheckDecision.manualReview(
				RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED, false);
			case ANSWER_MISMATCH -> RefundRecheckDecision.leave();
			case NO_ANSWER, IN_FLIGHT -> resendUnlessStopped(RefundSendKey.SAME, sendStopped);
			case REJECTED -> resendUnlessStopped(RefundSendKey.NEW, sendStopped);
		};
	}

	private static boolean isShort(Long balanceAmount, long refundAmount) {
		return balanceAmount != null && balanceAmount < refundAmount;
	}

	private static RefundRecheckDecision resendUnlessStopped(RefundSendKey key, boolean sendStopped) {
		return sendStopped ? RefundRecheckDecision.leave() : RefundRecheckDecision.resend(key);
	}
}
