package com.commerce.cart.presentation.http.request;

import java.math.BigInteger;
import java.util.Map;

import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.exception.InvalidRequestException;
import com.fasterxml.jackson.databind.JsonNode;

/** 수량 변경 요청을 계약의 판정 순서대로 읽는다. 경로의 상품 번호가 틀려도 수량을 먼저 보고, 장바구니에 없는 상품으로 답한다 */
public record CartItemUpdateRequest(Long productId, int quantity) {

	private static final String QUANTITY = "quantity";
	private static final String QUANTITY_REASON = "수량은 정수여야 합니다";

	public static CartItemUpdateRequest read(String productId, JsonNode body) {
		CartRequestValues.requireObject(body);
		BigInteger quantity = CartRequestValues.readInteger(body.get(QUANTITY));
		if (quantity == null) {
			throw new InvalidRequestException(Map.of(QUANTITY, QUANTITY_REASON));
		}

		int validQuantity = CartRequestValues.toQuantity(quantity);
		BigInteger readProductId = CartRequestValues.readPositiveInteger(productId);
		if (readProductId == null || !CartRequestValues.fitsProductId(readProductId)) {
			throw new CartException(CartErrorCode.CART_ITEM_NOT_FOUND);
		}
		return new CartItemUpdateRequest(readProductId.longValueExact(), validQuantity);
	}
}
