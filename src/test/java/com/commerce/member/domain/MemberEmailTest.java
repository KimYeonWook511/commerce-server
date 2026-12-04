package com.commerce.member.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MemberEmailTest {

	private static final String DOMAIN = "@example.com";

	@DisplayName("앞뒤의 공백만 떼고 ASCII 대문자만 소문자로 바꾼다")
	@Test
	void normalize_whenSpacesAndUpperCase_stripSpacesAndLowerAsciiOnly() {
		assertThat(MemberEmail.normalize("  Te St@Example.COM ")).isEqualTo("te st@example.com");
		assertThat(MemberEmail.normalize("ÀBC@x.com")).isEqualTo("Àbc@x.com");
	}

	@DisplayName("앞뒤의 탭 같은 제어 문자는 떼지 않는다")
	@Test
	void normalize_whenControlCharacterAround_keepIt() {
		assertThat(MemberEmail.normalize("\ttest@example.com\n")).isEqualTo("\ttest@example.com\n");
	}

	@DisplayName("이메일 형식이 아니면 통과하지 못한다")
	@ParameterizedTest
	@ValueSource(strings = {
		"not-an-email",
		"한글@example.com",
		"te st@example.com",
		"test@example",
		"@example.com",
		"test@",
		"te@st@example.com",
		"test@example.com\t",
		"",
		"   "
	})
	void isValid_whenNotEmailFormat_returnFalse(String rawValue) {
		assertThat(MemberEmail.isValid(rawValue)).isFalse();
	}

	@DisplayName("51자 이메일은 통과하지 못한다")
	@Test
	void isValid_when51Characters_returnFalse() {
		String email = "a".repeat(51 - DOMAIN.length()) + DOMAIN;

		assertThat(email).hasSize(51);
		assertThat(MemberEmail.isValid(email)).isFalse();
	}

	@DisplayName("앞뒤 공백을 떼면 50자인 이메일은 통과한다")
	@Test
	void isValid_when50CharactersAfterStrippingSpaces_returnTrue() {
		String email = "a".repeat(50 - DOMAIN.length()) + DOMAIN;

		assertThat(MemberEmail.isValid("  " + email + " ")).isTrue();
		assertThat(MemberEmail.from("  " + email + " ").getValue()).isEqualTo(email);
	}

	@DisplayName("null이면 예외 없이 통과하지 못한다")
	@Test
	void isValid_whenNull_returnFalse() {
		assertThat(MemberEmail.isValid(null)).isFalse();
	}

	@DisplayName("대소문자와 앞뒤 공백만 다른 이메일은 같은 값이 된다")
	@Test
	void from_whenOnlyCaseAndSpacesDiffer_createEqualValues() {
		assertThat(MemberEmail.from(" Test@Example.com ")).isEqualTo(MemberEmail.from("test@example.com"));
	}

	@DisplayName("다듬어도 형식을 어기는 값으로 만들면 받은 값을 메시지에 싣지 않고 예외를 던진다")
	@Test
	void from_whenInvalid_throwExceptionWithoutValue() {
		assertThatThrownBy(() -> MemberEmail.from("secret@example"))
			.isInstanceOf(IllegalArgumentException.class)
			.message().doesNotContain("secret");
	}
}
