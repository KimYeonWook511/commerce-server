package com.commerce.order.domain;

/** 주문을 어디서 시작했는지. 주문 생성에 실려 온 값을 그대로 저장하고 만든 뒤 바뀌지 않는다 */
public enum OrderSource {
	CART,
	DIRECT
}
