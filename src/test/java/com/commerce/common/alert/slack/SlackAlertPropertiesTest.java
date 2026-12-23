package com.commerce.common.alert.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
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

import com.commerce.common.alert.OpsAlertKind;

@ExtendWith(OutputCaptureExtension.class)
class SlackAlertPropertiesTest {

	private static final String SECRET = "secret-token";
	private static final String PATH = "/services/T000/B000/" + SECRET;
	private static final String URL = "https://hooks.slack.example" + PATH;

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(SlackAlertConfig.class);

	@DisplayName("설정을 문자열로 찍어도 webhook 주소가 나오지 않는다")
	@Test
	void toString_doesNotRevealWebhookUrls() {
		SlackAlertProperties properties = FakeSlackChannels.propertiesWith(distinctUrls());

		assertThat(properties.toString()).doesNotContain(SECRET);
		assertThat(properties.webhooks().toString()).doesNotContain(SECRET);
	}

	@DisplayName("주소가 없거나 공백뿐인 종류만 비어 있다고 본다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(OpsAlertKind.class)
	void isWebhookUrlBlank_whenMissingOrWhitespace_isTrueOnlyForThatKind(OpsAlertKind kind) {
		Map<OpsAlertKind, String> missing = distinctUrls();
		missing.remove(kind);
		Map<OpsAlertKind, String> whitespace = distinctUrls();
		whitespace.put(kind, " \t");

		for (Map<OpsAlertKind, String> urls : List.of(missing, whitespace)) {
			SlackAlertProperties properties = FakeSlackChannels.propertiesWith(urls);
			assertThat(OpsAlertKind.values()).filteredOn(properties::isWebhookUrlBlank).containsExactly(kind);
		}
	}

	@DisplayName("모든 주소 검사를 켰는데 주소가 빈 종류가 있으면 서버가 뜨지 않고, 오류 메시지에 그 키 이름만 있고 주소는 없다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(OpsAlertKind.class)
	void startup_whenRequireAllAndKeyBlank_failsWithKeyNameOnly(OpsAlertKind kind) {
		for (String blank : List.of("", " \t")) {
			assertStartupFailsNaming(kind, blank, "주소가 비어 있는 키 [" + kind.key() + "]");
		}
	}

	@DisplayName("모든 주소 검사를 켰고 모든 종류에 형식이 맞는 주소가 있으면 서버가 뜬다")
	@Test
	void startup_whenRequireAllAndAllKeysSet_succeeds() {
		runner.withInitializer(requireAll(distinctUrls()))
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("모든 주소 검사를 켰고 모든 종류에 같은 주소를 넣어도 서버가 뜬다")
	@Test
	void startup_whenRequireAllAndAllKeysShareUrl_succeeds() {
		runner.withInitializer(requireAll(sameUrls(URL)))
			.run(context -> {
				assertThat(context).hasNotFailed();
				SlackAlertProperties properties = context.getBean(SlackAlertProperties.class);
				assertThat(OpsAlertKind.values()).allSatisfy(
					kind -> assertThat(properties.webhookUrl(kind)).isEqualTo(URL));
			});
	}

	@DisplayName("모든 주소 검사는 스킴의 대소문자를 가리지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"HTTPS://hooks.slack.example" + PATH, "Https://hooks.slack.example" + PATH})
	void startup_whenRequireAllAndSchemeUpperCase_succeeds(String url) {
		runner.withInitializer(requireAll(sameUrls(url)))
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("모든 주소 검사를 켰는데 형식이 틀린 주소가 있으면 서버가 뜨지 않고, 오류와 원인 사슬에 그 키 이름만 있고 주소는 없다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("malformedUrls")
	void startup_whenRequireAllAndUrlMalformed_failsWithKeyNameOnly(String description, String malformed) {
		for (OpsAlertKind kind : OpsAlertKind.values()) {
			assertStartupFailsNaming(kind, malformed, "주소 형식이 틀린 키 [" + kind.key() + "]");
		}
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
		Map<OpsAlertKind, String> urls = distinctUrls();
		urls.put(OpsAlertKind.SERVER_ERROR, "");
		urls.put(OpsAlertKind.LOGIN_STORE_FAILURE, "http://hooks.slack.example" + PATH);

		runner.withInitializer(requireAll(urls))
			.run(context -> {
				assertThat(context).hasFailed();
				Throwable failure = context.getStartupFailure();
				assertThat(failure).rootCause()
					.hasMessageContaining("주소가 비어 있는 키 [server-error]")
					.hasMessageContaining("주소 형식이 틀린 키 [login-store-failure]");
				assertNoMessageInChainContainsSecret(failure);
			});
	}

	@DisplayName("모든 주소 검사를 끄면 http 주소여도 형식을 보지 않고 서버가 뜬다")
	@Test
	void startup_whenNotRequireAllAndUrlsHttp_succeeds() {
		runner.withInitializer(settings(false, sameUrls("http://127.0.0.1:18080" + PATH)))
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("모든 주소 검사를 통과한 주소로 보내면 연결 단계에서 실패할 뿐 주소 형식 오류는 나지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("acceptedUnreachableUrls")
	void send_whenUrlPassedRequireAllCheck_failsWithoutFormatError(String url) {
		runner.withInitializer(requireAll(sameUrls(url)))
			.run(context -> {
				assertThat(context).hasNotFailed();
				SlackWebhookClient client = context.getBean(SlackWebhookClient.class);
				assertThatThrownBy(() -> client.send("manual-review", url, "확인"))
					.isInstanceOf(SlackWebhookException.class)
					.hasMessageContaining("cause=")
					.hasMessageNotContaining("주소 형식 오류");
			});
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

	@DisplayName("비었거나 형식이 틀린 주소로 실제 기동하면 Spring Boot의 기동 실패 보고에 그 키 이름이 있고 출력 어디에도 주소가 없다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(OpsAlertKind.class)
	void run_whenRequireAllAndUrlUnusable_reportsKeyNameWithoutUrl(OpsAlertKind kind, CapturedOutput output) {
		Map<OpsAlertKind, String> blank = distinctUrls();
		blank.put(kind, "");
		Map<OpsAlertKind, String> malformed = distinctUrls();
		malformed.put(kind, "http://hooks.slack.example" + PATH);

		assertThat(runFailure(blank)).isNotNull();
		assertThat(runFailure(malformed)).isNotNull();

		assertThat(output).contains("APPLICATION FAILED TO START")
			.contains("주소가 비어 있는 키 [" + kind.key() + "]")
			.contains("주소 형식이 틀린 키 [" + kind.key() + "]")
			.doesNotContain(SECRET);
	}

	/** application.yml의 기본값보다 앞서도록 명령줄 인자로 넣는다 */
	private static Throwable runFailure(Map<OpsAlertKind, String> urls) {
		SpringApplication application = new SpringApplication(SlackAlertConfig.class);
		application.setWebApplicationType(WebApplicationType.NONE);
		String[] args = settingValues(true, urls).entrySet().stream()
			.map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
			.toArray(String[]::new);
		return catchThrowable(() -> application.run(args));
	}

	@DisplayName("모든 주소 검사를 끄면 주소가 모두 비어 있어도 서버가 뜬다")
	@Test
	void startup_whenNotRequireAllAndKeysBlank_succeeds() {
		runner.withInitializer(settings(false, sameUrls("")))
			.run(context -> assertThat(context).hasNotFailed());
	}

	@DisplayName("기본 설정은 모든 주소 검사가 꺼져 있어 주소 없이도 서버가 뜬다")
	@Test
	void startup_withDefaultConfig_succeedsWithoutUrls() {
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.run(context -> {
				assertThat(context).hasNotFailed();
				assertThat(context.getBean(SlackAlertProperties.class).requireAllWebhooks()).isFalse();
			});
	}

	@DisplayName("운영 프로필은 모든 주소 검사를 켜고 종류마다의 주소를 운영 환경 변수에서 읽는다")
	@Test
	void prodProfile_requiresAllWebhooksAndReadsProdVariables() {
		Map<OpsAlertKind, String> urls = distinctUrls();
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.withPropertyValues("spring.profiles.active=prod")
			.withSystemProperties(variables("PROD", urls))
			.run(context -> {
				SlackAlertProperties properties = context.getBean(SlackAlertProperties.class);
				assertThat(properties.requireAllWebhooks()).isTrue();
				assertThat(OpsAlertKind.values()).allSatisfy(
					kind -> assertThat(properties.webhookUrl(kind)).isEqualTo(urls.get(kind)));
			});
	}

	@DisplayName("운영 프로필에서 한 종류의 주소 환경 변수라도 없으면 서버가 뜨지 않고 그 키 이름만 알린다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(OpsAlertKind.class)
	void prodProfile_whenVariableMissing_failsNamingItsKey(OpsAlertKind kind) {
		Map<OpsAlertKind, String> urls = distinctUrls();
		urls.remove(kind);
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.withPropertyValues("spring.profiles.active=prod")
			.withSystemProperties(variables("PROD", urls))
			.run(context -> {
				assertThat(context).hasFailed();
				assertThat(context.getStartupFailure()).rootCause()
					.hasMessageContaining("주소가 비어 있는 키 [" + kind.key() + "]");
				assertNoMessageInChainContainsSecret(context.getStartupFailure());
			});
	}

	@DisplayName("로컬 프로필은 종류마다의 주소를 로컬 환경 변수에서 읽고 모든 주소 검사는 끈다")
	@Test
	void localProfile_readsLocalVariablesWithoutRequiringAll() {
		Map<OpsAlertKind, String> urls = distinctUrls();
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.withPropertyValues("spring.profiles.active=local")
			.withSystemProperties(variables("LOCAL", urls))
			.run(context -> {
				SlackAlertProperties properties = context.getBean(SlackAlertProperties.class);
				assertThat(properties.requireAllWebhooks()).isFalse();
				assertThat(OpsAlertKind.values()).allSatisfy(
					kind -> assertThat(properties.webhookUrl(kind)).isEqualTo(urls.get(kind)));
			});
	}

	@DisplayName("로컬 프로필은 주소 환경 변수가 없어도 서버가 뜬다")
	@Test
	void localProfile_whenVariablesMissing_succeeds() {
		runner.withInitializer(new ConfigDataApplicationContextInitializer())
			.withPropertyValues("spring.profiles.active=local")
			.run(context -> {
				assertThat(context).hasNotFailed();
				assertThat(OpsAlertKind.values()).allMatch(
					context.getBean(SlackAlertProperties.class)::isWebhookUrlBlank);
			});
	}

	private void assertStartupFailsNaming(OpsAlertKind kind, String url, String expectedMessage) {
		Map<OpsAlertKind, String> urls = distinctUrls();
		urls.put(kind, url);
		runner.withInitializer(requireAll(urls))
			.run(context -> {
				assertThat(context).hasFailed();
				Throwable failure = context.getStartupFailure();
				assertThat(failure).rootCause().hasMessageEndingWith(": " + expectedMessage);
				assertNoMessageInChainContainsSecret(failure);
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

	/** 종류마다 다른 https 주소. 모두 비밀 문자열이 들어 있다 */
	private static Map<OpsAlertKind, String> distinctUrls() {
		Map<OpsAlertKind, String> urls = new EnumMap<>(OpsAlertKind.class);
		for (OpsAlertKind kind : OpsAlertKind.values()) {
			urls.put(kind, URL + "-" + kind.ordinal());
		}
		return urls;
	}

	private static Map<OpsAlertKind, String> sameUrls(String url) {
		Map<OpsAlertKind, String> urls = new EnumMap<>(OpsAlertKind.class);
		for (OpsAlertKind kind : OpsAlertKind.values()) {
			urls.put(kind, url);
		}
		return urls;
	}

	private static String[] variables(String profilePrefix, Map<OpsAlertKind, String> urls) {
		return urls.entrySet().stream()
			.map(entry -> profilePrefix + "_SLACK_WEBHOOK_" + entry.getKey().name() + "=" + entry.getValue())
			.toArray(String[]::new);
	}

	private static ApplicationContextInitializer<ConfigurableApplicationContext> requireAll(
		Map<OpsAlertKind, String> urls) {
		return settings(true, urls);
	}

	/** 앞뒤 공백이 있는 값은 withPropertyValues가 잘라 내므로 속성 소스를 직접 넣는다 */
	private static ApplicationContextInitializer<ConfigurableApplicationContext> settings(boolean requireAll,
		Map<OpsAlertKind, String> urls) {
		return context -> context.getEnvironment().getPropertySources()
			.addFirst(new MapPropertySource("slackTestProperties", settingValues(requireAll, urls)));
	}

	private static Map<String, Object> settingValues(boolean requireAll, Map<OpsAlertKind, String> urls) {
		Map<String, Object> values = new HashMap<>();
		values.put("ops-alert.slack.require-all-webhooks", String.valueOf(requireAll));
		urls.forEach((kind, url) -> values.put("ops-alert.slack.webhooks." + kind.key(), url));
		return values;
	}
}
