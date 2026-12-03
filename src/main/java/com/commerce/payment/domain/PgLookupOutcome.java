package com.commerce.payment.domain;

/** 결제 키로 다시 확인한 답의 갈래 */
public enum PgLookupOutcome {

	/** 승인됐다 */
	APPROVED,
	/** 승인되지 않았고 더는 승인될 수 없다 */
	NOT_APPROVABLE,
	/** 승인되지 않았고 끝나지도 않았다 */
	NOT_FINISHED,
	/** 결제사가 그런 결제가 없다고 답했다 */
	NOT_FOUND,
	/** 결제사가 답하지 않았다. 다시 확인한 답이 아니며 아무것도 정하지 않는다 */
	UNANSWERED
}
