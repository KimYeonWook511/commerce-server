package com.commerce.payment.domain;

import java.util.Objects;

/**
 * 운영자 환불이 환불을 집으려 한 결과.
 *
 * @param outcome 갈래
 * @param basis   집었을 때 뒤의 전이가 대조할 근거 값. 그 밖에는 없다
 */
public record RetryClaim(Outcome outcome, RefundBasis basis) {

	public enum Outcome {
		/** 집었다. 결제사를 불러도 된다 */
		CLAIMED,
		/** 이미 완료된 환불이라 바꾸지 않았다 */
		ALREADY_SUCCEEDED,
		/** 아직 서버가 진행하는 환불이라 운영자 환불할 수 없다 */
		NOT_RETRYABLE,
		/** 다른 운영자 환불이 1분 안에 집어 둔 환불이라 바꾸지 않았다 */
		BUSY
	}

	static RetryClaim claimed(RefundBasis basis) {
		return new RetryClaim(Outcome.CLAIMED, Objects.requireNonNull(basis));
	}

	static RetryClaim of(Outcome outcome) {
		if (outcome == Outcome.CLAIMED) {
			throw new IllegalArgumentException("집은 결과에는 근거 값이 있어야 한다");
		}
		return new RetryClaim(outcome, null);
	}
}
