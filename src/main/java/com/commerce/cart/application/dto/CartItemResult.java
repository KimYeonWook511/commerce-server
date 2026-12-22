package com.commerce.cart.application.dto;

import com.commerce.cart.domain.CartItemAvailability;

import lombok.Builder;
import lombok.Getter;

/** 판매 종료면 가격·대표 사진 주소·줄 금액이 null이고, 재고 수량은 재고 부족일 때만 싣는다 */
@Getter
public class CartItemResult {

	private final Long productId;
	private final String name;
	private final String imageUrl;
	private final Integer price;
	private final int quantity;
	private final Long lineAmount;
	private final CartItemAvailability availability;
	private final Integer stockQuantity;

	@Builder
	private CartItemResult(Long productId, String name, String imageUrl, Integer price, int quantity, Long lineAmount,
		CartItemAvailability availability, Integer stockQuantity) {
		this.productId = productId;
		this.name = name;
		this.imageUrl = imageUrl;
		this.price = price;
		this.quantity = quantity;
		this.lineAmount = lineAmount;
		this.availability = availability;
		this.stockQuantity = stockQuantity;
	}
}
