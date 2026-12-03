package com.commerce.payment.infrastructure.persistence;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.commerce.order.application.dto.OrderPaymentStatus;
import com.commerce.order.application.port.OrderPaymentReader;
import com.commerce.order.application.port.dto.OrderPaymentSummary;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class OrderPaymentReaderAdapter implements OrderPaymentReader {

	private final PaymentRepository paymentRepository;

	@Override
	public Map<Long, OrderPaymentSummary> findLatestByOrderIds(Map<Long, Boolean> unpayableByOrderId) {
		return paymentRepository.findLatestByOrderIds(unpayableByOrderId.keySet()).stream()
			.map(payment -> summary(payment, unpayableByOrderId.get(payment.getOrderId())))
			.collect(Collectors.toMap(OrderPaymentSummary::orderId, Function.identity()));
	}

	private static OrderPaymentSummary summary(Payment payment, boolean orderUnpayable) {
		return new OrderPaymentSummary(
			payment.getOrderId(),
			OrderPaymentStatus.from(payment.visibleState(orderUnpayable).status()),
			payment.getApprovedAmount() == null ? 0 : payment.getApprovedAmount(),
			payment.getRefundOpenedAmount(),
			payment.getRefundSucceededAmount()
		);
	}
}
