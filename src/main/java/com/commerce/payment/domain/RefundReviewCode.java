package com.commerce.payment.domain;

/**
 * 사람이 처리로 간 까닭. 사람이 처리인지는 상태만 말하고, 이 값은 그 까닭의 이력이라 결제사 취소로 완료돼도
 * 지우지 않는다.
 *
 * <p>결제 종결 코드와 목록을 나눠 갖는다. 한 목록을 공유하면 값의 절반이 서로에게 의미가 없다.
 */
public enum RefundReviewCode {

	/** 결제사가 취소 기한이 지났다고 답했다. 돈은 안 나갔고 다른 수단으로 돌려줘야 한다 */
	CANCEL_DEADLINE_EXPIRED,
	/** 결제사가 이 결제는 취소·부분취소할 수 없다고 답했다. 돈은 안 나갔다 */
	CANCEL_NOT_ALLOWED,
	/** 결제사가 환불을 거절했으니 결제사에 문의하라고 답했다 */
	PG_REFUND_REJECTED,
	/** 이 환불의 표시가 붙은 끝난 결제사 취소의 금액이 환불 금액과 다르다. 결제사 상점관리자와 대조해야 한다 */
	PG_CANCEL_AMOUNT_MISMATCH,
	/** 열린 때부터 1시간 안에 완료되지 않았다 */
	UNSETTLED_TOO_LONG,
	/**
	 * 조회에 이 환불의 결제사 취소가 없고 다른 경로로 취소돼 이 환불 금액을 더 취소할 수 없다. 돈은 이 환불로
	 * 나가지 않았다
	 */
	REFUNDABLE_AMOUNT_EXCEEDED
}
