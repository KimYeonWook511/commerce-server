package com.commerce.payment.domain.policy;

import java.time.Duration;
import java.time.LocalDateTime;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.PgLookupOutcome;

/**
 * 확인 중인 시도의 승인을 같은 멱등키로 다시 보낼지 정한다. 결제사가 이 결제 번호의 결제를 승인 전이라고 답했고
 * 승인 요청부터 10분이 지나지 않았을 때만 보낸다.
 */
public final class ApprovalResendPolicy {

	/** 승인을 다시 보내는 시간. 결제사는 구매자 인증 뒤 10분 안에 승인을 받지 못한 결제를 만료시킨다 */
	static final Duration RESEND_PERIOD = Duration.ofMinutes(10);

	private ApprovalResendPolicy() {
	}

	/**
	 * @param attempt 다시 확인한 뒤 다시 읽은 시도
	 * @param answer  다시 확인한 답
	 * @param now     승인을 다시 보내기 직전에 읽은 시각
	 */
	public static boolean allows(Payment attempt, PgLookupAnswer answer, LocalDateTime now) {
		return attempt.getStatus().isPending()
			&& answer.outcome() == PgLookupOutcome.AWAITING_APPROVAL
			&& attempt.getPaymentNumber().equals(answer.orderId())
			&& !now.isAfter(attempt.getApprovalRequestedAt().plus(RESEND_PERIOD))
			// 실패로 끝내야 할 답이면 그 커밋이 실패해 시도가 확인 중으로 남았어도 보내지 않는다.
			&& PgLookupVerdict.decide(attempt, answer, now) == PgLookupAction.NONE;
	}
}
