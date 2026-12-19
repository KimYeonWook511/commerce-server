package com.commerce.order.application.port.dto;

/**
 * 주문 하나의 결제 사실.
 *
 * @param cancelRefund   완료된 결제 시도의 환불
 * @param rejectedRefund 받아들이지 않은 결제 시도들의 환불
 */
public record OrderHistoryPaymentFacts(
	boolean hasPendingAttempt,
	boolean hasSucceededAttempt,
	boolean hasRejectedAttempt,
	RefundFacts cancelRefund,
	RefundFacts rejectedRefund
) {

	/**
	 * @param amount              돌려주기로 한 금액의 합
	 * @param refundCount         환불 수. 완료된 것도 센다
	 * @param hasIncompleteRefund 완료되지 않은 환불이 있는지
	 */
	public record RefundFacts(long amount, long refundCount, boolean hasIncompleteRefund) {
	}
}
