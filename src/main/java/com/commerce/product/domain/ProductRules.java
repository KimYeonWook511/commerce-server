package com.commerce.product.domain;

import java.math.BigInteger;

/**
 * 상품 값의 규칙. 요청을 읽는 쪽과 {@link Product}가 같은 규칙을 쓴다.
 *
 * <p>공백은 U+0020 하나뿐이고 글자 수는 UTF-16 코드 단위로 센다.
 */
public final class ProductRules {

	public static final int NAME_MAX_LENGTH = 50;
	public static final int PRICE_MIN = 1;
	public static final int PRICE_MAX = 10_000_000;
	public static final int DESCRIPTION_MAX_LENGTH = 2_000;
	public static final int IMAGE_URL_MAX_LENGTH = 500;
	public static final String IMAGE_URL_PREFIX = "https://";

	private static final char SPACE = ' ';
	private static final BigInteger PRICE_MIN_VALUE = BigInteger.valueOf(PRICE_MIN);
	private static final BigInteger PRICE_MAX_VALUE = BigInteger.valueOf(PRICE_MAX);

	private ProductRules() {
	}

	/** 앞뒤의 U+0020만 뗀다. 탭·줄바꿈은 남긴다. null이면 null이다. */
	public static String trim(String value) {
		if (value == null) {
			return null;
		}
		int start = 0;
		int end = value.length();
		while (start < end && value.charAt(start) == SPACE) {
			start++;
		}
		while (end > start && value.charAt(end - 1) == SPACE) {
			end--;
		}
		return value.substring(start, end);
	}

	/** null이거나, 빈 문자열이거나, U+0020뿐이면 값이 없는 것이다. */
	public static boolean isAbsent(String value) {
		return value == null || trim(value).isEmpty();
	}

	/** 다듬은 값이고 1~50자여야 한다. */
	public static boolean isValidName(String name) {
		return name != null
			&& name.equals(trim(name))
			&& !name.isEmpty()
			&& name.length() <= NAME_MAX_LENGTH;
	}

	public static boolean isValidPrice(BigInteger price) {
		return price != null && price.compareTo(PRICE_MIN_VALUE) >= 0 && price.compareTo(PRICE_MAX_VALUE) <= 0;
	}

	/** 범위를 통과한 값만 int로 바꾼다. 범위 밖이면 {@link IllegalArgumentException}이다. */
	public static int toPrice(BigInteger price) {
		if (!isValidPrice(price)) {
			throw new IllegalArgumentException("Product price must be between 1 and 10000000.");
		}
		return price.intValueExact();
	}

	/** 값이 없는 설명은 이 판정에 오지 않고 null로 다룬다. 다듬지 않은 값 그대로 센다. */
	public static boolean isValidDescription(String description) {
		return !isAbsent(description) && description.length() <= DESCRIPTION_MAX_LENGTH;
	}

	/** 값이 없는 대표 사진 주소는 이 판정에 오지 않고 null로 다룬다. 다듬은 값이어야 한다. */
	public static boolean isValidImageUrl(String imageUrl) {
		return imageUrl != null
			&& imageUrl.equals(trim(imageUrl))
			&& imageUrl.startsWith(IMAGE_URL_PREFIX)
			&& imageUrl.length() <= IMAGE_URL_MAX_LENGTH;
	}

	/** 영문 대문자 A~Z만 소문자로 바꾼다. 악센트·전각·영문 밖의 대문자는 그대로 둔다. */
	public static String toSearchName(String value) {
		char[] chars = value.toCharArray();
		for (int i = 0; i < chars.length; i++) {
			if (chars[i] >= 'A' && chars[i] <= 'Z') {
				chars[i] = (char)(chars[i] + ('a' - 'A'));
			}
		}
		return new String(chars);
	}
}
