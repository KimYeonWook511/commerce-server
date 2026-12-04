package com.commerce.member.domain;

final class MemberText {

	private MemberText() {
	}

	/** 앞뒤의 U+0020만 뗀다. 제어 문자 같은 다른 공백 글자는 남긴다. */
	static String stripSpaces(String value) {
		int start = 0;
		int end = value.length();
		while (start < end && value.charAt(start) == ' ') {
			start++;
		}
		while (end > start && value.charAt(end - 1) == ' ') {
			end--;
		}
		return value.substring(start, end);
	}
}
