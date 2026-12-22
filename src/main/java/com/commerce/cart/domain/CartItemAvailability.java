package com.commerce.cart.domain;

/** 장바구니 상품을 살 수 있는지. 조회할 때의 상품과 재고로 정하고 저장하지 않는다 */
public enum CartItemAvailability {
	DISCONTINUED,
	SOLD_OUT,
	INSUFFICIENT_STOCK,
	AVAILABLE;

	/** 여러 값에 해당하면 판매 종료, 품절, 재고 부족 순으로 먼저 맞는 값이다. 재고 행이 없는 상품은 수량 0으로 넘긴다 */
	public static CartItemAvailability of(boolean discontinued, boolean shownSoldOut, int stockQuantity,
		int cartQuantity) {
		if (discontinued) {
			return DISCONTINUED;
		}
		if (shownSoldOut) {
			return SOLD_OUT;
		}
		if (stockQuantity < cartQuantity) {
			return INSUFFICIENT_STOCK;
		}
		return AVAILABLE;
	}
}
