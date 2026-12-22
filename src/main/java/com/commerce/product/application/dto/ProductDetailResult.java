package com.commerce.product.application.dto;

import com.commerce.product.domain.Product;

import lombok.Builder;
import lombok.Getter;

@Getter
public class ProductDetailResult {

	private Long productId;
	private String name;
	private int price;
	private String description;
	private String imageUrl;
	private boolean soldOut;
	private int stockQuantity;

	@Builder
	private ProductDetailResult(
		Long productId,
		String name,
		int price,
		String description,
		String imageUrl,
		boolean soldOut,
		int stockQuantity
	) {
		this.productId = productId;
		this.name = name;
		this.price = price;
		this.description = description;
		this.imageUrl = imageUrl;
		this.soldOut = soldOut;
		this.stockQuantity = stockQuantity;
	}

	public static ProductDetailResult from(Product product, int stockQuantity) {
		return ProductDetailResult.builder()
			.productId(product.getId())
			.name(product.getName())
			.price(product.getPrice())
			.description(product.getDescription())
			.imageUrl(product.getImageUrl())
			.soldOut(product.isShownSoldOut(stockQuantity))
			.stockQuantity(stockQuantity)
			.build();
	}
}
