package com.commerce.payment.application.dto;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.VisibleState;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 결제 시도를 바깥에 보이는 상태로 옮긴 응답. 값이 없는 필드는 내보내지 않는다.
 *
 * @param amount 결제 시작 응답에만 있다. 시도에 저장된 금액이다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentView(
	String paymentNumber,
	VisibleState.Status status,
	String failureReason,
	Integer refundAmount,
	Integer amount
) {

	public static PaymentView of(Payment payment, boolean orderUnpayable) {
		VisibleState state = payment.visibleState(orderUnpayable);
		return new PaymentView(
			payment.getPaymentNumber(), state.status(), state.failureReason(), state.refundAmount(), null);
	}

	public static PaymentView started(Payment payment, boolean orderUnpayable) {
		PaymentView view = of(payment, orderUnpayable);
		return new PaymentView(
			view.paymentNumber(), view.status(), view.failureReason(), view.refundAmount(), payment.getAmount());
	}
}
