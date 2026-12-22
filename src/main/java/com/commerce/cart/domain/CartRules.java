package com.commerce.cart.domain;

import java.math.BigInteger;

/** 장바구니 값의 규칙. 요청을 읽는 쪽과 장바구니를 바꾸는 쪽이 같은 규칙을 쓴다 */
public final class CartRules {

	public static final int MIN_QUANTITY = 1;
	public static final int MAX_QUANTITY = 99;
	/** 한 장바구니의 상품 수가 이만큼이면 새 상품을 담지 않는다. 이미 넘은 장바구니는 그대로 둔다 */
	public static final int MAX_ITEMS = 20;

	private static final BigInteger MIN_QUANTITY_VALUE = BigInteger.valueOf(MIN_QUANTITY);
	private static final BigInteger MAX_QUANTITY_VALUE = BigInteger.valueOf(MAX_QUANTITY);

	private CartRules() {
	}

	public static boolean isValidQuantity(long quantity) {
		return quantity >= MIN_QUANTITY && quantity <= MAX_QUANTITY;
	}

	/** int로 줄이기 전에 본다. 줄인 뒤에 보면 4294967298이 2가 되어 통과한다 */
	public static boolean isValidQuantity(BigInteger quantity) {
		return quantity.compareTo(MIN_QUANTITY_VALUE) >= 0 && quantity.compareTo(MAX_QUANTITY_VALUE) <= 0;
	}
}
