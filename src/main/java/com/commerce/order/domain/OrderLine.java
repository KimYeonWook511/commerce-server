package com.commerce.order.domain;

/**
 * 주문을 만들 때의 한 줄 — 어느 상품을 얼마에 몇 개. 단가는 주문 생성을 처리할 때의 상품 가격이다.
 */
public record OrderLine(Long productId, int unitPrice, int quantity) {
}
