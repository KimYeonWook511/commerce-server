package com.commerce.payment.domain.policy;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentStatus;

/**
 * 승인 요청의 상태 판정. 위에서부터 따져 처음 걸리는 것이 답이고, 승인 요청의 상태 판정은 이 한 자리에서만
 * 한다.
 */
public final class ApprovalRequestPolicy {

	private ApprovalRequestPolicy() {
	}

	/**
	 * @param attempt        결제 번호로 찾은 회원의 시도
	 * @param orderUnpayable 그 시도의 주문을 더는 결제할 수 없는가
	 */
	public static ApprovalRequestDecision decide(Payment attempt, boolean orderUnpayable) {
		PaymentStatus status = attempt.getStatus();
		if (status != PaymentStatus.READY && status != PaymentStatus.EXPIRED) {
			return ApprovalRequestDecision.CURRENT_STATE;
		}
		if (orderUnpayable) {
			return ApprovalRequestDecision.NOT_PAYABLE;
		}
		if (status == PaymentStatus.EXPIRED) {
			return ApprovalRequestDecision.ATTEMPT_CLOSED;
		}
		return ApprovalRequestDecision.PROCEED;
	}
}
