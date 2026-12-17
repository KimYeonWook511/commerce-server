package com.commerce.payment.domain.repository;

import java.time.LocalDateTime;

import com.commerce.payment.domain.RefundBasis;
import com.commerce.payment.domain.RefundStatus;

/**
 * 환불 배치가 이번 차례에 집을 대상. 집기가 고를 때 본 값과 지금 행을 대조하므로 그 값만 담는다.
 *
 * @param id              집을 환불의 식별자
 * @param status          고를 때 본 상태
 * @param attemptSeq      고를 때 본 시도 번호
 * @param reconcileCount  고를 때 본 대사 횟수
 * @param lastRequestedAt 고를 때 본 마지막으로 보낸 시각
 */
public record RefundTarget(
	Long id,
	RefundStatus status,
	int attemptSeq,
	int reconcileCount,
	LocalDateTime lastRequestedAt
) {

	/** 환불 배치가 고르는 행은 운영자 환불이 집지 않은 행이라 운영자 환불 시작 시각이 비어 있다 */
	public RefundBasis basis() {
		return new RefundBasis(status, attemptSeq, reconcileCount, lastRequestedAt, null);
	}
}
