package com.commerce.product.application.dto;

import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;

import lombok.Builder;
import lombok.Getter;

@Getter
public class AdminProductResult {

	private Long productId;
	private String name;
	private int price;
	private String description;
	private String imageUrl;
	private ProductStatus status;
	private boolean soldOut;

	@Builder
	private AdminProductResult(
		Long productId,
		String name,
		int price,
		String description,
		String imageUrl,
		ProductStatus status,
		boolean soldOut
	) {
		this.productId = productId;
		this.name = name;
		this.price = price;
		this.description = description;
		this.imageUrl = imageUrl;
		this.status = status;
		this.soldOut = soldOut;
	}

	public static AdminProductResult from(Product product, int stockQuantity) {
		return AdminProductResult.builder()
			.productId(product.getId())
			.name(product.getName())
			.price(product.getPrice())
			.description(product.getDescription())
			.imageUrl(product.getImageUrl())
			.status(product.getStatus())
			.soldOut(product.isShownSoldOut(stockQuantity))
			.build();
	}
}
