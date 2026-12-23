package com.commerce.stock.domain;

/** 재고가 바뀐 사유. 누가 남기는 사유인지와 늘리고 줄이는 데 쓸 수 있는지를 함께 답한다. */
public enum StockChangeReason {
	INBOUND(true, true, false),
	DISPOSAL(true, false, true),
	ADJUSTMENT(true, true, true),
	ORDER_CREATED(false, false, true),
	ORDER_EXPIRED(false, true, false),
	ORDER_ABANDONED(false, true, false),
	ORDER_CANCELED(false, true, false);

	private final boolean byOperator;
	private final boolean increasing;
	private final boolean decreasing;

	StockChangeReason(boolean byOperator, boolean increasing, boolean decreasing) {
		this.byOperator = byOperator;
		this.increasing = increasing;
		this.decreasing = decreasing;
	}

	/** 운영자 사유인지. 아니면 주문 사유다 */
	public boolean isByOperator() {
		return byOperator;
	}

	/** 바뀐 수량의 부호가 이 사유와 맞는지. 0은 어느 사유와도 맞지 않는다 */
	public boolean allows(int quantityChange) {
		return quantityChange > 0 && increasing || quantityChange < 0 && decreasing;
	}
}
