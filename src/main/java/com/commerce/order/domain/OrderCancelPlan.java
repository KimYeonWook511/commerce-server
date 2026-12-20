package com.commerce.order.domain;

import java.util.List;

/**
 * 검증을 마친 취소 대상 줄들과 이번 취소의 값어치.
 *
 * <p>주문이 만들어 주문에게 돌아오는 값이라 주문 도메인 밖에서는 조립할 수 없다. 반영 관문이 이 타입만
 * 받으므로, 검증을 지나지 않은 줄이 반영으로 들어가는 길이 없다.
 */
public final class OrderCancelPlan {

	private final List<OrderCancelLine> lines;
	private final long cancelAmount;

	/** 요청이 품목을 골랐는지. 줄은 고르지 않은 요청에서도 남은 품목으로 채워지므로 줄로는 알 수 없다 */
	private final boolean itemsSelected;

	private OrderCancelPlan(List<OrderCancelLine> lines, long cancelAmount, boolean itemsSelected) {
		this.lines = lines;
		this.cancelAmount = cancelAmount;
		this.itemsSelected = itemsSelected;
	}

	static OrderCancelPlan of(List<OrderCancelLine> lines, long cancelAmount, boolean itemsSelected) {
		return new OrderCancelPlan(List.copyOf(lines), cancelAmount, itemsSelected);
	}

	public List<OrderCancelLine> lines() {
		return lines;
	}

	public long cancelAmount() {
		return cancelAmount;
	}

	public boolean itemsSelected() {
		return itemsSelected;
	}
}
