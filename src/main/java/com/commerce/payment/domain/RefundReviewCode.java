package com.commerce.payment.domain;

/**
 * 운영자 환불 대상으로 남아 있는 까닭. 운영자 환불 대상인지는 상태만 말하고, 이 값은 마지막으로 정해진 까닭이라
 * 결제사 취소로 완료돼도 지우지 않는다.
 *
 * <p>결제 종결 코드와 목록을 나눠 갖는다. 한 목록을 공유하면 값의 절반이 서로에게 의미가 없다.
 */
public enum RefundReviewCode {

	/** 결제사가 취소 기한이 지났다고 답했다. 돈은 안 나갔고 다른 수단으로 돌려줘야 한다 */
	CANCEL_DEADLINE_EXPIRED(RefundReviewReason.PG_REJECTED),
	/** 결제사가 이 결제는 취소·부분취소할 수 없다고 답했다. 돈은 안 나갔다 */
	CANCEL_NOT_ALLOWED(RefundReviewReason.PG_REJECTED),
	/** 결제사가 환불을 거절했으니 결제사에 문의하라고 답했다 */
	PG_REFUND_REJECTED(RefundReviewReason.PG_REJECTED),
	/** 이 환불의 표시가 붙은 끝난 결제사 취소의 금액이 환불 금액과 다르다. 결제사 상점관리자와 대조해야 한다 */
	PG_CANCEL_AMOUNT_MISMATCH(RefundReviewReason.NOT_COMPLETED),
	/** 열린 때부터 1시간 안에 완료되지 않았다 */
	UNSETTLED_TOO_LONG(RefundReviewReason.NOT_COMPLETED),
	/**
	 * 조회에 이 환불의 결제사 취소가 없고 다른 경로로 취소돼 이 환불 금액을 더 취소할 수 없다. 돈은 이 환불로
	 * 나가지 않았다
	 */
	REFUNDABLE_AMOUNT_EXCEEDED(RefundReviewReason.NOT_COMPLETED),
	/** 운영자 환불의 조회가 답을 받지 못했다. 인증 실패도 여기 든다 */
	PG_LOOKUP_UNANSWERED(RefundReviewReason.NOT_COMPLETED),
	/** 운영자 환불의 조회에 이 환불의 표시가 붙은 끝나지 않은 취소가 있다 */
	PG_CANCEL_NOT_DONE(RefundReviewReason.NOT_COMPLETED),
	/** 운영자 환불의 조회에 서버가 보내지 않은 취소가 있다 */
	FOREIGN_CANCEL_EXISTS(RefundReviewReason.NOT_COMPLETED),
	/** 운영자 환불로 보낸 취소의 결과를 모른다 */
	PG_CANCEL_UNDETERMINED(RefundReviewReason.NOT_COMPLETED),
	/** 새 키로 보내야 하는데 마지막으로 보낸 지 보낸 뒤 유예가 지나지 않았다 */
	RESEND_TOO_SOON(RefundReviewReason.NOT_COMPLETED);

	private final RefundReviewReason reason;

	RefundReviewCode(RefundReviewReason reason) {
		this.reason = reason;
	}

	/** 이 까닭으로 운영자 환불 대상인 이유. 결제사가 취소될 수 없다고 답한 까닭만 결제사 거절이다 */
	public RefundReviewReason reason() {
		return reason;
	}
}
