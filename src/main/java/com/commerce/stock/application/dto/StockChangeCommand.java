package com.commerce.stock.application.dto;

import com.commerce.stock.domain.StockChangeReason;

import lombok.Builder;

/**
 * 운영자의 늘리기·줄이기.
 *
 * @param productId      상품 번호. 경로의 번호가 양의 정수가 아니면 null이다
 * @param quantityChange 늘리기면 양수, 줄이기면 음수
 * @param memo           다듬은 메모. 없으면 null이다
 */
@Builder
public record StockChangeCommand(
	Long operatorMemberId,
	String idempotencyKey,
	Long productId,
	int quantityChange,
	StockChangeReason reason,
	String memo
) {
}
