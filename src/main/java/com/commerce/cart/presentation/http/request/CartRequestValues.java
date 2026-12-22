package com.commerce.cart.presentation.http.request;

import java.math.BigInteger;

import com.commerce.cart.domain.CartRules;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CommonException;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 장바구니 요청의 정수를 읽는다. 범위는 int나 long으로 줄이기 전에 본다. 줄인 뒤에 보면 4294967298이 2가 되어
 * 받아들여진다.
 */
final class CartRequestValues {

	private static final int LONG_VALUE_BITS = Long.SIZE - 1;

	private CartRequestValues() {
	}

	/** 본문이 JSON 객체가 아니면 필드를 가릴 수 없어 {@code data} 없이 거부한다 */
	static void requireObject(JsonNode body) {
		if (body == null || !body.isObject()) {
			throw new CommonException(CommonErrorCode.INVALID_REQUEST);
		}
	}

	/** 정수로 적은 JSON 값이 아니면 null이다. 1.0과 "2"도 정수가 아니다 */
	static BigInteger readInteger(JsonNode node) {
		return node != null && node.isIntegralNumber() ? node.bigIntegerValue() : null;
	}

	/** ASCII 숫자로만 적은 양의 정수가 아니면 null이다 */
	static BigInteger readPositiveInteger(String value) {
		if (value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
			return null;
		}
		BigInteger number = new BigInteger(value);
		return isPositive(number) ? number : null;
	}

	static boolean isPositive(BigInteger number) {
		return number.signum() > 0;
	}

	/** 상품 번호는 64비트 정수라, 여기에 들지 않는 번호의 상품은 없다 */
	static boolean fitsProductId(BigInteger number) {
		return number.bitLength() <= LONG_VALUE_BITS;
	}

	static int toQuantity(BigInteger quantity) {
		if (!CartRules.isValidQuantity(quantity)) {
			throw new CartException(CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
		}
		return quantity.intValueExact();
	}
}
