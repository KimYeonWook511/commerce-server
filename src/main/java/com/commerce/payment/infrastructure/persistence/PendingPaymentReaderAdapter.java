package com.commerce.payment.infrastructure.persistence;

import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.commerce.order.application.port.PendingPaymentReader;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.PendingPaymentRow;

import lombok.RequiredArgsConstructor;

/** 주문이 확인 중인 결제 시도를 물으면 승인을 불렀고 결과를 기다리거나 모르는 시도로 찾아 돌려준다 */
@Component
@RequiredArgsConstructor
public class PendingPaymentReaderAdapter implements PendingPaymentReader {

	private final PaymentRepository paymentRepository;

	@Override
	public Map<Long, String> findPendingPaymentNumbers(Collection<Long> orderIds) {
		return paymentRepository.findPendingByOrderIds(orderIds).stream()
			.collect(Collectors.toMap(PendingPaymentRow::orderId, PendingPaymentRow::paymentNumber));
	}
}
