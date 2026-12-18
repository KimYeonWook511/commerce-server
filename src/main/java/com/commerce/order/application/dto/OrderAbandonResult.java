package com.commerce.order.application.dto;

import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;

public record OrderAbandonResult(
	Long orderId,
	OrderStatus status
) {

	public static OrderAbandonResult from(Order order) {
		return new OrderAbandonResult(order.getId(), order.getStatus());
	}
}
