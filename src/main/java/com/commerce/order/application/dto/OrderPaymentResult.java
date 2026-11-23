package com.commerce.order.application.dto;

import com.commerce.order.application.port.dto.OrderPaymentSummary;

/**
 * 주문 상세의 결제 정보.
 *
 * @param refundSucceededAmount 실제로 돌아간 금액의 누계. 주문 취소 응답의 {@code refundedAmount}는 그 취소 한 건의 금액이라 뜻이 다르다
 * @param refundStatus 열린 환불이 없으면 null이다
 */
public record OrderPaymentResult(
	OrderPaymentStatus status,
	int approvedAmount,
	int refundSucceededAmount,
	OrderRefundStatus refundStatus
) {

	public static OrderPaymentResult from(OrderPaymentSummary summary) {
		return new OrderPaymentResult(
			summary.status(),
			summary.approvedAmount(),
			summary.refundSucceededAmount(),
			refundStatus(summary)
		);
	}

	private static OrderRefundStatus refundStatus(OrderPaymentSummary summary) {
		if (summary.refundOpenedAmount() == 0) {
			return null;
		}
		return summary.refundSucceededAmount() < summary.refundOpenedAmount()
			? OrderRefundStatus.PENDING
			: OrderRefundStatus.SUCCEEDED;
	}
}
