package com.commerce.cart.application.dto;

import lombok.Getter;

@Getter
public class CartItemCountResult {

	private final int itemCount;

	public CartItemCountResult(int itemCount) {
		this.itemCount = itemCount;
	}
}
