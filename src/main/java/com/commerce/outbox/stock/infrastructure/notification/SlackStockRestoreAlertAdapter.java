package com.commerce.outbox.stock.infrastructure.notification;

import org.springframework.stereotype.Component;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.slack.SlackAlertSender;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 재고 복구 확인 안 됨 알림을 Slack으로 보낸다. 보내지 못하면 예외를 그대로 던진다 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SlackStockRestoreAlertAdapter implements StockRestoreAlertPort {

	private final SlackAlertSender sender;

	@Override
	public void notifyStockRestoreUnconfirmed(Long orderId, String eventId, String location, String reason,
		boolean deadLettered) {
		String text = "재고 복구가 확인되지 않았다\n주문 식별자: " + (orderId == null ? "읽지 못함(위치로 찾을 것)" : orderId)
			+ "\n이벤트 식별자: " + (eventId == null ? "읽지 못함" : eventId)
			+ "\n위치: " + location + "\n사유: " + reason
			+ "\nDLT: " + (deadLettered ? "남았다" : "남지 않았다(DLT를 끈 설정)")
			+ "\n재고가 돌아왔는지 확인되지 않았으니 손으로 재고를 맞추지 말 것";
		if (sender.send(OpsAlertKind.STOCK_RESTORE_UNCONFIRMED, text)) {
			log.info("Slack 알림 전송 key={} orderId={} eventId={} location={}",
				OpsAlertKind.STOCK_RESTORE_UNCONFIRMED.key(), orderId, eventId, location);
		}
	}
}
