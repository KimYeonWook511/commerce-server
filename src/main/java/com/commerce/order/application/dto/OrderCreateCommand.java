package com.commerce.order.application.dto;

import java.util.List;

import com.commerce.order.domain.OrderSource;

import lombok.Builder;
import lombok.Getter;

@Getter
public class OrderCreateCommand {

	private Long memberId;
	private String idempotencyKey;
	private List<OrderCreateItem> items;
	/** 구매자가 주문서에서 본 합계. 비교에만 쓰고 저장하지 않는다 */
	private long expectedAmount;
	private OrderSource orderSource;

	@Builder
	private OrderCreateCommand(Long memberId, String idempotencyKey, List<OrderCreateItem> items, long expectedAmount,
		OrderSource orderSource) {
		this.memberId = memberId;
		this.idempotencyKey = idempotencyKey;
		this.items = items;
		this.expectedAmount = expectedAmount;
		this.orderSource = orderSource;
	}
}
