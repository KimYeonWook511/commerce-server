package com.commerce.cart.application.dto;

import java.util.List;

import lombok.Getter;

@Getter
public class CartResult {

	private final List<CartItemResult> items;
	private final int itemCount;

	public CartResult(List<CartItemResult> items) {
		this.items = items;
		this.itemCount = items.size();
	}
}
