package com.commerce.payment.infrastructure.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.commerce.payment.infrastructure.notification.SlackNotificationProperties.AlertKind;

class SlackNotificationPropertiesTest {

	private static final String URL = "https://hooks.slack.example/services/T000/B000/secret-token";

	@DisplayName("설정을 문자열로 찍어도 webhook 주소가 나오지 않는다")
	@Test
	void toString_doesNotRevealWebhookUrls() {
		SlackNotificationProperties properties = propertiesWith(URL, URL);

		assertThat(properties.toString()).doesNotContain("secret-token");
	}

	@DisplayName("주소가 없거나 공백뿐이면 비어 있다고 본다")
	@Test
	void isWebhookUrlBlank_whenNullOrWhitespace_isTrue() {
		assertThat(propertiesWith(null, URL).isWebhookUrlBlank(AlertKind.MANUAL_REVIEW)).isTrue();
		assertThat(propertiesWith(" \t", URL).isWebhookUrlBlank(AlertKind.MANUAL_REVIEW)).isTrue();
		assertThat(propertiesWith(" \t", URL).isWebhookUrlBlank(AlertKind.RECONCILE_BACKLOG)).isFalse();
	}

	private static SlackNotificationProperties propertiesWith(String manualReview, String reconcileBacklog) {
		return new SlackNotificationProperties(
			new SlackNotificationProperties.Webhooks(manualReview, reconcileBacklog),
			new SlackNotificationProperties.Timeout(Duration.ofSeconds(2), Duration.ofSeconds(3)));
	}
}
