package com.commerce.order.application.dto;

import java.time.OffsetDateTime;
import java.util.List;

import com.commerce.order.domain.OrderHistoryStatus;
import com.fasterxml.jackson.annotation.JsonFormat;

/**
 * 주문 상세. 목록의 한 줄과 같은 값에 품목을 더한다.
 *
 * @param items 주문 생성에 실린 순서의 품목
 */
public record OrderHistoryDetailResult(
	Long orderId,
	@JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX")
	OffsetDateTime orderedAt,
	long totalPrice,
	String productName,
	int itemCount,
	OrderHistoryStatus historyStatus,
	RefundSummaryResult cancelRefund,
	RefundSummaryResult rejectedRefund,
	List<OrderItemResult> items
) {
}
