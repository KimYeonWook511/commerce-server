package com.commerce.payment.domain;

import java.util.Objects;

/**
 * 운영자 환불이 결제사에 취소를 보내기 직전 확인의 결과.
 *
 * @param outcome          갈래
 * @param basis            보낼 때 뒤의 답 반영이 대조할 근거 값. 그 밖에는 없다
 * @param pgIdempotencyKey 보낼 때 실을 결제사 멱등 키. 그 밖에는 없다
 */
public record RetrySendPreparation(Outcome outcome, RefundBasis basis, String pgIdempotencyKey) {

	public enum Outcome {
		/** 보낸다고 남겼다 */
		PREPARED,
		/** 새 키로 보내야 하는데 마지막으로 보낸 지 보낸 뒤 유예가 지나지 않아 보내지 않는다 */
		RESEND_TOO_SOON,
		/** 근거가 지금 행과 달라 바꾸지 않았다. 그사이 다른 운영자 환불이 집었다 */
		STALE
	}

	static RetrySendPreparation prepared(RefundBasis basis, String pgIdempotencyKey) {
		return new RetrySendPreparation(Outcome.PREPARED, Objects.requireNonNull(basis),
			Objects.requireNonNull(pgIdempotencyKey));
	}

	static RetrySendPreparation of(Outcome outcome) {
		if (outcome == Outcome.PREPARED) {
			throw new IllegalArgumentException("보낸다고 남긴 결과에는 근거 값과 키가 있어야 한다");
		}
		return new RetrySendPreparation(outcome, null, null);
	}
}
