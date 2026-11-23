package com.commerce.payment.infrastructure.persistence;

import java.util.Collection;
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
	public Map<Long, OrderPaymentSummary> findLatestByOrderIds(Collection<Long> orderIds) {
		return paymentRepository.findLatestByOrderIds(orderIds).stream()
			.map(OrderPaymentReaderAdapter::summary)
			.collect(Collectors.toMap(OrderPaymentSummary::orderId, Function.identity()));
	}

	private static OrderPaymentSummary summary(Payment payment) {
		return new OrderPaymentSummary(
			payment.getOrderId(),
			OrderPaymentStatus.from(payment.getStatus()),
			payment.getApprovedAmount() == null ? 0 : payment.getApprovedAmount(),
			payment.getRefundOpenedAmount(),
			payment.getRefundSucceededAmount()
		);
	}
}
