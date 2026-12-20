package com.commerce.order.application.dto;

import java.util.List;

import com.commerce.order.domain.OrderItem;
import com.commerce.order.domain.OrderSource;
import com.fasterxml.jackson.annotation.JsonInclude;

/** @param pendingPaymentNumber 결제를 확인 중일 때만 있고, 아니면 응답에서 빠진다 */
public record InProgressOrderDetailResult(
	Long orderId,
	long totalPrice,
	OrderSource orderSource,
	@JsonInclude(JsonInclude.Include.NON_NULL)
	String pendingPaymentNumber,
	List<Item> items
) {

	/** @param unitPrice 주문 시점 단가 */
	public record Item(
		Long productId,
		String productName,
		int unitPrice,
		int quantity
	) {

		public static Item of(OrderItem orderItem, String productName) {
			return new Item(orderItem.getProductId(), productName, orderItem.getUnitPrice(), orderItem.getQuantity());
		}
	}
}
