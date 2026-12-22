package com.commerce.product.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ProductRulesTest {

	private static final String EMOJI = "\uD83D\uDE00";

	@DisplayName("다듬기는 앞뒤의 U+0020만 떼고 탭·줄바꿈과 가운데 공백은 남긴다")
	@Test
	void trim_removesOnlyLeadingAndTrailingSpaces() {
		assertThat(ProductRules.trim("  셔츠 A  ")).isEqualTo("셔츠 A");
		assertThat(ProductRules.trim("\t셔츠\n")).isEqualTo("\t셔츠\n");
		assertThat(ProductRules.trim(" \t셔츠\t ")).isEqualTo("\t셔츠\t");
		assertThat(ProductRules.trim("   ")).isEmpty();
		assertThat(ProductRules.trim(null)).isNull();
	}

	@DisplayName("null·빈 문자열·U+0020뿐인 값은 값이 없는 것이다")
	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", " ", "     "})
	void isAbsent_whenNullEmptyOrSpacesOnly_returnTrue(String value) {
		assertThat(ProductRules.isAbsent(value)).isTrue();
	}

	@DisplayName("탭이나 줄바꿈만 있는 값은 값이 있는 것이다")
	@ParameterizedTest
	@ValueSource(strings = {"\t", "\n", " a "})
	void isAbsent_whenHasNonSpaceCharacter_returnFalse(String value) {
		assertThat(ProductRules.isAbsent(value)).isFalse();
	}

	@DisplayName("상품 이름은 다듬은 값이고 1~50자여야 한다")
	@Test
	void isValidName_checksTrimmedLength() {
		assertThat(ProductRules.isValidName("a")).isTrue();
		assertThat(ProductRules.isValidName("a".repeat(50))).isTrue();
		assertThat(ProductRules.isValidName("a".repeat(51))).isFalse();
		assertThat(ProductRules.isValidName("")).isFalse();
		assertThat(ProductRules.isValidName(" a")).isFalse();
		assertThat(ProductRules.isValidName(null)).isFalse();
	}

	@DisplayName("글자 수는 UTF-16 코드 단위로 세어 이모지 하나가 두 글자다")
	@Test
	void isValidName_countsUtf16CodeUnits() {
		assertThat(ProductRules.isValidName(EMOJI.repeat(25))).isTrue();
		assertThat(ProductRules.isValidName("a" + EMOJI.repeat(25))).isFalse();
	}

	@DisplayName("가격은 1 이상 10,000,000 이하만 받고, int를 넘는 값도 범위 밖으로 판정한다")
	@Test
	void isValidPrice_checksRange() {
		assertThat(ProductRules.isValidPrice(BigInteger.ONE)).isTrue();
		assertThat(ProductRules.isValidPrice(BigInteger.valueOf(10_000_000))).isTrue();
		assertThat(ProductRules.isValidPrice(BigInteger.ZERO)).isFalse();
		assertThat(ProductRules.isValidPrice(BigInteger.valueOf(10_000_001))).isFalse();
		assertThat(ProductRules.isValidPrice(BigInteger.valueOf(3_000_000_000L))).isFalse();
		assertThat(ProductRules.isValidPrice(new BigInteger("99999999999999999999999"))).isFalse();
		assertThat(ProductRules.isValidPrice(null)).isFalse();
	}

	@DisplayName("범위를 통과한 가격만 int로 바꾸고 범위 밖이면 IllegalArgumentException이다")
	@Test
	void toPrice_convertsOnlyValidPrice() {
		assertThat(ProductRules.toPrice(BigInteger.valueOf(10_000_000))).isEqualTo(10_000_000);
		assertThatThrownBy(() -> ProductRules.toPrice(BigInteger.valueOf(3_000_000_000L)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("설명은 다듬지 않고 2,000자까지이며, U+0020뿐이면 규칙에 맞는 값이 아니다")
	@Test
	void isValidDescription_checksLengthWithoutTrimming() {
		assertThat(ProductRules.isValidDescription(" 설명 ")).isTrue();
		assertThat(ProductRules.isValidDescription("a".repeat(2_000))).isTrue();
		assertThat(ProductRules.isValidDescription("a".repeat(2_001))).isFalse();
		assertThat(ProductRules.isValidDescription(" ".repeat(10))).isFalse();
		assertThat(ProductRules.isValidDescription("")).isFalse();
	}

	@DisplayName("대표 사진 주소는 다듬은 값이 https://로 시작하는 500자 이하여야 한다")
	@Test
	void isValidImageUrl_checksPrefixAndLength() {
		String prefix = "https://";
		assertThat(ProductRules.isValidImageUrl(prefix + "a".repeat(500 - prefix.length()))).isTrue();
		assertThat(ProductRules.isValidImageUrl(prefix + "a".repeat(501 - prefix.length()))).isFalse();
		assertThat(ProductRules.isValidImageUrl("http://example.com/a.png")).isFalse();
		assertThat(ProductRules.isValidImageUrl("HTTPS://example.com/a.png")).isFalse();
		assertThat(ProductRules.isValidImageUrl(" https://example.com/a.png")).isFalse();
	}

	@DisplayName("검색용으로 바꾸면 영문 대문자 A~Z만 소문자가 되고 악센트·전각·영문 밖의 대문자는 그대로다")
	@Test
	void toSearchName_lowersOnlyAsciiUppercase() {
		assertThat(ProductRules.toSearchName("SHIRT 셔츠")).isEqualTo("shirt 셔츠");
		assertThat(ProductRules.toSearchName("ΩMEGA")).isEqualTo("Ωmega");
		assertThat(ProductRules.toSearchName("CAFÉ")).isEqualTo("cafÉ");
		assertThat(ProductRules.toSearchName("ＡＢC")).isEqualTo("ＡＢc");
		assertThat(ProductRules.toSearchName("%_\\")).isEqualTo("%_\\");
	}
}
