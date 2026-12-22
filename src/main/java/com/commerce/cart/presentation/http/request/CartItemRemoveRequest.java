package com.commerce.cart.presentation.http.request;

import java.math.BigInteger;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.commerce.common.exception.InvalidRequestException;

/** 쉼표로 이은 상품 번호 목록을 읽는다. 하나라도 틀리면 거부한다 */
public final class CartItemRemoveRequest {

	private static final String PRODUCT_IDS = "productIds";
	private static final String PRODUCT_IDS_REASON = "상품 번호 목록은 쉼표로 이은 양의 정수여야 합니다";
	/** 끝에 있는 빈 값도 버리지 않고 남겨 거부한다 */
	private static final int KEEP_TRAILING_EMPTY = -1;

	private CartItemRemoveRequest() {
	}

	/** 같은 번호는 하나로 합치고, 64비트를 넘어 상품이 있을 수 없는 번호는 뺀다. 값이 없는 매개변수는 null로 받는다 */
	public static List<Long> read(String productIds) {
		if (productIds == null) {
			throw invalid();
		}
		Set<Long> read = new LinkedHashSet<>();
		for (String value : productIds.split(",", KEEP_TRAILING_EMPTY)) {
			BigInteger productId = CartRequestValues.readPositiveInteger(value);
			if (productId == null) {
				throw invalid();
			}
			if (CartRequestValues.fitsProductId(productId)) {
				read.add(productId.longValueExact());
			}
		}
		return List.copyOf(read);
	}

	private static InvalidRequestException invalid() {
		return new InvalidRequestException(Map.of(PRODUCT_IDS, PRODUCT_IDS_REASON));
	}
}
