package com.commerce.cart.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CartItemAvailabilityTest {

	@DisplayName("판매 종료, 품절, 재고 부족 순으로 먼저 맞는 값이고 셋 다 아니면 살 수 있다")
	@ParameterizedTest(name = "판매 종료 {0}, 품절로 보임 {1}, 재고 {2}, 장바구니 수량 {3} → {4}")
	@CsvSource({
		"true,  false, 10, 5,  DISCONTINUED",
		"true,  true,  0,  5,  DISCONTINUED",
		"true,  false, 4,  5,  DISCONTINUED",
		"false, true,  10, 5,  SOLD_OUT",
		"false, true,  4,  5,  SOLD_OUT",
		"false, true,  0,  1,  SOLD_OUT",
		"false, false, 1,  2,  INSUFFICIENT_STOCK",
		"false, false, 4,  5,  INSUFFICIENT_STOCK",
		"false, false, 98, 99, INSUFFICIENT_STOCK",
		"false, false, 5,  5,  AVAILABLE",
		"false, false, 6,  5,  AVAILABLE",
		"false, false, 1,  1,  AVAILABLE"
	})
	void of_whenConditionsOverlapOrOnBoundary_returnsFirstMatch(boolean discontinued, boolean shownSoldOut,
		int stockQuantity, int cartQuantity, CartItemAvailability expected) {
		assertThat(CartItemAvailability.of(discontinued, shownSoldOut, stockQuantity, cartQuantity))
			.isEqualTo(expected);
	}
}
