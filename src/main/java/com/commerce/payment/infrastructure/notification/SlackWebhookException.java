package com.commerce.payment.infrastructure.notification;

/**
 * Slack으로 알림을 보내지 못했다. 로그에서 타입 이름만으로 Slack 전송 실패를 가려내려고 따로 둔다.
 *
 * <p>메시지에 webhook 주소를 싣지 않고 cause도 붙이지 않는다. 원래 예외의 메시지에 주소가 들어 있다.
 */
public class SlackWebhookException extends RuntimeException {

	public SlackWebhookException(String message) {
		super(message);
	}
}
