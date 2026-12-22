package com.commerce.cart.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CartRulesTest {

	@DisplayName("수량은 1부터 99까지만 범위 안이다")
	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource({"-1, false", "0, false", "1, true", "99, true", "100, false"})
	void isValidQuantity_whenInt_acceptsOnlyRange(int quantity, boolean valid) {
		assertThat(CartRules.isValidQuantity(quantity)).isEqualTo(valid);
		assertThat(CartRules.isValidQuantity(BigInteger.valueOf(quantity))).isEqualTo(valid);
	}

	@DisplayName("int나 64비트로 줄이면 2가 되는 큰 수도 범위 밖이다")
	@ParameterizedTest
	@CsvSource({"4294967298", "18446744073709551618", "-18446744073709551614"})
	void isValidQuantity_whenTooLarge_rejectsWithoutTruncation(BigInteger quantity) {
		assertThat(CartRules.isValidQuantity(quantity)).isFalse();
	}
}
