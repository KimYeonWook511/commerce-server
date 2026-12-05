package com.commerce.payment.infrastructure.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayName("Slack 알림 설정 등록")
class SlackNotificationConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(SlackNotificationConfig.class, SlackNotificationAdapter.class);

	@DisplayName("제한 시간을 따로 주지 않으면 연결 2초, 읽기 3초다")
	@Test
	void bind_whenTimeoutUnset_usesTwoSecondConnectAndThreeSecondRead() {
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.run(context -> {
				SlackNotificationProperties.Timeout timeout = context.getBean(SlackNotificationProperties.class).timeout();
				assertThat(timeout.connect()).isEqualTo(Duration.ofSeconds(2));
				assertThat(timeout.read()).isEqualTo(Duration.ofSeconds(3));
			});
	}

	@DisplayName("webhook이 읽기 제한 시간 안에 답하지 않으면 그 시간이 지난 뒤 전송 실패 예외가 난다")
	@Test
	void send_whenWebhookSilent_failsAfterReadTimeout() throws IOException {
		Duration readTimeout = Duration.ofMillis(300);
		try (FakeSlackWebhook webhook = new FakeSlackWebhook()) {
			webhook.neverRespond();
			runner.withPropertyValues(
					"payment.notification.slack.webhooks.manual-review=" + webhook.url(),
					"payment.notification.slack.timeout.read=" + readTimeout.toMillis() + "ms")
				.run(context -> {
					SlackNotificationAdapter adapter = context.getBean(SlackNotificationAdapter.class);
					Duration connectTimeout = context.getBean(SlackNotificationProperties.class).timeout().connect();

					long startedAt = System.nanoTime();
					assertThatThrownBy(() -> adapter.notifyManualReviewRequired(10L, "P-1", "확인 중으로 1시간이 지났다"))
						.isInstanceOf(SlackWebhookException.class)
						.hasMessageNotContaining(FakeSlackWebhook.SECRET);
					Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

					assertThat(elapsed).isGreaterThanOrEqualTo(readTimeout);
					assertThat(elapsed).isLessThanOrEqualTo(connectTimeout.plus(readTimeout));
				});
		}
	}
}
