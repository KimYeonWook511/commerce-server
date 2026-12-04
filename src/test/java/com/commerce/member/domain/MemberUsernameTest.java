package com.commerce.member.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MemberUsernameTest {

	@DisplayName("앞뒤의 공백만 떼고 가운데 공백과 대소문자는 그대로 둔다")
	@Test
	void normalize_whenSpacesAround_stripOnlyOuterSpaces() {
		assertThat(MemberUsername.normalize("  Hong Gil ")).isEqualTo("Hong Gil");
		assertThat(MemberUsername.normalize("\tname")).isEqualTo("\tname");
	}

	@DisplayName("빈 이름, 공백뿐인 이름, 13자 이름은 통과하지 못한다")
	@ParameterizedTest
	@ValueSource(strings = {"", "   ", "가나다라마바사아자차카타파"})
	void isValid_whenEmptyBlankOrTooLong_returnFalse(String rawValue) {
		assertThat(MemberUsername.isValid(rawValue)).isFalse();
	}

	@DisplayName("앞뒤 공백을 떼면 12자인 이름은 통과한다")
	@Test
	void isValid_when12CharactersAfterStrippingSpaces_returnTrue() {
		String username = "가나다라마바사아자차카타";

		assertThat(username).hasSize(12);
		assertThat(MemberUsername.isValid("  " + username + " ")).isTrue();
		assertThat(MemberUsername.from("  " + username + " ").getValue()).isEqualTo(username);
	}

	@DisplayName("null이면 예외 없이 통과하지 못한다")
	@Test
	void isValid_whenNull_returnFalse() {
		assertThat(MemberUsername.isValid(null)).isFalse();
	}

	@DisplayName("다듬어도 길이를 어기는 값으로 만들면 받은 값을 메시지에 싣지 않고 예외를 던진다")
	@Test
	void from_whenInvalid_throwExceptionWithoutValue() {
		assertThatThrownBy(() -> MemberUsername.from("secretsecret1"))
			.isInstanceOf(IllegalArgumentException.class)
			.message().doesNotContain("secret");
	}
}
