package com.commerce.product.presentation.http.request;

import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;

/** 경로의 상품 번호. 양의 정수가 아니거나 64비트를 넘는 번호는 없는 상품으로 답한다 */
public final class ProductIdPath {

	private ProductIdPath() {
	}

	public static Long read(String value) {
		if (value == null || value.isEmpty()) {
			throw notFound();
		}
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c < '0' || c > '9') {
				throw notFound();
			}
		}
		long productId;
		try {
			productId = Long.parseLong(value);
		} catch (NumberFormatException e) {
			throw notFound();
		}
		if (productId < 1) {
			throw notFound();
		}
		return productId;
	}

	private static ProductException notFound() {
		return new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
	}
}
