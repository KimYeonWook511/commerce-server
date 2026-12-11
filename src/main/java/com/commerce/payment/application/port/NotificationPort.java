package com.commerce.payment.application.port;

import java.time.LocalDateTime;

import com.commerce.payment.domain.RefundReviewCode;

/**
 * 자동으로는 풀리지 않는 일을 사람에게 알린다.
 *
 * <p>회원 식별자를 받지 않는다. 결제 키가 어긋난 자리는 서로 다른 두 회원의 값이 동시에 손에 있는
 * 유일한 지점이라, 그 자리에서 회원을 담으면 누구의 것인지 단정할 수 없는 값을 남기게 된다.
 */
public interface NotificationPort {

	void notifyManualReviewRequired(Long orderId, String paymentNumber, String reason);

	/**
	 * 한 회차의 대사 대상이 너무 많다는 것을 알린다. 대상을 개수로 자르지 않으므로 밀렸다는 사실은 이
	 * 알림으로만 드러난다.
	 *
	 * @param subject     무엇이 밀렸나
	 * @param targetCount 이번 회차의 대상 수
	 * @param threshold   이 수를 넘으면 밀린 것으로 보기로 한 값
	 */
	void notifyReconcileBacklog(String subject, int targetCount, int threshold);

	/**
	 * 결제사가 시크릿 키 인증에 실패했다고 답한 것을 알린다. 인증은 상점 전체에 걸려 고칠 때까지 모든 결제사
	 * 호출이 같은 답을 받는다. 결제 키·시크릿 키·결제사 응답 원본은 받지 않는다.
	 *
	 * @param pgCode        결제사가 준 오류 코드
	 * @param firstFailedAt 이어지는 인증 실패를 처음 받은 시각
	 */
	void notifyPgAuthFailure(String pgCode, LocalDateTime firstFailedAt);

	/**
	 * 결제사 취소로 완료된 환불 중 운영자가 돌려받을 몫이 있을 수 있는 것을 알린다. 사람이 처리를 거쳤으면 운영자가
	 * 이미 직접 돌려줬을 수 있고, 결제사에서 두 번 취소됐으면 한 번 몫이 더 나갔다. 해당하는 안내를 모두 싣는다.
	 *
	 * @param reviewCode      사람이 처리로 간 까닭. 거치지 않았으면 비어 있다
	 * @param duplicateCancel 결제사에서 두 번 취소됐나
	 */
	void notifyRefundCompleted(
		Long orderId,
		String paymentNumber,
		String refundKey,
		RefundReviewCode reviewCode,
		boolean duplicateCancel
	);
}
