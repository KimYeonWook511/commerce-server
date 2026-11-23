package com.commerce.order.application.dto;

import com.commerce.order.domain.OrderItem;

/** @param unitPrice 주문 시점 단가 */
public record OrderItemResult(
	Long orderItemId,
	Long productId,
	String productName,
	int unitPrice,
	int quantity,
	int cancelledQuantity
) {

	public static OrderItemResult of(OrderItem orderItem, String productName) {
		return new OrderItemResult(
			orderItem.getId(),
			orderItem.getProductId(),
			productName,
			orderItem.getUnitPrice(),
			orderItem.getQuantity(),
			orderItem.getCancelledQuantity()
		);
	}
}
