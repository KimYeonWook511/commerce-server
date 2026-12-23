package com.commerce.stock.presentation.http.request;

import java.math.BigInteger;

/** 이력 조회의 페이지 번호. 한 페이지의 줄 수는 요청으로 바꿀 수 없어 읽지 않는다 */
public final class StockHistoryPageRequest {

	private StockHistoryPageRequest() {
	}

	/**
	 * 없으면 1이다. 없는 상품을 먼저 거부해야 해서 틀린 값은 거부하지 않고 null로 준다. 64비트를 넘는 페이지 번호는
	 * 틀린 값이 아니다.
	 */
	public static BigInteger readOrNull(String value) {
		if (value == null) {
			return BigInteger.ONE;
		}
		if (value.isEmpty() || !isAsciiDigits(value)) {
			return null;
		}
		BigInteger page = new BigInteger(value);
		return page.signum() < 1 ? null : page;
	}

	private static boolean isAsciiDigits(String value) {
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c < '0' || c > '9') {
				return false;
			}
		}
		return true;
	}
}
