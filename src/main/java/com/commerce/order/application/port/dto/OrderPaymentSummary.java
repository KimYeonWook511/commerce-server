package com.commerce.order.application.port.dto;

import com.commerce.order.application.dto.OrderPaymentStatus;

/** 주문의 마지막 결제 시도. 승인 전이면 승인 금액은 0이다 */
public record OrderPaymentSummary(
	Long orderId,
	OrderPaymentStatus status,
	int approvedAmount,
	int refundOpenedAmount,
	int refundSucceededAmount
) {
}
