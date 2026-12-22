package com.commerce.cart.presentation.http.request;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.exception.InvalidRequestException;
import com.fasterxml.jackson.databind.JsonNode;

/** 담기 본문을 계약의 판정 순서대로 읽는다. 형식이 틀린 필드를 모두 모아 거부한 다음 수량 범위와 상품 번호를 본다 */
public final class CartItemAddRequest {

	private static final String PRODUCT_ID = "productId";
	private static final String QUANTITY = "quantity";

	private static final String PRODUCT_ID_REASON = "상품 번호는 양의 정수여야 합니다";
	private static final String QUANTITY_REASON = "수량은 정수여야 합니다";

	private CartItemAddRequest() {
	}

	public static CartItemAddCommand read(Long memberId, JsonNode body) {
		CartRequestValues.requireObject(body);
		BigInteger productId = CartRequestValues.readInteger(body.get(PRODUCT_ID));
		BigInteger quantity = CartRequestValues.readInteger(body.get(QUANTITY));

		Map<String, String> errors = new LinkedHashMap<>();
		if (productId == null || !CartRequestValues.isPositive(productId)) {
			errors.put(PRODUCT_ID, PRODUCT_ID_REASON);
		}
		if (quantity == null) {
			errors.put(QUANTITY, QUANTITY_REASON);
		}
		if (!errors.isEmpty()) {
			throw new InvalidRequestException(errors);
		}

		int validQuantity = CartRequestValues.toQuantity(quantity);
		if (!CartRequestValues.fitsProductId(productId)) {
			throw new CartException(CartErrorCode.CART_PRODUCT_NOT_FOR_SALE);
		}
		return CartItemAddCommand.builder()
			.memberId(memberId)
			.productId(productId.longValueExact())
			.quantity(validQuantity)
			.build();
	}
}
