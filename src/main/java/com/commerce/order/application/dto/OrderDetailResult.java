package com.commerce.order.application.dto;

import java.time.LocalDateTime;
import java.util.List;

import com.commerce.order.domain.OrderStatus;
import com.fasterxml.jackson.annotation.JsonFormat;

/** @param payment 결제를 시작하지 않았으면 null이다 */
public record OrderDetailResult(
	Long orderId,
	OrderStatus status,
	int totalPrice,
	@JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm")
	LocalDateTime orderedAt,
	List<OrderItemResult> items,
	OrderPaymentResult payment
) {
}
