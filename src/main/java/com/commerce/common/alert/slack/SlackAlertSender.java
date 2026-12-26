package com.commerce.common.alert.slack;

import org.springframework.stereotype.Component;

import com.commerce.common.alert.OpsAlertKind;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 운영자 알림을 알림 종류의 Slack webhook으로 보낸다. 부른 스레드에서 동기로 보내고, 실패하면
 * {@link SlackWebhookException}을 그대로 던진다.
 *
 * <p>종류의 주소가 비어 있으면 보내지 않고 보낼 문구를 WARN 로그로 남긴다. 운영이 아닌 프로필은 이렇게 동작한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SlackAlertSender {

	private final SlackAlertProperties properties;
	private final SlackWebhookClient client;

	/** 주소가 비어 있어 보내지 않았으면 false */
	public boolean send(OpsAlertKind kind, String plainText) {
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
