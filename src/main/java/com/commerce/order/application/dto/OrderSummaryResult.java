package com.commerce.order.application.dto;

import java.time.LocalDateTime;

import com.commerce.order.domain.OrderStatus;
import com.fasterxml.jackson.annotation.JsonFormat;

/**
 * 주문 목록의 한 줄.
 *
 * @param productName 첫 품목의 상품 이름
 * @param itemCount 품목 수
 * @param paymentStatus 마지막 결제 시도의 상태. 결제를 시작하지 않았으면 null이다
 */
public record OrderSummaryResult(
	Long orderId,
	OrderStatus status,
	int totalPrice,
	@JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm")
	LocalDateTime orderedAt,
	String productName,
	int itemCount,
	OrderPaymentStatus paymentStatus
) {
}
