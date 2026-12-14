package com.commerce.payment.domain.policy;

import java.time.Duration;
import java.time.LocalDateTime;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgLookupAnswer;

/**
 * 결제 키로 다시 확인한 답으로 그 시도에 다음 할 일을 정한다. 승인 요청 안의 다시 확인과 대사가 이 한
 * 자리를 함께 쓴다.
 *
 * <p>시도가 확인 중이 아니면 이 결제 번호의 승인만 승인 확정으로 넘기고 그 밖은 아무것도 하지 않는다. 받아
 * 들일지는 승인 확정이 정한다.
 */
public final class PgLookupVerdict {

	/**
	 * 그런 결제가 없다는 답을 실패로 받기 시작하는 때. 승인 요청 직후에는 결제사가 아직 그 결제를 모를 수
	 * 있다.
	 */
	static final Duration NOT_FOUND_GRACE = Duration.ofMinutes(10);

	private PgLookupVerdict() {
	}

	/**
	 * @param attempt 다시 읽은 시도
	 * @param answer  다시 확인한 답
	 * @param sentAt  다시 확인을 보내기 직전에 읽은 시각
	 */
	public static PgLookupAction decide(Payment attempt, PgLookupAnswer answer, LocalDateTime sentAt) {
		boolean pending = attempt.getStatus().isPending();
		return switch (answer.outcome()) {
			case APPROVED -> {
				if (attempt.isApprovalOf(answer.approval())) {
					yield PgLookupAction.CONFIRM_APPROVAL;
				}
				yield pending ? PgLookupAction.CONFIRM_OTHER_AND_FAIL : PgLookupAction.NONE;
			}
			case NOT_APPROVABLE -> {
				if (!pending) {
					yield PgLookupAction.NONE;
				}
				yield isOwnNumber(attempt, answer) ? PgLookupAction.FAIL_DECLINED : PgLookupAction.FAIL_KEY_MISMATCH;
			}
			case AWAITING_APPROVAL, NOT_FINISHED ->
				pending && attempt.isRejectedWithoutReason() && differsFromSent(attempt, answer)
					? PgLookupAction.FAIL_KEY_MISMATCH
					: PgLookupAction.NONE;
			case NOT_FOUND -> pending && sentAt.isAfter(attempt.getApprovalRequestedAt().plus(NOT_FOUND_GRACE))
				? PgLookupAction.FAIL_NOT_FOUND
				: PgLookupAction.NONE;
			case UNANSWERED -> PgLookupAction.NONE;
		};
	}

	private static boolean isOwnNumber(Payment attempt, PgLookupAnswer answer) {
		return attempt.getPaymentNumber().equals(answer.orderId());
	}

	/** 금액이 없는 답은 다르다고 보지 않는다. 다르다는 것을 알 때만 실패로 끝낸다 */
	private static boolean differsFromSent(Payment attempt, PgLookupAnswer answer) {
		return !isOwnNumber(attempt, answer)
			|| (answer.amount() != null && answer.amount() != attempt.getAmount());
	}
}
