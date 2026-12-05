package com.commerce.payment.infrastructure.notification;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Slack으로 운영자 알림을 보내는 데 필요한 설정. 문자열로 찍어도 webhook 주소가 나오지 않는다.
 *
 * @param webhooks            알림 종류 키마다의 webhook 주소. 같은 주소를 여러 키에 넣으면 한 채널로 모인다
 * @param timeout             제한 시간
 * @param requireAllWebhooks  켜면 주소가 빈 키가 하나라도 있을 때 서버가 뜨지 않는다. 운영 프로필만 켠다
 */
@ConfigurationProperties("payment.notification.slack")
public record SlackNotificationProperties(
	@DefaultValue Webhooks webhooks,
	@DefaultValue Timeout timeout,
	@DefaultValue("false") boolean requireAllWebhooks
) {

	public SlackNotificationProperties {
		if (requireAllWebhooks) {
			List<String> blankKeys = Arrays.stream(AlertKind.values())
				.filter(webhooks::isUrlBlank)
				.map(AlertKind::key)
				.toList();
			if (!blankKeys.isEmpty()) {
				throw new IllegalStateException("Slack webhook 주소가 비어 있는 알림 종류 키가 있다: " + blankKeys);
			}
		}
	}

	/** 알림을 어느 webhook 주소로 보낼지 고르는 이름 */
	public enum AlertKind {
		MANUAL_REVIEW("manual-review"),
		RECONCILE_BACKLOG("reconcile-backlog");

		private final String key;

		AlertKind(String key) {
			this.key = key;
		}

		public String key() {
			return key;
		}
	}

	public record Webhooks(String manualReview, String reconcileBacklog) {

		public String url(AlertKind kind) {
			return switch (kind) {
				case MANUAL_REVIEW -> manualReview;
				case RECONCILE_BACKLOG -> reconcileBacklog;
			};
		}

		/** 값이 없거나 공백뿐이면 비어 있다 */
		public boolean isUrlBlank(AlertKind kind) {
			String url = url(kind);
			return url == null || url.isBlank();
		}

		@Override
		public String toString() {
			return "Webhooks[manualReview=***, reconcileBacklog=***]";
		}
	}

	/**
	 * @param connect 연결 제한 시간
	 * @param read    읽기 제한 시간
	 */
	public record Timeout(
		@DefaultValue("2s") Duration connect,
		@DefaultValue("3s") Duration read
	) {
	}

	public String webhookUrl(AlertKind kind) {
		return webhooks.url(kind);
	}

	public boolean isWebhookUrlBlank(AlertKind kind) {
		return webhooks.isUrlBlank(kind);
	}

	@Override
	public String toString() {
		return "SlackNotificationProperties[webhooks=" + webhooks + ", timeout=" + timeout
			+ ", requireAllWebhooks=" + requireAllWebhooks + "]";
	}
}
