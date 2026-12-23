package com.commerce.product.presentation.http.request;

import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;

/** 경로의 상품 번호. 양의 정수가 아니거나 64비트를 넘는 번호는 없는 상품으로 답한다 */
public final class ProductIdPath {

	private ProductIdPath() {
	}

	/** 틀린 번호면 없는 상품으로 거부한다 */
	public static Long read(String value) {
		Long productId = readOrNull(value);
		if (productId == null) {
			throw new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
		}
		return productId;
	}

	/** 상품이 있는지보다 먼저 판정할 것이 있는 요청이 쓴다. 틀린 번호는 거부하지 않고 null로 준다 */
	public static Long readOrNull(String value) {
		if (value == null || value.isEmpty()) {
			return null;
		}
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c < '0' || c > '9') {
				return null;
			}
		}
		try {
			long productId = Long.parseLong(value);
			return productId < 1 ? null : productId;
		} catch (NumberFormatException e) {
			return null;
		}
	}
}
