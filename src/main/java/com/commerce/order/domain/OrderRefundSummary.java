package com.commerce.order.domain;

import java.util.Optional;

/**
 * 주문 내역의 취소 환불이나 불성립 환불 하나. 상태는 결제 시도에 쌓인 금액 누계가 아니라 그 금액에 합친 환불
 * 하나하나가 완료됐는지로 정한다.
 *
 * @param amount 돌려주기로 한 금액
 */
public record OrderRefundSummary(long amount, Status status) {

	public enum Status {
		/** 합친 환불 가운데 완료되지 않은 것이 있다 */
		PENDING,
		/** 합친 환불이 모두 완료됐다 */
		SUCCEEDED
	}

	/**
	 * @param refundCount         그 금액에 합친 환불 수. 완료된 것도 센다
	 * @param hasIncompleteRefund 그 가운데 완료되지 않은 것이 있는지
	 * @return 합칠 환불이 없으면 비어 있다
	 */
	public static Optional<OrderRefundSummary> of(long amount, long refundCount, boolean hasIncompleteRefund) {
		if (refundCount == 0) {
			return Optional.empty();
		}
		return Optional.of(new OrderRefundSummary(amount, hasIncompleteRefund ? Status.PENDING : Status.SUCCEEDED));
	}
}
