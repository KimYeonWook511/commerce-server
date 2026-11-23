package com.commerce.order.application.dto;

import java.util.List;

/** @param nextCursor 다음 페이지를 요청할 때 보낼 값. 더 없으면 null이다 */
public record OrderListResult(
	List<OrderSummaryResult> orders,
	Long nextCursor
) {
}
