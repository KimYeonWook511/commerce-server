package com.commerce.cart.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;

class CartItemTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long PRODUCT_ID = 100L;

	@DisplayName("정상 수량으로 생성하면 값이 보존된다")
	@Test
	void create_whenValidQuantity_returnsCartItem() {
		// when
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, 3);

		// then
		assertThat(cartItem.getMemberId()).isEqualTo(MEMBER_ID);
		assertThat(cartItem.getProductId()).isEqualTo(PRODUCT_ID);
		assertThat(cartItem.getQuantity()).isEqualTo(3);
	}

	@DisplayName("MIN 경계 수량(1)으로 생성하면 성공한다")
	@Test
	void create_whenQuantityIsMinBoundary_returnsCartItem() {
		// when
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, CartRules.MIN_QUANTITY);

		// then
		assertThat(cartItem.getQuantity()).isEqualTo(CartRules.MIN_QUANTITY);
	}

	@DisplayName("MAX 경계 수량(99)으로 생성하면 성공한다")
	@Test
	void create_whenQuantityIsMaxBoundary_returnsCartItem() {
		// when
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, CartRules.MAX_QUANTITY);

		// then
		assertThat(cartItem.getQuantity()).isEqualTo(CartRules.MAX_QUANTITY);
	}

	@DisplayName("memberId가 null이면 NullPointerException을 던진다")
	@Test
	void create_whenMemberIdNull_throwsNullPointerException() {
		// when & then
		assertThatThrownBy(() -> CartItem.create(null, PRODUCT_ID, 1))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("memberId");
	}

	@DisplayName("productId가 null이면 NullPointerException을 던진다")
	@Test
	void create_whenProductIdNull_throwsNullPointerException() {
		// when & then
		assertThatThrownBy(() -> CartItem.create(MEMBER_ID, null, 1))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("productId");
	}

	@DisplayName("수량이 1~99를 벗어나면 CART_QUANTITY_OUT_OF_RANGE로 거부한다")
	@ParameterizedTest
	@ValueSource(ints = {-1, 0, 100})
	void create_whenQuantityOutOfRange_throwsQuantityOutOfRange(int quantity) {
		// when & then
		assertThatThrownBy(() -> CartItem.create(MEMBER_ID, PRODUCT_ID, quantity))
			.isInstanceOf(CartException.class)
			.hasFieldOrPropertyWithValue("errorCode", CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
	}

	@DisplayName("quantityAfterAdding은 더한 수량을 답하고 상한까지 허용하며, 담긴 수량은 바꾸지 않는다")
	@ParameterizedTest(name = "{0} + {1} = {2}")
	@CsvSource({"3, 2, 5", "98, 1, 99"})
	void quantityAfterAdding_whenSumInRange_returnsSumWithoutChange(int quantity, int delta, int expected) {
		// given
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, quantity);

		// when
		int added = cartItem.quantityAfterAdding(delta);

		// then
		assertThat(added).isEqualTo(expected);
		assertThat(cartItem.getQuantity()).isEqualTo(quantity);
	}

	@DisplayName("quantityAfterAdding은 더한 수량이 99를 넘으면 CART_QUANTITY_OUT_OF_RANGE로 거부한다")
	@ParameterizedTest(name = "{0} + {1}")
	@CsvSource({"98, 2", "99, 2147483647"})
	void quantityAfterAdding_whenSumExceedsMax_throwsQuantityOutOfRange(int quantity, int delta) {
		// given
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, quantity);

		// when & then
		assertThatThrownBy(() -> cartItem.quantityAfterAdding(delta))
			.isInstanceOf(CartException.class)
			.hasFieldOrPropertyWithValue("errorCode", CartErrorCode.CART_QUANTITY_OUT_OF_RANGE);
	}

	@DisplayName("subtractOrdered는 수량이 주문 수량보다 크면 그만큼 줄이고 남는다고 답한다")
	@Test
	void subtractOrdered_whenQuantityExceedsOrdered_reducesAndRemains() {
		// given
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, 5);

		// when
		boolean emptied = cartItem.subtractOrdered(2);

		// then
		assertThat(emptied).isFalse();
		assertThat(cartItem.getQuantity()).isEqualTo(3);
	}

	@DisplayName("subtractOrdered는 수량이 주문 수량보다 하나 많으면 1을 남긴다")
	@Test
	void subtractOrdered_whenQuantityIsOneMoreThanOrdered_leavesOne() {
		// given
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, 3);

		// when
		boolean emptied = cartItem.subtractOrdered(2);

		// then
		assertThat(emptied).isFalse();
		assertThat(cartItem.getQuantity()).isEqualTo(CartRules.MIN_QUANTITY);
	}

	@DisplayName("subtractOrdered는 수량이 주문 수량과 같거나 적으면 수량을 바꾸지 않고 비워진다고 답한다")
	@ParameterizedTest(name = "담긴 수량 {0}, 주문 수량 {1}")
	@CsvSource({"2, 2", "2, 3", "1, 99"})
	void subtractOrdered_whenQuantityAtMostOrdered_emptiesWithoutGoingBelowOne(int quantity, int ordered) {
		// given
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, quantity);

		// when
		boolean emptied = cartItem.subtractOrdered(ordered);

		// then
		assertThat(emptied).isTrue();
		assertThat(cartItem.getQuantity()).isEqualTo(quantity);
	}

	@DisplayName("subtractOrdered는 1보다 작은 주문 수량을 받지 않는다")
	@Test
	void subtractOrdered_whenOrderedBelowOne_throwsIllegalArgument() {
		// given
		CartItem cartItem = CartItem.create(MEMBER_ID, PRODUCT_ID, 3);

		// when & then
		assertThatThrownBy(() -> cartItem.subtractOrdered(0))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(cartItem.getQuantity()).isEqualTo(3);
	}
}
