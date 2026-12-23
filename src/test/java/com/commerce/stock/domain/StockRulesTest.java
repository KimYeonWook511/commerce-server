package com.commerce.stock.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class StockRulesTest {

	@DisplayName("변경 수량은 1 이상 10,000 이하만 된다. int로 자르면 범위에 드는 수도 받지 않는다")
	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource({
		"-1, false", "0, false", "1, true", "10000, true", "10001, false",
		"4294967297, false", "18446744073709551617, false"
	})
	void isValidChangeQuantity_atBoundary(BigInteger quantity, boolean expected) {
		assertThat(StockRules.isValidChangeQuantity(quantity)).isEqualTo(expected);
	}

	@DisplayName("변경 수량이 없으면 틀린 값이다")
	@Test
	void isValidChangeQuantity_whenNull_returnsFalse() {
		assertThat(StockRules.isValidChangeQuantity(null)).isFalse();
	}

	@DisplayName("없거나 비었거나 U+0020뿐인 메모는 없는 메모다")
	@ParameterizedTest(name = "[{index}]")
	@NullSource
	@ValueSource(strings = {"", " ", "   "})
	void normalizeMemo_whenAbsent_returnsNull(String memo) {
		assertThat(StockRules.normalizeMemo(memo)).isNull();
	}

	@DisplayName("메모는 앞뒤의 U+0020만 떼고 가운데 공백과 앞뒤의 줄바꿈·탭·전각 공백은 남긴다")
	@Test
	void normalizeMemo_whenSurroundedByWhitespace_stripsOnlySpaces() {
		assertThat(StockRules.normalizeMemo("  damaged  box ")).isEqualTo("damaged  box");
		assertThat(StockRules.normalizeMemo(" \nmemo\t ")).isEqualTo("\nmemo\t");
		assertThat(StockRules.normalizeMemo("\n")).isEqualTo("\n");
		assertThat(StockRules.normalizeMemo("\u3000memo\u3000")).isEqualTo("\u3000memo\u3000");
	}

	@DisplayName("다듬은 메모는 UTF-16 코드 단위로 100자까지 된다")
	@Test
	void isValidMemo_atLengthBoundary() {
		assertThat(StockRules.isValidMemo(null)).isTrue();
		assertThat(StockRules.isValidMemo("가".repeat(100))).isTrue();
		assertThat(StockRules.isValidMemo("가".repeat(101))).isFalse();
		// 이모지 하나는 코드 단위 둘이다
		assertThat(StockRules.isValidMemo("😀".repeat(50))).isTrue();
		assertThat(StockRules.isValidMemo("😀".repeat(50) + "a")).isFalse();
	}

	@DisplayName("재고 멱등 키는 1자 이상 64자 이하다")
	@Test
	void isValidIdempotencyKey_atLengthBoundary() {
		assertThat(StockRules.isValidIdempotencyKey(null)).isFalse();
		assertThat(StockRules.isValidIdempotencyKey("")).isFalse();
		assertThat(StockRules.isValidIdempotencyKey("k")).isTrue();
		assertThat(StockRules.isValidIdempotencyKey("k".repeat(64))).isTrue();
		assertThat(StockRules.isValidIdempotencyKey("k".repeat(65))).isFalse();
	}
}
