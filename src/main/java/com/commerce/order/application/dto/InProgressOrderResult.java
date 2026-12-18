package com.commerce.order.application.dto;

/** @param order 진행 중인 주문이 없으면 null이다 */
public record InProgressOrderResult(
	InProgressOrderDetailResult order
) {

	public static InProgressOrderResult none() {
		return new InProgressOrderResult(null);
	}
}
