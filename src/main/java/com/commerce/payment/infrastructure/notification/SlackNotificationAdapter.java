package com.commerce.payment.infrastructure.notification;

import java.time.LocalDateTime;

import org.springframework.stereotype.Component;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.slack.SlackAlertSender;
import com.commerce.payment.application.port.NotificationPort;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 결제의 운영자 알림을 Slack으로 보낸다. 보내지 못하면 예외를 그대로 던진다. 부르는 쪽이 실패를 받아야 다음 주기에
 * 다시 보낸다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SlackNotificationAdapter implements NotificationPort {

	private final SlackAlertSender sender;

	@Override
	public void notifyManualReviewRequired(Long orderId, String paymentNumber, String reason) {
		String text = "수동 검토가 필요하다\n주문 식별자: " + orderId + "\n결제 번호: " + paymentNumber + "\n사유: " + reason;
		if (sender.send(OpsAlertKind.MANUAL_REVIEW, text)) {
			log.info("Slack 알림 전송 key={} orderId={} paymentNumber={}",
				OpsAlertKind.MANUAL_REVIEW.key(), orderId, paymentNumber);
		}
	}

	@Override
	public void notifyReconcileBacklog(String subject, int targetCount, int threshold) {
		String text = "대사가 밀렸다\n대상: " + subject + "\n대상 수: " + targetCount + "\n임계: " + threshold;
		if (sender.send(OpsAlertKind.RECONCILE_BACKLOG, text)) {
			log.info("Slack 알림 전송 key={} subject={} targetCount={}",
				OpsAlertKind.RECONCILE_BACKLOG.key(), subject, targetCount);
		}
	}

	@Override
	public void notifyPgAuthFailure(String pgCode, LocalDateTime firstFailedAt) {
		String text = "결제사 인증 실패가 이어진다\n결제사 코드: " + pgCode + "\n처음 받은 시각: " + firstFailedAt
			+ "\n결제사 시크릿 키 설정을 확인해야 한다";
		if (sender.send(OpsAlertKind.PG_AUTH_FAILURE, text)) {
			log.info("Slack 알림 전송 key={} pgCode={}", OpsAlertKind.PG_AUTH_FAILURE.key(), pgCode);
		}
	}

	@Override
	public void notifyRefundCompleted(Long orderId, String paymentNumber, String refundKey) {
		String text = "환불이 결제사에서 두 번 취소된 채 완료됐다\n주문 식별자: " + orderId + "\n결제 번호: " + paymentNumber
			+ "\n환불 키: " + refundKey + "\n구매자에게서 한 번 몫을 돌려받아야 한다";
		if (sender.send(OpsAlertKind.REFUND_DOUBLE_CANCELED, text)) {
			log.info("Slack 알림 전송 key={} orderId={} paymentNumber={} refundKey={}",
				OpsAlertKind.REFUND_DOUBLE_CANCELED.key(), orderId, paymentNumber, refundKey);
		}
	}
}
