package com.commerce.member.domain;

import java.util.Objects;

/**
 * 다듬고 형식을 통과한 회원 이메일. 다듬기는 앞뒤의 U+0020만 떼고 ASCII {@code A}~{@code Z}만 소문자로 바꾼다.
 * {@code String.trim()}·{@code toLowerCase()}는 제어 문자와 ASCII 밖 글자까지 바꾸므로 쓰지 않는다.
 */
public final class MemberEmail {

	public static final int MAX_LENGTH = 50;

	private final String value;

	private MemberEmail(String value) {
		this.value = value;
	}

	/**
	 * 받은 값을 다듬은 뒤 형식과 길이를 통과하면 만든다. 통과하지 못하면 호출한 쪽의 잘못이다.
	 * 메시지에 받은 값을 싣지 않는다.
	 */
	public static MemberEmail from(String rawValue) {
		if (!isValid(rawValue)) {
			throw new IllegalArgumentException("Member email is not valid.");
		}
		return new MemberEmail(normalize(rawValue));
	}

	public static String normalize(String rawValue) {
		Objects.requireNonNull(rawValue, "Member email is required.");
		String stripped = MemberText.stripSpaces(rawValue);
		StringBuilder lowered = new StringBuilder(stripped.length());
		for (int i = 0; i < stripped.length(); i++) {
			char c = stripped.charAt(i);
			lowered.append(c >= 'A' && c <= 'Z' ? (char)(c + ('a' - 'A')) : c);
		}
		return lowered.toString();
	}

	/** 다듬은 값이 형식과 1~50자를 지키는지 예외 없이 판정한다. null이면 false다. */
	public static boolean isValid(String rawValue) {
		if (rawValue == null) {
			return false;
		}
		String normalized = normalize(rawValue);
		if (normalized.isEmpty() || normalized.length() > MAX_LENGTH) {
			return false;
		}
		for (int i = 0; i < normalized.length(); i++) {
			char c = normalized.charAt(i);
			if (c < 0x21 || c > 0x7E) {
				return false;
			}
		}
		int at = normalized.indexOf('@');
		if (at <= 0 || at != normalized.lastIndexOf('@') || at == normalized.length() - 1) {
			return false;
		}
		return normalized.indexOf('.', at + 1) >= 0;
	}

	public String getValue() {
		return value;
	}

	@Override
	public boolean equals(Object o) {
		return o instanceof MemberEmail other && value.equals(other.value);
	}

	@Override
	public int hashCode() {
		return value.hashCode();
	}
}
