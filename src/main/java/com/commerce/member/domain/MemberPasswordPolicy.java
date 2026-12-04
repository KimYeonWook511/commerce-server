package com.commerce.member.domain;

/** 비밀번호는 다듬지 않고 공백까지 그대로 센다. 저장하는 것은 해시뿐이라 값 객체가 아니라 판정만 둔다. */
public final class MemberPasswordPolicy {

	public static final int MIN_LENGTH = 8;
	public static final int MAX_LENGTH = 20;

	private MemberPasswordPolicy() {
	}

	/** null이면 false다. */
	public static boolean hasValidLength(String password) {
		return password != null && password.length() >= MIN_LENGTH && password.length() <= MAX_LENGTH;
	}
}
