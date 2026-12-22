package com.commerce.product.application.dto;

import com.commerce.product.domain.ProductStatus;

import lombok.Builder;
import lombok.Getter;

/** 상품 등록·수정에 쓰는 값. 설명·대표 사진 주소는 값이 없으면 null이다 */
@Getter
public class ProductWriteCommand {

	private final String name;
	private final int price;
	private final String description;
	private final String imageUrl;
	private final ProductStatus status;

	@Builder
	private ProductWriteCommand(String name, int price, String description, String imageUrl, ProductStatus status) {
		this.name = name;
		this.price = price;
		this.description = description;
		this.imageUrl = imageUrl;
		this.status = status;
	}
}
