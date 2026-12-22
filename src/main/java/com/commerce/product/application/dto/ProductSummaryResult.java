package com.commerce.product.application.dto;

import com.commerce.product.domain.Product;

import lombok.Builder;
import lombok.Getter;

@Getter
public class ProductSummaryResult {

	private Long productId;
	private String name;
	private int price;
	private String imageUrl;
	private boolean soldOut;

	@Builder
	private ProductSummaryResult(Long productId, String name, int price, String imageUrl, boolean soldOut) {
		this.productId = productId;
		this.name = name;
		this.price = price;
		this.imageUrl = imageUrl;
		this.soldOut = soldOut;
	}

	public static ProductSummaryResult from(Product product, int stockQuantity) {
		return ProductSummaryResult.builder()
			.productId(product.getId())
			.name(product.getName())
			.price(product.getPrice())
			.imageUrl(product.getImageUrl())
			.soldOut(product.isShownSoldOut(stockQuantity))
			.build();
	}
}
