package com.commerce.product.application.dto;

import java.math.BigInteger;

import com.commerce.product.domain.ProductSort;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

/** 상품 목록의 조건. 검색어는 다듬은 값이고 검색하지 않으면 null이다. 페이지 번호는 1 이상이고 64비트를 넘을 수 있다 */
@Getter
@EqualsAndHashCode
@ToString
public class ProductListQuery {

	private final String keyword;
	private final ProductSort sort;
	private final BigInteger page;

	@Builder
	private ProductListQuery(String keyword, ProductSort sort, BigInteger page) {
		this.keyword = keyword;
		this.sort = sort;
		this.page = page;
	}
}
