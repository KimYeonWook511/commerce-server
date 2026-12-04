package com.commerce.member.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MemberPasswordPolicyTest {

	@DisplayName("8자와 20자 비밀번호는 통과한다")
	@ParameterizedTest
	@ValueSource(strings = {"abcdefgh", "abcdefghijklmnopqrst"})
	void hasValidLength_whenBoundaryLength_returnTrue(String password) {
		assertThat(MemberPasswordPolicy.hasValidLength(password)).isTrue();
	}

	@DisplayName("7자와 21자 비밀번호는 통과하지 못한다")
	@ParameterizedTest
	@ValueSource(strings = {"abcdefg", "abcdefghijklmnopqrstu"})
	void hasValidLength_whenOutOfRange_returnFalse(String password) {
		assertThat(MemberPasswordPolicy.hasValidLength(password)).isFalse();
	}

	@DisplayName("앞뒤 공백도 다듬지 않고 글자로 센다")
	@Test
	void hasValidLength_whenSpacesAround_countSpaces() {
		assertThat(MemberPasswordPolicy.hasValidLength(" abcdef ")).isTrue();
		assertThat(MemberPasswordPolicy.hasValidLength(" abcdefghijklmnopqrs ")).isFalse();
	}

	@DisplayName("null이면 통과하지 못한다")
	@Test
	void hasValidLength_whenNull_returnFalse() {
		assertThat(MemberPasswordPolicy.hasValidLength(null)).isFalse();
	}
}
