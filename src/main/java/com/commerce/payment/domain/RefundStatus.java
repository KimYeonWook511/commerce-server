package com.commerce.payment.domain;

/**
 * 환불 사건의 생명주기. 모든 상태가 한도 계산에 더해진다 — 미결인 사건의 몫을 풀어 주면 아직 돈이
 * 안 돌아갔는데 새 환불이 끼어든다.
 *
 * <p>실패로 끝나는 종착이 없다. 주문이 취소됐으면 돈은 돌아가야 하므로 "환불하지 않기로 한다"는
 * 선택지가 없고, 종착은 {@code SUCCEEDED} 하나다. {@code MANUAL_REVIEW}는 종착이 아니라 서버가 더 보내지
 * 않는다는 사실만 뜻하며, 사람이 처리인지는 이 상태만 말한다.
 */
public enum RefundStatus {

	/** 멱등키를 들고 다음 호출을 기다림. 아직 안 나갔음이 확실하다 */
	READY,
	/** 결제사를 호출하고 응답 대기 */
	IN_PROGRESS,
	/** 결과를 모름. 왜 모르는지는 보류한 답이 말한다 */
	UNKNOWN,
	/** 환불 완료. 여기서 나가는 전이는 없다 */
	SUCCEEDED,
	/** 사람이 처리한다. 새 취소를 보내지 않고, 결제사 취소가 확인되거나 운영자가 완료로 기록해야 나간다 */
	MANUAL_REVIEW;

	/** 돈이 돌아갔다. 그 밖의 상태는 운영자 환불 대상도 포함해 모두 환불 진행 중이다 */
	public boolean isCompleted() {
		return this == SUCCEEDED;
	}
}
