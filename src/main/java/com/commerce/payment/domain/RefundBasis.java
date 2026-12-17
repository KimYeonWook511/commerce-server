package com.commerce.payment.domain;

import java.time.LocalDateTime;

/**
 * 환불을 집거나 고를 때 본 행의 값. 조회나 결제사 답을 근거로 한 전이는 이 값이 지금 행과 같을 때만 한다 —
 * 다르면 그 근거를 만든 뒤 다른 흐름이 같은 환불을 바꾼 것이다.
 *
 * <p>시각은 DB 컬럼과 같은 마이크로초까지만 담는다. 더 잘게 담으면 저장했다 다시 읽은 행과 같지 않아 대조가
 * 늘 실패한다.
 *
 * @param retryStartedAt 운영자 환불 시작 시각. 운영자 환불 밖의 흐름에서는 늘 비어 있다
 */
public record RefundBasis(
	RefundStatus status,
	int attemptSeq,
	int reconcileCount,
	LocalDateTime lastRequestedAt,
	LocalDateTime retryStartedAt
) {
}
