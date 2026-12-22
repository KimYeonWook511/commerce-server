package com.commerce.product.application.dto;

import java.util.List;

import lombok.Getter;

/** 상품 목록의 한 페이지. 전체 상품 수와 페이지 수는 조건에 맞는 상품 전체로 센다 */
@Getter
public class ProductPageResult<T> {

	private final long totalCount;
	private final long totalPages;
	private final List<T> products;

	public ProductPageResult(long totalCount, long totalPages, List<T> products) {
		this.totalCount = totalCount;
		this.totalPages = totalPages;
		this.products = products;
	}
}
