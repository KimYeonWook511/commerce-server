package com.commerce.payment.infrastructure.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import com.commerce.payment.infrastructure.notification.SlackNotificationProperties.AlertKind;

@ExtendWith(OutputCaptureExtension.class)
class SlackNotificationPropertiesTest {

	private static final String SECRET = "secret-token";
	private static final String PATH = "/services/T000/B000/" + SECRET;
	private static final String URL = "https://hooks.slack.example" + PATH;
	private static final String OTHER_URL = "https://hooks.slack.example/services/T000/B001/other-token";

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(SlackNotificationConfig.class);

	@DisplayName("설정을 문자열로 찍어도 webhook 주소가 나오지 않는다")
	@Test
	void toString_doesNotRevealWebhookUrls() {
		SlackNotificationProperties properties = propertiesWith(URL, URL);

		assertThat(properties.toString()).doesNotContain(SECRET);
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
				assertNoMessageInChainContainsSecret(failure);
			});
	}

	@DisplayName("모든 주소 검사를 켰고 모든 키에 형식이 맞는 주소가 있으면 서버가 뜬다")
	@Test
	void startup_whenRequireAllAndAllKeysSet_succeeds() {
		runner.withPropertyValues(
				"payment.notification.slack.require-all-webhooks=true",
				"payment.notification.slack.webhooks.manual-review=" + URL,
				"payment.notification.slack.webhooks.reconcile-backlog=" + OTHER_URL)
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("모든 주소 검사는 스킴의 대소문자를 가리지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"HTTPS://hooks.slack.example" + PATH, "Https://hooks.slack.example" + PATH})
	void startup_whenRequireAllAndSchemeUpperCase_succeeds(String url) {
		runner.withPropertyValues(
				"payment.notification.slack.require-all-webhooks=true",
				"payment.notification.slack.webhooks.manual-review=" + url,
				"payment.notification.slack.webhooks.reconcile-backlog=" + OTHER_URL)
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("모든 주소 검사를 켰는데 형식이 틀린 주소가 있으면 서버가 뜨지 않고, 오류와 원인 사슬에 그 키 이름만 있고 주소는 없다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("malformedUrls")
	void startup_whenRequireAllAndUrlMalformed_failsWithKeyNameOnly(String description, String malformed) {
		runner.withInitializer(properties(Map.of(
				"payment.notification.slack.require-all-webhooks", "true",
				"payment.notification.slack.webhooks.manual-review", URL,
				"payment.notification.slack.webhooks.reconcile-backlog", malformed)))
			.run(context -> {
				assertThat(context).hasFailed();
				Throwable failure = context.getStartupFailure();
				assertThat(failure).rootCause().hasMessageContaining("reconcile-backlog")
					.hasMessageNotContaining("manual-review");
				assertNoMessageInChainContainsSecret(failure);
			});
	}

	static Stream<Arguments> malformedUrls() {
		return Stream.of(
			Arguments.of("http 주소", "http://hooks.slack.example" + PATH),
			Arguments.of("스킴 없음", "hooks.slack.example" + PATH),
			Arguments.of("앞에 공백", " " + URL),
			Arguments.of("뒤에 공백", URL + " "),
			Arguments.of("큰따옴표", "\"" + URL + "\""),
			Arguments.of("작은따옴표", "'" + URL + "'"),
			Arguments.of("호스트 없음", "https://" + PATH),
			Arguments.of("호스트로 읽히지 않는 이름(밑줄)", "https://hooks_slack.example" + PATH),
			Arguments.of("호스트로 읽히지 않는 이름(빈 조각)", "https://hooks..slack.example" + PATH),
			Arguments.of("가운데 공백", "https://hooks.slack.example/services/T000 B000/" + SECRET),
			Arguments.of("포트 0", "https://hooks.slack.example:0" + PATH),
			Arguments.of("포트 70000", "https://hooks.slack.example:70000" + PATH),
			Arguments.of("호스트 끝의 점", "https://hooks.slack.example." + PATH),
			Arguments.of("64자 이름 조각", "https://" + "a".repeat(64) + ".slack.example" + PATH));
	}

	@DisplayName("모든 주소 검사를 켰는데 빈 키와 형식이 틀린 키가 함께 있으면 한 번의 기동 실패에 두 키 이름을 모두 알린다")
	@Test
	void startup_whenRequireAllAndBlankAndMalformedKeys_reportsBothKeysAtOnce() {
		runner.withInitializer(properties(Map.of(
				"payment.notification.slack.require-all-webhooks", "true",
				"payment.notification.slack.webhooks.manual-review", "",
				"payment.notification.slack.webhooks.reconcile-backlog", "http://hooks.slack.example" + PATH)))
			.run(context -> {
				assertThat(context).hasFailed();
				Throwable failure = context.getStartupFailure();
				assertThat(failure).rootCause()
					.hasMessageContaining("manual-review")
					.hasMessageContaining("reconcile-backlog");
				assertNoMessageInChainContainsSecret(failure);
			});
	}

	@DisplayName("모든 주소 검사를 끄면 http 주소여도 형식을 보지 않고 서버가 뜬다")
	@Test
	void startup_whenNotRequireAllAndUrlsHttp_succeeds() {
		runner.withPropertyValues(
				"payment.notification.slack.require-all-webhooks=false",
				"payment.notification.slack.webhooks.manual-review=http://127.0.0.1:18080" + PATH,
				"payment.notification.slack.webhooks.reconcile-backlog=http://127.0.0.1:18081" + PATH)
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("모든 주소 검사를 통과한 주소로 보내면 연결 단계에서 실패할 뿐 주소 형식 오류는 나지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("acceptedUnreachableUrls")
	void send_whenUrlPassedRequireAllCheck_failsWithoutFormatError(String url) {
		SlackNotificationProperties properties = new SlackNotificationProperties(
			new SlackNotificationProperties.Webhooks(url, url),
			new SlackNotificationProperties.Timeout(Duration.ofSeconds(2), Duration.ofSeconds(3)), true);
		SlackWebhookClient client = new SlackWebhookClient(
			new SlackNotificationConfig().slackWebhookRestClient(properties));

		assertThatThrownBy(() -> client.send("manual-review", properties.webhookUrl(AlertKind.MANUAL_REVIEW), "확인"))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("cause=")
			.hasMessageNotContaining("주소 형식 오류");
	}

	/** 실제 Slack으로 나가지 않게 아무도 듣지 않는 로컬 포트로 보낸다. 호스트가 이름이어야 JDK의 호스트 이름 검사를 거친다 */
	static Stream<String> acceptedUnreachableUrls() throws IOException {
		int port = unusedPort();
		return Stream.of(
			"https://127.0.0.1:" + port + PATH,
			"https://localhost:" + port + PATH,
			"HTTPS://localhost:" + port + PATH,
			"https://" + "a".repeat(63) + ".localhost:" + port + PATH);
	}

	@DisplayName("형식이 틀린 주소로 실제 기동하면 Spring Boot의 기동 실패 보고에 그 키 이름이 있고 출력 어디에도 주소가 없다")
	@Test
	void run_whenRequireAllAndUrlMalformed_reportsKeyNameWithoutUrl(CapturedOutput output) {
		SpringApplication application = new SpringApplication(SlackNotificationConfig.class);
		application.setWebApplicationType(WebApplicationType.NONE);

		// application.yml의 기본값보다 앞서도록 명령줄 인자로 넣는다.
		Throwable failure = catchThrowable(() -> application.run(
			"--payment.notification.slack.require-all-webhooks=true",
			"--payment.notification.slack.webhooks.manual-review=http://hooks.slack.example" + PATH,
			"--payment.notification.slack.webhooks.reconcile-backlog=" + OTHER_URL));

		assertThat(failure).isNotNull();
		assertThat(output).contains("APPLICATION FAILED TO START")
			.contains("주소 형식이 틀린 키 [manual-review]")
			.doesNotContain(SECRET);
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

	private static void assertNoMessageInChainContainsSecret(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			assertThat(cause.getMessage()).doesNotContain(SECRET);
		}
	}

	private static int unusedPort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			return socket.getLocalPort();
		}
	}

	/** 앞뒤 공백이 있는 값은 withPropertyValues가 잘라 내므로 속성 소스를 직접 넣는다 */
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
