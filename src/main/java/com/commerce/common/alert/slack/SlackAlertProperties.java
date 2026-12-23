package com.commerce.common.alert.slack;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.SNIHostName;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import com.commerce.common.alert.OpsAlertKind;

/**
 * Slack으로 운영자 알림을 보내는 데 필요한 설정. 문자열로 찍어도 webhook 주소가 나오지 않는다.
 *
 * @param webhooks            알림 종류 키마다의 webhook 주소. 같은 주소를 여러 키에 넣으면 한 채널로 모인다
 * @param timeout             제한 시간
 * @param requireAllWebhooks  켜면 주소가 비었거나 보낼 수 없는 형식인 키가 하나라도 있을 때 서버가 뜨지 않는다. 운영 프로필만 켠다
 */
@ConfigurationProperties("ops-alert.slack")
public record SlackAlertProperties(
	@DefaultValue Webhooks webhooks,
	@DefaultValue Timeout timeout,
	@DefaultValue("false") boolean requireAllWebhooks
) {

	/**
	 * 검사는 설정 묶음 전체의 생성자에 둔다. 여기서 실패해야 Spring Boot의 기동 실패 보고에 예외 메시지만 실리고 주소가
	 * 실리지 않는다.
	 */
	public SlackAlertProperties {
		if (requireAllWebhooks) {
			List<String> blankKeys = Arrays.stream(OpsAlertKind.values())
				.filter(webhooks::isUrlBlank)
				.map(OpsAlertKind::key)
				.toList();
			List<String> malformedKeys = Arrays.stream(OpsAlertKind.values())
				.filter(kind -> !webhooks.isUrlBlank(kind) && !isSendableHttpsUrl(webhooks.url(kind)))
				.map(OpsAlertKind::key)
				.toList();
			if (!blankKeys.isEmpty() || !malformedKeys.isEmpty()) {
				throw new IllegalStateException(unusableKeysMessage(blankKeys, malformedKeys));
			}
		}
	}

	/**
	 * 보내는 쪽({@link URI#create}와 JDK {@code HttpClient})이 거절하지 않을 https 주소인지 본다. 검사 중 난 예외의
	 * 메시지에는 주소나 호스트가 들어 있을 수 있어 판단에만 쓰고 버린다.
	 */
	private static boolean isSendableHttpsUrl(String url) {
		URI uri;
		try {
			uri = URI.create(url);
		} catch (IllegalArgumentException ex) {
			return false;
		}
		if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
			return false;
		}
		int port = uri.getPort();
		if (port != -1 && (port < 1 || port > 65535)) {
			return false;
		}
		return isUsableTlsServerName(uri.getHost());
	}

	/** JDK가 https로 보낼 때 하는 호스트 이름 검사와 같은 클래스로 본다. IPv6 주소는 JDK도 이 검사를 하지 않는다 */
	private static boolean isUsableTlsServerName(String host) {
		if (host.startsWith("[")) {
			return true;
		}
		try {
			new SNIHostName(host);
			return true;
		} catch (IllegalArgumentException ex) {
			return false;
		}
	}

	private static String unusableKeysMessage(List<String> blankKeys, List<String> malformedKeys) {
		List<String> parts = new ArrayList<>();
		if (!blankKeys.isEmpty()) {
			parts.add("주소가 비어 있는 키 " + blankKeys);
		}
		if (!malformedKeys.isEmpty()) {
			parts.add("주소 형식이 틀린 키 " + malformedKeys);
		}
		return "Slack webhook 주소를 쓸 수 없는 알림 종류 키가 있다: " + String.join(", ", parts);
	}

	public record Webhooks(
		String manualReview,
		String refundDoubleCanceled,
		String pgAuthFailure,
		String reconcileBacklog,
		String stockRestoreUnconfirmed,
		String stockRestorePublishFailure,
		String serverError,
		String scheduledJobFailure,
		String loginStoreFailure
	) {

		public String url(OpsAlertKind kind) {
			return switch (kind) {
				case MANUAL_REVIEW -> manualReview;
				case REFUND_DOUBLE_CANCELED -> refundDoubleCanceled;
				case PG_AUTH_FAILURE -> pgAuthFailure;
				case RECONCILE_BACKLOG -> reconcileBacklog;
				case STOCK_RESTORE_UNCONFIRMED -> stockRestoreUnconfirmed;
				case STOCK_RESTORE_PUBLISH_FAILURE -> stockRestorePublishFailure;
				case SERVER_ERROR -> serverError;
				case SCHEDULED_JOB_FAILURE -> scheduledJobFailure;
				case LOGIN_STORE_FAILURE -> loginStoreFailure;
			};
		}

		/** 값이 없거나 공백뿐이면 비어 있다 */
		public boolean isUrlBlank(OpsAlertKind kind) {
			String url = url(kind);
			return url == null || url.isBlank();
		}

		@Override
		public String toString() {
			return "Webhooks[***]";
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

	public String webhookUrl(OpsAlertKind kind) {
		return webhooks.url(kind);
	}

	public boolean isWebhookUrlBlank(OpsAlertKind kind) {
		return webhooks.isUrlBlank(kind);
	}

	@Override
	public String toString() {
		return "SlackAlertProperties[webhooks=" + webhooks + ", timeout=" + timeout
			+ ", requireAllWebhooks=" + requireAllWebhooks + "]";
	}
}
