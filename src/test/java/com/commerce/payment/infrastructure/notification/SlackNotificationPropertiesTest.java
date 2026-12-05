package com.commerce.payment.infrastructure.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import com.commerce.payment.infrastructure.notification.SlackNotificationProperties.AlertKind;

class SlackNotificationPropertiesTest {

	private static final String URL = "https://hooks.slack.example/services/T000/B000/secret-token";
	private static final String OTHER_URL = "https://hooks.slack.example/services/T000/B001/other-token";

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(SlackNotificationConfig.class);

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

	@DisplayName("모든 주소 검사를 켰는데 주소가 빈 키가 있으면 서버가 뜨지 않고, 오류 메시지에 키 이름만 있고 주소는 없다")
	@ParameterizedTest
	@ValueSource(strings = {"", " \t"})
	void startup_whenRequireAllAndKeyBlank_failsWithKeyNameOnly(String blank) {
		runner.withInitializer(properties(Map.of(
				"payment.notification.slack.require-all-webhooks", "true",
				"payment.notification.slack.webhooks.manual-review", URL,
				"payment.notification.slack.webhooks.reconcile-backlog", blank)))
			.run(context -> {
				assertThat(context).hasFailed();
				Throwable failure = context.getStartupFailure();
				assertThat(failure).rootCause().hasMessageContaining("reconcile-backlog")
					.hasMessageNotContaining("manual-review");
				for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
					assertThat(cause.getMessage()).doesNotContain("secret-token");
				}
			});
	}

	@DisplayName("모든 주소 검사를 켰고 모든 키에 주소가 있으면 서버가 뜬다")
	@Test
	void startup_whenRequireAllAndAllKeysSet_succeeds() {
		runner.withPropertyValues(
				"payment.notification.slack.require-all-webhooks=true",
				"payment.notification.slack.webhooks.manual-review=" + URL,
				"payment.notification.slack.webhooks.reconcile-backlog=" + OTHER_URL)
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("모든 주소 검사를 끄면 주소가 모두 비어 있어도 서버가 뜬다")
	@Test
	void startup_whenNotRequireAllAndKeysBlank_succeeds() {
		runner.withPropertyValues(
				"payment.notification.slack.require-all-webhooks=false",
				"payment.notification.slack.webhooks.manual-review=",
				"payment.notification.slack.webhooks.reconcile-backlog=")
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("기본 설정은 모든 주소 검사가 꺼져 있어 주소 없이도 서버가 뜬다")
	@Test
	void startup_withDefaultConfig_succeedsWithoutUrls() {
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.run(context -> {
				assertThat(context).hasNotFailed();
				assertThat(context.getBean(SlackNotificationProperties.class).requireAllWebhooks()).isFalse();
			});
	}

	@DisplayName("운영 프로필은 모든 주소 검사를 켜고 각 키의 주소를 운영 환경 변수에서 읽는다")
	@Test
	void prodProfile_requiresAllWebhooksAndReadsProdVariables() {
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.withPropertyValues("spring.profiles.active=prod")
			.withSystemProperties(
				"PROD_SLACK_WEBHOOK_MANUAL_REVIEW=" + URL,
				"PROD_SLACK_WEBHOOK_RECONCILE_BACKLOG=" + OTHER_URL)
			.run(context -> {
				SlackNotificationProperties properties = context.getBean(SlackNotificationProperties.class);
				assertThat(properties.requireAllWebhooks()).isTrue();
				assertThat(properties.webhookUrl(AlertKind.MANUAL_REVIEW)).isEqualTo(URL);
				assertThat(properties.webhookUrl(AlertKind.RECONCILE_BACKLOG)).isEqualTo(OTHER_URL);
			});
	}

	@DisplayName("운영 프로필에서 주소 환경 변수가 없으면 서버가 뜨지 않는다")
	@Test
	void prodProfile_whenVariablesMissing_fails() {
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.withPropertyValues("spring.profiles.active=prod")
			.run(context -> {
				assertThat(context).hasFailed();
				assertThat(context.getStartupFailure()).rootCause()
					.hasMessageContaining("manual-review")
					.hasMessageContaining("reconcile-backlog");
			});
	}

	@DisplayName("로컬 프로필은 각 키의 주소를 로컬 환경 변수에서 읽고 모든 주소 검사는 끈다")
	@Test
	void localProfile_readsLocalVariablesWithoutRequiringAll() {
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.withPropertyValues("spring.profiles.active=local")
			.withSystemProperties(
				"LOCAL_SLACK_WEBHOOK_MANUAL_REVIEW=" + URL,
				"LOCAL_SLACK_WEBHOOK_RECONCILE_BACKLOG=" + OTHER_URL)
			.run(context -> {
				SlackNotificationProperties properties = context.getBean(SlackNotificationProperties.class);
				assertThat(properties.requireAllWebhooks()).isFalse();
				assertThat(properties.webhookUrl(AlertKind.MANUAL_REVIEW)).isEqualTo(URL);
				assertThat(properties.webhookUrl(AlertKind.RECONCILE_BACKLOG)).isEqualTo(OTHER_URL);
			});
	}

	@DisplayName("로컬 프로필은 주소 환경 변수가 없어도 서버가 뜬다")
	@Test
	void localProfile_whenVariablesMissing_succeeds() {
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.withPropertyValues("spring.profiles.active=local")
			.run(context -> {
				assertThat(context).hasNotFailed();
				assertThat(context.getBean(SlackNotificationProperties.class).isWebhookUrlBlank(AlertKind.MANUAL_REVIEW))
					.isTrue();
			});
	}

	/** 공백뿐인 값은 withPropertyValues가 잘라 내므로 속성 소스를 직접 넣는다 */
	private static ApplicationContextInitializer<ConfigurableApplicationContext> properties(Map<String, Object> values) {
		return context -> context.getEnvironment().getPropertySources()
			.addFirst(new MapPropertySource("slackTestProperties", values));
	}

	private static SlackNotificationProperties propertiesWith(String manualReview, String reconcileBacklog) {
		return new SlackNotificationProperties(
			new SlackNotificationProperties.Webhooks(manualReview, reconcileBacklog),
			new SlackNotificationProperties.Timeout(Duration.ofSeconds(2), Duration.ofSeconds(3)), false);
	}
}
