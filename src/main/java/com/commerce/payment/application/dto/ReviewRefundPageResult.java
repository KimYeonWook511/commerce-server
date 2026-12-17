package com.commerce.payment.application.dto;

import java.util.List;

/**
 * 운영자 환불 대상 목록의 한 쪽.
 *
 * @param totalCount 운영자 환불 대상의 수
 * @param totalPages 페이지 수. 대상이 없으면 0이다
 */
public record ReviewRefundPageResult(
	long totalCount,
	int totalPages,
	List<ReviewRefundResult> refunds
) {
}
