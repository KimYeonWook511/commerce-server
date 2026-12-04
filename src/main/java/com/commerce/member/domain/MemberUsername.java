package com.commerce.member.domain;

import java.util.Objects;

/** 앞뒤의 U+0020만 떼고 1~12자를 통과한 회원 이름. */
public final class MemberUsername {

	public static final int MAX_LENGTH = 12;

	private final String value;

	private MemberUsername(String value) {
		this.value = value;
	}

	/**
	 * 받은 값을 다듬은 뒤 길이를 통과하면 만든다. 통과하지 못하면 호출한 쪽의 잘못이다.
	 * 메시지에 받은 값을 싣지 않는다.
	 */
	public static MemberUsername from(String rawValue) {
		if (!isValid(rawValue)) {
			throw new IllegalArgumentException("Member username is not valid.");
		}
		return new MemberUsername(normalize(rawValue));
	}

	public static String normalize(String rawValue) {
		Objects.requireNonNull(rawValue, "Member username is required.");
		return MemberText.stripSpaces(rawValue);
	}

	/** 다듬은 값이 1~12자인지 예외 없이 판정한다. null이면 false다. */
	public static boolean isValid(String rawValue) {
		if (rawValue == null) {
			return false;
		}
		String normalized = normalize(rawValue);
		return !normalized.isEmpty() && normalized.length() <= MAX_LENGTH;
	}

	public String getValue() {
		return value;
	}

	@Override
	public boolean equals(Object o) {
		return o instanceof MemberUsername other && value.equals(other.value);
	}

	@Override
	public int hashCode() {
		return value.hashCode();
	}
}
