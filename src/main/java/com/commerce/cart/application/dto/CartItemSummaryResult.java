package com.commerce.cart.application.dto;

import lombok.Builder;
import lombok.Getter;

/** 상품 수는 쓰기를 커밋한 뒤 세므로 겹친 다른 요청의 결과가 들어 있을 수 있다 */
@Getter
public class CartItemSummaryResult {

	private final Long productId;
	private final int quantity;
	private final int itemCount;

	@Builder
	private CartItemSummaryResult(Long productId, int quantity, int itemCount) {
		this.productId = productId;
		this.quantity = quantity;
		this.itemCount = itemCount;
	}
}
