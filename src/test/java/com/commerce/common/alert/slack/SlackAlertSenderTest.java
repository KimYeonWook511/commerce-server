package com.commerce.common.alert.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.slack.FakeSlackWebhook.ReceivedRequest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 가짜 webhook 서버로 보내, 알림이 그 종류의 주소로 {@code text} 한 건으로 나가는지와 실패하면 주소가 빠진 전송 실패
 * 예외가 나는지, 주소가 로그에 남지 않는지 본다.
 */
@DisplayName("Slack 알림 보내기")
class SlackAlertSenderTest {

	private static final String TEXT = "서버 오류가 났다\n마지막 traceId: 5b1c";

	private FakeSlackChannels channels;
	private Logger rootLogger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() throws IOException {
		channels = new FakeSlackChannels();
		rootLogger = (Logger)LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		logs = new ListAppender<>();
		logs.start();
		rootLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		rootLogger.detachAppender(logs);
		channels.close();
	}

	@DisplayName("알림 종류마다 하나씩 보내면 주소마다 자기 종류의 문구를 정확히 하나씩 받는다")
	@Test
	void send_oneAlertPerKind_eachWebhookReceivesOnlyItsOwnText() {
		SlackAlertSender sender = channels.sender();

		for (OpsAlertKind kind : OpsAlertKind.values()) {
			assertThat(sender.send(kind, "문구 " + kind.key())).isTrue();
		}

		for (OpsAlertKind kind : OpsAlertKind.values()) {
			List<ReceivedRequest> received = channels.webhook(kind).received();
			assertThat(received).as(kind.key()).hasSize(1);
			assertThat(received.get(0).method()).isEqualTo("POST");
			assertThat(received.get(0).headers().get("content-type")).startsWith("application/json");
			assertThat(FakeSlackChannels.textOf(received.get(0))).isEqualTo("문구 " + kind.key());
		}
		assertNoLogContainsSecret();
	}

	@DisplayName("모든 종류에 같은 주소를 넣으면 모든 알림이 그 주소로 모인다")
	@Test
	void send_whenAllKindsShareUrl_allArriveAtOneWebhook() {
		FakeSlackWebhook shared = channels.webhook(OpsAlertKind.MANUAL_REVIEW);
		Map<OpsAlertKind, String> urls = new EnumMap<>(OpsAlertKind.class);
		for (OpsAlertKind kind : OpsAlertKind.values()) {
			urls.put(kind, shared.url());
		}
		SlackAlertProperties properties = FakeSlackChannels.propertiesWith(urls);
		SlackAlertSender sender = new SlackAlertSender(properties,
			new SlackWebhookClient(new SlackAlertConfig().slackWebhookRestClient(properties)));

		for (OpsAlertKind kind : OpsAlertKind.values()) {
			sender.send(kind, kind.key());
		}

		assertThat(shared.received()).extracting(FakeSlackChannels::textOf)
			.containsExactly("manual-review", "refund-double-canceled", "pg-auth-failure", "reconcile-backlog",
				"stock-restore-unconfirmed", "stock-restore-publish-failure", "server-error", "scheduled-job-failure",
				"login-store-failure");
	}

	@DisplayName("문구에 Slack 제어 문자 & < >가 있으면 그대로 보이게 바꿔 보낸다")
	@Test
	void send_whenTextHasSlackControlChars_escapesThem() {
		channels.sender().send(OpsAlertKind.MANUAL_REVIEW, "<!channel> A & B");

		assertThat(channels.onlyTextSentTo(OpsAlertKind.MANUAL_REVIEW)).isEqualTo("&lt;!channel&gt; A &amp; B");
	}

	@DisplayName("종류의 주소가 비어 있으면 보내지 않고 키와 문구를 WARN 로그로 남긴 뒤 보내지 않았다고 답한다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(OpsAlertKind.class)
	void send_whenUrlBlank_logsWarnInsteadOfSending(OpsAlertKind kind) {
		for (String blank : List.of("", "   ")) {
			logs.list.clear();

			assertThat(channels.senderWithUrl(kind, blank).send(kind, TEXT)).isFalse();

			channels.assertNothingSent();
			assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).singleElement()
				.extracting(ILoggingEvent::getFormattedMessage).asString().contains(kind.key(), TEXT);
		}
	}

	@DisplayName("2xx가 아닌 응답이면 키와 상태 코드만 담고 cause 없는 전송 실패 예외가 난다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(ints = {400, 404, 500})
	void send_whenNot2xx_throwsWithStatusWithoutUrl(int status) {
		channels.webhook(OpsAlertKind.SERVER_ERROR)
			.respond(status, status == 400 ? "invalid_payload" : status == 404 ? "no_service" : "");
		SlackAlertSender sender = channels.sender();

		assertThatThrownBy(() -> sender.send(OpsAlertKind.SERVER_ERROR, TEXT))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("server-error")
			.hasMessageContaining(String.valueOf(status))
			.hasMessageNotContaining(FakeSlackWebhook.SECRET)
			.hasNoCause();
		assertNoLogContainsSecret();
	}

	@DisplayName("연결하지 못하면 키와 가장 안쪽 원인 예외 이름만 담고 cause 없는 전송 실패 예외가 난다")
	@Test
	void send_whenConnectionRefused_throwsWithCauseNameWithoutUrl() throws IOException {
		String unreachable = "http://127.0.0.1:" + unusedPort() + "/services/T000/B000/" + FakeSlackWebhook.SECRET;
		SlackAlertSender sender = channels.senderWithUrl(OpsAlertKind.SERVER_ERROR, unreachable);
		String innermostCause = innermostCauseOfDirectCall(unreachable);

		assertThatThrownBy(() -> sender.send(OpsAlertKind.SERVER_ERROR, TEXT))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("server-error")
			.hasMessageContaining("cause=" + innermostCause)
			.hasMessageNotContaining(FakeSlackWebhook.SECRET)
			.hasNoCause();
		assertNoLogContainsSecret();
	}

	@DisplayName("주소 형식이 잘못되면 그 사실만 담고 cause 없는 전송 실패 예외가 난다")
	@Test
	void send_whenUrlMalformed_throwsWithoutUrl() {
		SlackAlertSender sender = channels.senderWithUrl(OpsAlertKind.SERVER_ERROR,
			"hooks slack " + FakeSlackWebhook.SECRET);

		assertThatThrownBy(() -> sender.send(OpsAlertKind.SERVER_ERROR, TEXT))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("server-error")
			.hasMessageContaining("주소 형식 오류")
			.hasMessageNotContaining(FakeSlackWebhook.SECRET)
			.hasNoCause();
	}

	/** 같은 주소를 RestClient로 바로 불러 원래 예외 사슬의 가장 안쪽 클래스 이름을 얻는다 */
	private static String innermostCauseOfDirectCall(String url) {
		RestClient restClient = new SlackAlertConfig()
			.slackWebhookRestClient(FakeSlackChannels.propertiesWith(Map.of()));
		Throwable thrown = catchThrowable(() -> restClient.post().uri(URI.create(url)).retrieve().toBodilessEntity());
		assertThat(thrown).isInstanceOf(ResourceAccessException.class);
		Throwable cause = thrown;
		while (cause.getCause() != null) {
			cause = cause.getCause();
		}
		return cause.getClass().getSimpleName();
	}

	private void assertNoLogContainsSecret() {
		assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
			.noneMatch(message -> message.contains(FakeSlackWebhook.SECRET));
	}

	private static int unusedPort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			return socket.getLocalPort();
		}
	}
}
