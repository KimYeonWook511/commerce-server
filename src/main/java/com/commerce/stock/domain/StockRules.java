package com.commerce.stock.domain;

import java.math.BigInteger;

/**
 * 운영자가 재고를 바꿀 때의 값 규칙. 요청을 읽는 쪽과 {@link StockHistory}가 같은 규칙을 쓴다.
 *
 * <p>메모의 공백은 U+0020 하나뿐이고 글자 수는 UTF-16 코드 단위로 센다.
 */
public final class StockRules {

	/** 운영자의 늘리기가 넘게 할 수 없는 재고 수량. 주문으로 돌아오는 재고는 따지지 않는다 */
	public static final int OPERATOR_LIMIT = 1_000_000;
	public static final int CHANGE_QUANTITY_MIN = 1;
	public static final int CHANGE_QUANTITY_MAX = 10_000;
	public static final int MEMO_MAX_LENGTH = 100;
	public static final int IDEMPOTENCY_KEY_MAX_LENGTH = 64;

	private static final char SPACE = ' ';
	private static final BigInteger CHANGE_QUANTITY_MIN_VALUE = BigInteger.valueOf(CHANGE_QUANTITY_MIN);
	private static final BigInteger CHANGE_QUANTITY_MAX_VALUE = BigInteger.valueOf(CHANGE_QUANTITY_MAX);

	private StockRules() {
	}

	public static boolean isValidChangeQuantity(BigInteger quantity) {
		return quantity != null
			&& quantity.compareTo(CHANGE_QUANTITY_MIN_VALUE) >= 0
			&& quantity.compareTo(CHANGE_QUANTITY_MAX_VALUE) <= 0;
	}

	/** 앞뒤의 U+0020만 뗀다. 탭·줄바꿈은 남긴다. null이거나 떼고 나서 비면 없는 메모인 null이다 */
	public static String normalizeMemo(String memo) {
		if (memo == null) {
			return null;
		}
		int start = 0;
		int end = memo.length();
		while (start < end && memo.charAt(start) == SPACE) {
			start++;
		}
		while (end > start && memo.charAt(end - 1) == SPACE) {
			end--;
		}
		return start == end ? null : memo.substring(start, end);
	}

	/** 다듬은 메모로 묻는다. 없는 메모도 된다 */
	public static boolean isValidMemo(String normalizedMemo) {
		return normalizedMemo == null || normalizedMemo.length() <= MEMO_MAX_LENGTH;
	}

	public static boolean isValidIdempotencyKey(String idempotencyKey) {
		return idempotencyKey != null
			&& !idempotencyKey.isEmpty()
			&& idempotencyKey.length() <= IDEMPOTENCY_KEY_MAX_LENGTH;
	}
}
