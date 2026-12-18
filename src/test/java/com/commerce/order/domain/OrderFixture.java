package com.commerce.order.domain;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 테스트가 결제 전 주문을 만드는 자리. 주문을 만드는 관문 하나만 지나며, 따로 고르지 않으면 바로 주문이고 본 금액은
 * 계산한 합계다.
 */
public final class OrderFixture {

	private OrderFixture() {
	}

	/** 새 주문 멱등 키로 만든 바로 주문 */
	public static Order directOrder(Long memberId, OrderLine... lines) {
		return directOrder(memberId, UUID.randomUUID().toString(), lines);
	}

	public static Order directOrder(Long memberId, String idempotencyKey, OrderLine... lines) {
		List<OrderLine> orderLines = Arrays.asList(lines);
		return Order.create(memberId, idempotencyKey, OrderSource.DIRECT, orderLines, totalOf(orderLines));
	}

	/** 새 주문 멱등 키로 만든 장바구니 주문 */
	public static Order cartOrder(Long memberId, OrderLine... lines) {
		List<OrderLine> orderLines = Arrays.asList(lines);
		return Order.create(memberId, UUID.randomUUID().toString(), OrderSource.CART, orderLines, totalOf(orderLines));
	}

	/** 그 상품을 이 단가로 이만큼. 인자 순서는 상품·수량·단가다 */
	public static OrderLine line(Long productId, int quantity, int unitPrice) {
		return new OrderLine(productId, unitPrice, quantity);
	}

	public static long totalOf(List<OrderLine> lines) {
		return lines.stream().mapToLong(line -> (long)line.unitPrice() * line.quantity()).sum();
	}
}
