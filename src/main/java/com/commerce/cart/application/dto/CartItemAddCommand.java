package com.commerce.cart.application.dto;

import lombok.Builder;
import lombok.Getter;

@Getter
public class CartItemAddCommand {

	private final Long memberId;
	private final Long productId;
	private final int quantity;

	@Builder
	private CartItemAddCommand(Long memberId, Long productId, int quantity) {
		this.memberId = memberId;
		this.productId = productId;
		this.quantity = quantity;
	}
}
