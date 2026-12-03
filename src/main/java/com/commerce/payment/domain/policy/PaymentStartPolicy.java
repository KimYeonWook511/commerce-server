package com.commerce.payment.domain.policy;

import java.util.Optional;

import com.commerce.payment.domain.Payment;

/**
 * 결제 멱등 키에 묶인 시도가 없는 결제 시작을 판정한다. 위에서부터 따져 처음 걸리는 것이 답이고, 결제 시작의
 * 상태 판정은 이 한 자리에서만 한다.
 */
public final class PaymentStartPolicy {

	private PaymentStartPolicy() {
	}

	/**
	 * @param orderPaid 주문이 결제됐는가
	 * @param activeAttempt 그 주문의 활성 시도
	 * @param orderUnpayable 주문을 더는 결제할 수 없는가
	 */
	public static PaymentStartDecision decide(
		boolean orderPaid,
		Optional<Payment> activeAttempt,
		boolean orderUnpayable
	) {
		if (orderPaid) {
			return PaymentStartDecision.ALREADY_PAID;
		}
		if (activeAttempt.filter(attempt -> attempt.getStatus().isAwaitingResult()).isPresent()) {
			return PaymentStartDecision.RESULT_PENDING;
		}
		if (orderUnpayable) {
			return PaymentStartDecision.NOT_PAYABLE;
		}
		return PaymentStartDecision.NEW_ATTEMPT;
	}
}
