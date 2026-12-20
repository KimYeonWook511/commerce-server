package com.commerce.order.application.dto;

import java.time.OffsetDateTime;

import com.commerce.order.domain.OrderHistoryStatus;
import com.fasterxml.jackson.annotation.JsonFormat;

/**
 * 주문 내역 목록의 한 줄.
 *
 * @param orderedAt      주문을 만든 시각. 시간대를 붙여 낸다
 * @param productName    첫 품목의 상품 이름
 * @param itemCount      품목 수
 * @param cancelRefund   취소 환불. 없으면 null이다
 * @param rejectedRefund 불성립 환불. 없으면 null이다
 */
public record OrderHistoryResult(
	Long orderId,
	@JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX")
	OffsetDateTime orderedAt,
	long totalPrice,
	String productName,
	int itemCount,
	OrderHistoryStatus historyStatus,
	RefundSummaryResult cancelRefund,
	RefundSummaryResult rejectedRefund
) {
}
