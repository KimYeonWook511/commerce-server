package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;

import org.springframework.stereotype.Component;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;

/** 회원이 자기 결제 시도의 지금 상태를 본다. 결제사를 부르지 않는다. */
@Component
@RequiredArgsConstructor
public class GetPaymentUseCase {

	private final PaymentRepository paymentRepository;
	private final OrderRepository orderRepository;
	private final OrderPaymentDeadline orderPaymentDeadline;
	private final Clock clock;

	/**
	 * 형식이 다른 번호, 없는 번호, 남의 번호는 모두 같은 결제 없음이다. 다르게 답하면 남의 결제가 있다는 것이
	 * 드러난다.
	 */
	public PaymentView get(Long memberId, String paymentNumber) {
		if (!Payment.isPaymentNumberFormat(paymentNumber)) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND);
		}
		Payment payment = paymentRepository.findByPaymentNumberAndMemberId(paymentNumber, memberId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
		Order order = orderRepository.findById(payment.getOrderId())
			.orElseThrow(() -> new IllegalStateException("결제 시도의 주문이 없다 paymentId=" + payment.getId()));

		// 결제할 수 없는지는 결제 대기의 보이는 상태에만 쓰인다. 결제 대기는 그 주문의 활성 시도라 확인 중인
		// 시도가 따로 없다.
		boolean unpayable = order.isUnpayable(LocalDateTime.now(clock), orderPaymentDeadline, false);
		return PaymentView.of(payment, unpayable);
	}
}
