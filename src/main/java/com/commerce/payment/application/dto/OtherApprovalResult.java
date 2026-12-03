package com.commerce.payment.application.dto;

import com.commerce.payment.domain.policy.ApprovalDecision;

/**
 * 다른 결제 번호의 승인을 그 번호의 시도에 확정하고 이 시도를 실패로 끝낸 결과.
 *
 * @param otherDecision 그 번호의 시도에 대한 답. 그 번호의 시도가 없으면 변경 없음이다
 * @param thisFailed    이 시도를 실패로 바꿨나. 이미 끝난 시도였으면 거짓이다
 */
public record OtherApprovalResult(
	ApprovalDecision otherDecision,
	boolean thisFailed
) {
}
