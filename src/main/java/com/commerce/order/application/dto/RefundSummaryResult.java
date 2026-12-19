package com.commerce.order.application.dto;

import com.commerce.order.domain.OrderRefundSummary;

/** 주문 내역의 취소 환불이나 불성립 환불 */
public record RefundSummaryResult(long amount, OrderRefundSummary.Status status) {

	public static RefundSummaryResult from(OrderRefundSummary summary) {
		return new RefundSummaryResult(summary.amount(), summary.status());
	}
}
