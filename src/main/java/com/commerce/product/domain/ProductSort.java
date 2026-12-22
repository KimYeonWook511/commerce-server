package com.commerce.product.domain;

/** 상품 목록의 정렬. 정하지 않으면 {@link #LATEST}다 */
public enum ProductSort {
	LATEST,
	PRICE_ASC,
	PRICE_DESC
}
