package com.commerce.payment.infrastructure.notification;

import java.time.LocalDateTime;

import org.springframework.stereotype.Component;

import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.infrastructure.notification.SlackNotificationProperties.AlertKind;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 운영자 알림을 알림 종류 키의 Slack webhook으로 보낸다. 부른 스레드에서 동기로 보내고, 실패하면
 * {@link SlackWebhookException}을 그대로 던진다. 부르는 쪽이 실패를 받아야 다음 주기에 다시 보낸다.
 *
 * <p>키의 주소가 비어 있으면 보내지 않고 보낼 문구를 WARN 로그로 남긴다. 운영이 아닌 프로필은 이렇게 동작한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SlackNotificationAdapter implements NotificationPort, StockRestoreAlertPort {

	private final SlackNotificationProperties properties;
	private final SlackWebhookClient client;

	@Override
	public void notifyManualReviewRequired(Long orderId, String paymentNumber, String reason) {
		String text = "수동 검토가 필요하다\n주문 식별자: " + orderId + "\n결제 번호: " + paymentNumber + "\n사유: " + reason;
		if (send(AlertKind.MANUAL_REVIEW, text)) {
			log.info("Slack 알림 전송 key={} orderId={} paymentNumber={}",
				AlertKind.MANUAL_REVIEW.key(), orderId, paymentNumber);
		}
	}

	@Override
	public void notifyReconcileBacklog(String subject, int targetCount, int threshold) {
		String text = "대사가 밀렸다\n대상: " + subject + "\n대상 수: " + targetCount + "\n임계: " + threshold;
		if (send(AlertKind.RECONCILE_BACKLOG, text)) {
			log.info("Slack 알림 전송 key={} subject={} targetCount={}",
				AlertKind.RECONCILE_BACKLOG.key(), subject, targetCount);
		}
	}

	@Override
	public void notifyPgAuthFailure(String pgCode, LocalDateTime firstFailedAt) {
		String text = "결제사 인증 실패가 이어진다\n결제사 코드: " + pgCode + "\n처음 받은 시각: " + firstFailedAt
			+ "\n결제사 시크릿 키 설정을 확인해야 한다";
		if (send(AlertKind.MANUAL_REVIEW, text)) {
			log.info("Slack 알림 전송 key={} pgCode={}", AlertKind.MANUAL_REVIEW.key(), pgCode);
		}
	}

	@Override
	public void notifyRefundCompleted(Long orderId, String paymentNumber, String refundKey) {
		String text = "환불이 결제사에서 두 번 취소된 채 완료됐다\n주문 식별자: " + orderId + "\n결제 번호: " + paymentNumber
			+ "\n환불 키: " + refundKey + "\n구매자에게서 한 번 몫을 돌려받아야 한다";
		if (send(AlertKind.MANUAL_REVIEW, text)) {
			log.info("Slack 알림 전송 key={} orderId={} paymentNumber={} refundKey={}",
				AlertKind.MANUAL_REVIEW.key(), orderId, paymentNumber, refundKey);
		}
	}

	@Override
	public void notifyStockRestoreUnconfirmed(Long orderId, String eventId, String location, String reason,
		boolean deadLettered) {
		String text = "재고 복구가 확인되지 않았다\n주문 식별자: " + (orderId == null ? "읽지 못함(위치로 찾을 것)" : orderId)
			+ "\n이벤트 식별자: " + (eventId == null ? "읽지 못함" : eventId)
			+ "\n위치: " + location + "\n사유: " + reason
			+ "\nDLT: " + (deadLettered ? "남았다" : "남지 않았다(DLT를 끈 설정)")
			+ "\n재고가 돌아왔는지 확인되지 않았으니 손으로 재고를 맞추지 말 것";
		if (send(AlertKind.MANUAL_REVIEW, text)) {
			log.info("Slack 알림 전송 key={} orderId={} eventId={} location={}",
				AlertKind.MANUAL_REVIEW.key(), orderId, eventId, location);
		}
	}

	/** 주소가 비어 있어 보내지 않았으면 false */
	private boolean send(AlertKind kind, String plainText) {
		String text = escapeForSlack(plainText);
		if (properties.isWebhookUrlBlank(kind)) {
			log.warn("Slack 주소가 없어 알림을 보내지 않음 key={} text={}", kind.key(), text);
			return false;
		}
		client.send(kind.key(), properties.webhookUrl(kind), text);
		return true;
	}

	/** Slack은 text의 {@code & < >}를 제어 문자로 읽는다. 그대로 두면 {@code <!channel>} 같은 값이 채널 전체를 부른다. */
	private static String escapeForSlack(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
