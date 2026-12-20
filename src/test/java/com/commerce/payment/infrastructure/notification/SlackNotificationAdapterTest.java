package com.commerce.payment.infrastructure.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.commerce.payment.infrastructure.notification.FakeSlackWebhook.ReceivedRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 가짜 webhook 서버로 어댑터를 불러, 알림이 그 키의 주소로 {@code text} 한 건으로 나가는지와 실패하면 주소가 빠진
 * 전송 실패 예외가 나는지, 주소가 로그에 남지 않는지 본다.
 */
@DisplayName("Slack 알림 어댑터")
class SlackNotificationAdapterTest {

	private static final String REASON = "확인 중으로 1시간이 지났다";

	private final ObjectMapper objectMapper = new ObjectMapper();
	private final SlackNotificationConfig config = new SlackNotificationConfig();

	private FakeSlackWebhook manualReview;
	private FakeSlackWebhook reconcileBacklog;

	private Logger rootLogger;
	private Logger adapterLogger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() throws IOException {
		manualReview = new FakeSlackWebhook();
		reconcileBacklog = new FakeSlackWebhook();

		rootLogger = (Logger)LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		// 앞서 뜬 컨텍스트가 테스트 프로필의 로그 설정(root WARN)을 남겨도 성공 INFO를 받는다.
		adapterLogger = (Logger)LoggerFactory.getLogger(SlackNotificationAdapter.class);
		adapterLogger.setLevel(Level.INFO);
		logs = new ListAppender<>();
		logs.start();
		rootLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		rootLogger.detachAppender(logs);
		adapterLogger.setLevel(null);
		manualReview.close();
		reconcileBacklog.close();
	}

	@DisplayName("수동 검토 알림은 그 키의 주소로 text 한 건으로 나가고, 주소 없는 INFO 로그가 한 줄 남는다")
	@Test
	void notifyManualReviewRequired_sendsTextToItsWebhookAndLogsInfo() throws Exception {
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		adapter.notifyManualReviewRequired(10L, "P-1", REASON);

		assertThat(reconcileBacklog.received()).isEmpty();
		List<ReceivedRequest> received = manualReview.received();
		assertThat(received).hasSize(1);
		ReceivedRequest request = received.get(0);
		assertThat(request.method()).isEqualTo("POST");
		assertThat(request.headers().get("content-type")).startsWith("application/json");
		String text = onlyText(request.body());
		assertThat(text).contains("10", "P-1", REASON);

		List<String> infoLogs = adapterLogs(Level.INFO);
		assertThat(infoLogs).hasSize(1);
		assertThat(infoLogs.get(0)).contains("manual-review", "10", "P-1");
		assertNoLogContainsSecret();
	}

	@DisplayName("대사 밀림 알림은 그 키의 주소로 대상·대상 수·임계를 담은 text 한 건으로 나간다")
	@Test
	void notifyReconcileBacklog_sendsTextToItsWebhook() throws Exception {
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		adapter.notifyReconcileBacklog("결제 대사", 501, 500);

		assertThat(manualReview.received()).isEmpty();
		List<ReceivedRequest> received = reconcileBacklog.received();
		assertThat(received).hasSize(1);
		assertThat(onlyText(received.get(0).body())).contains("결제 대사", "501", "500");
		assertNoLogContainsSecret();
	}

	@DisplayName("결제사 인증 실패 알림은 수동 검토 키의 주소로 결제사 코드와 처음 받은 시각을 담아 나간다")
	@Test
	void notifyPgAuthFailure_sendsCodeAndFirstFailedAtToManualReviewWebhook() throws Exception {
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		adapter.notifyPgAuthFailure("UNAUTHORIZED_KEY", LocalDateTime.of(2026, 12, 11, 9, 30));

		assertThat(reconcileBacklog.received()).isEmpty();
		List<ReceivedRequest> received = manualReview.received();
		assertThat(received).hasSize(1);
		assertThat(onlyText(received.get(0).body())).contains("UNAUTHORIZED_KEY", "2026-12-11T09:30");
		assertNoLogContainsSecret();
	}

	@DisplayName("두 번 취소된 채 완료된 환불의 완료 알림은 수동 검토 키의 주소로 돌려받으라는 안내를 담아 나가고 직접 돌려줬을 경우의 안내는 없다")
	@Test
	void notifyRefundCompleted_sendsDuplicateGuidanceOnly() throws Exception {
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		adapter.notifyRefundCompleted(10L, "P-1", "RF-key");

		assertThat(reconcileBacklog.received()).isEmpty();
		List<ReceivedRequest> received = manualReview.received();
		assertThat(received).hasSize(1);
		assertThat(onlyText(received.get(0).body())).contains("10", "P-1", "RF-key", "두 번 취소",
			"한 번 몫을 돌려받아야 한다").doesNotContain("직접 돌려주지 말고", "까닭");
		assertThat(adapterLogs(Level.INFO)).singleElement().asString().contains("manual-review", "RF-key");
		assertNoLogContainsSecret();
	}

	@DisplayName("재고 복구 확인 안 됨 알림은 수동 검토 키의 주소로 주문·이벤트 식별자, 위치, 예외 종류, DLT에 남았는지와 손으로 맞추지 말라는 안내를 담아 나간다")
	@Test
	void notifyStockRestoreUnconfirmed_sendsIdentifiersAndGuidanceToManualReviewWebhook() throws Exception {
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		adapter.notifyStockRestoreUnconfirmed(10L, "evt-1", "stock-restore-events-0@7", "IllegalStateException", true);

		assertThat(reconcileBacklog.received()).isEmpty();
		List<ReceivedRequest> received = manualReview.received();
		assertThat(received).hasSize(1);
		assertThat(onlyText(received.get(0).body())).contains("주문 식별자: 10", "이벤트 식별자: evt-1",
			"위치: stock-restore-events-0@7", "사유: IllegalStateException", "DLT: 남았다",
			"재고가 돌아왔는지 확인되지 않았으니 손으로 재고를 맞추지 말 것");
		assertThat(adapterLogs(Level.INFO)).singleElement().asString()
			.contains("manual-review", "10", "evt-1", "stock-restore-events-0@7");
		assertNoLogContainsSecret();
	}

	@DisplayName("재고 복구 메시지를 읽지 못했으면 주문 식별자 대신 위치로 찾으라고 싣고, DLT를 끈 설정이면 DLT에 남지 않았다고 싣는다")
	@Test
	void notifyStockRestoreUnconfirmed_whenIdentifiersMissingAndNotDeadLettered_saysSo() throws Exception {
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		adapter.notifyStockRestoreUnconfirmed(null, null, "stock-restore-events-2@41", "KafkaConsumeNonRetryableException",
			false);

		String text = onlyText(manualReview.received().get(0).body());
		assertThat(text).contains("주문 식별자: 읽지 못함(위치로 찾을 것)", "이벤트 식별자: 읽지 못함",
			"위치: stock-restore-events-2@41", "DLT: 남지 않았다").doesNotContain("null");
	}

	@DisplayName("수동 검토 키의 주소가 비어 있으면 재고 복구 확인 안 됨 알림을 보내지 않고 문구를 WARN 로그로 남긴다")
	@Test
	void notifyStockRestoreUnconfirmed_whenUrlBlank_logsWarnInsteadOfSending() {
		SlackNotificationAdapter adapter = adapterFor("", reconcileBacklog.url());

		assertThatCode(() -> adapter.notifyStockRestoreUnconfirmed(10L, "evt-1", "stock-restore-events-0@7",
			"IllegalStateException", true)).doesNotThrowAnyException();

		assertThat(manualReview.received()).isEmpty();
		assertThat(adapterLogs(Level.WARN)).singleElement().asString()
			.contains("manual-review", "10", "evt-1", "stock-restore-events-0@7");
	}

	@DisplayName("재고 복구 확인 안 됨 알림을 보내다 실패하면 전송 실패 예외를 던진다")
	@Test
	void notifyStockRestoreUnconfirmed_whenNot2xx_throws() {
		manualReview.respond(500, "");
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		assertThatThrownBy(() -> adapter.notifyStockRestoreUnconfirmed(10L, "evt-1", "stock-restore-events-0@7",
			"IllegalStateException", true))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("manual-review");
	}

	@DisplayName("알림 값에 Slack 제어 문자 & < >가 있으면 그대로 보이게 바꿔 보낸다")
	@Test
	void notifyManualReviewRequired_whenValueHasSlackControlChars_escapesThem() throws Exception {
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		adapter.notifyManualReviewRequired(10L, "P-1", "<!channel> A & B");

		String text = onlyText(manualReview.received().get(0).body());
		assertThat(text).contains("&lt;!channel&gt; A &amp; B");
		assertThat(text).doesNotContain("<!channel>");
	}

	@DisplayName("2xx가 아닌 응답이면 키와 상태 코드만 담고 cause 없는 전송 실패 예외가 난다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(ints = {400, 404, 500})
	void notifyManualReviewRequired_whenNot2xx_throwsWithStatusWithoutUrl(int status) {
		manualReview.respond(status, status == 400 ? "invalid_payload" : status == 404 ? "no_service" : "");
		SlackNotificationAdapter adapter = adapterFor(manualReview.url(), reconcileBacklog.url());

		assertThatThrownBy(() -> adapter.notifyManualReviewRequired(10L, "P-1", REASON))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("manual-review")
			.hasMessageContaining(String.valueOf(status))
			.hasMessageNotContaining(FakeSlackWebhook.SECRET)
			.hasNoCause();
		assertThat(adapterLogs(Level.INFO)).isEmpty();
		assertNoLogContainsSecret();
	}

	@DisplayName("연결하지 못하면 키와 가장 안쪽 원인 예외 이름만 담고 cause 없는 전송 실패 예외가 난다")
	@Test
	void notifyManualReviewRequired_whenConnectionRefused_throwsWithCauseNameWithoutUrl() throws IOException {
		String unreachable = "http://127.0.0.1:" + unusedPort() + "/services/T000/B000/" + FakeSlackWebhook.SECRET;
		SlackNotificationAdapter adapter = adapterFor(unreachable, reconcileBacklog.url());
		String innermostCause = innermostCauseOfDirectCall(unreachable);

		assertThatThrownBy(() -> adapter.notifyManualReviewRequired(10L, "P-1", REASON))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("manual-review")
			.hasMessageContaining("cause=" + innermostCause)
			.hasMessageNotContaining(FakeSlackWebhook.SECRET)
			.hasNoCause();
		assertNoLogContainsSecret();
	}

	@DisplayName("주소 형식이 잘못되면 그 사실만 담고 cause 없는 전송 실패 예외가 난다")
	@Test
	void notifyManualReviewRequired_whenUrlMalformed_throwsWithoutUrl() {
		SlackNotificationAdapter adapter = adapterFor("hooks slack " + FakeSlackWebhook.SECRET, reconcileBacklog.url());

		assertThatThrownBy(() -> adapter.notifyManualReviewRequired(10L, "P-1", REASON))
			.isInstanceOf(SlackWebhookException.class)
			.hasMessageContaining("manual-review")
			.hasMessageContaining("주소 형식 오류")
			.hasMessageNotContaining(FakeSlackWebhook.SECRET)
			.hasNoCause();
	}

	@DisplayName("키의 주소가 비어 있으면 보내지 않고 키와 문구를 WARN 로그로 남긴 뒤 정상으로 끝난다")
	@ParameterizedTest(name = "[{0}]")
	@ValueSource(strings = {"", "   "})
	void notifyManualReviewRequired_whenUrlBlank_logsWarnInsteadOfSending(String blank) {
		SlackNotificationAdapter adapter = adapterFor(blank, reconcileBacklog.url());

		assertThatCode(() -> adapter.notifyManualReviewRequired(10L, "P-1", REASON)).doesNotThrowAnyException();

		assertThat(manualReview.received()).isEmpty();
		assertThat(reconcileBacklog.received()).isEmpty();
		List<String> warnLogs = adapterLogs(Level.WARN);
		assertThat(warnLogs).hasSize(1);
		assertThat(warnLogs.get(0)).contains("manual-review", "10", "P-1", REASON);
		assertThat(adapterLogs(Level.INFO)).isEmpty();
	}

	private SlackNotificationAdapter adapterFor(String manualReviewUrl, String reconcileBacklogUrl) {
		SlackNotificationProperties properties = propertiesWith(manualReviewUrl, reconcileBacklogUrl);
		return new SlackNotificationAdapter(properties, new SlackWebhookClient(config.slackWebhookRestClient(properties)));
	}

	private static SlackNotificationProperties propertiesWith(String manualReviewUrl, String reconcileBacklogUrl) {
		return new SlackNotificationProperties(
			new SlackNotificationProperties.Webhooks(manualReviewUrl, reconcileBacklogUrl),
			new SlackNotificationProperties.Timeout(Duration.ofSeconds(2), Duration.ofSeconds(3)), false);
	}

	/** 같은 주소를 RestClient로 바로 불러 원래 예외 사슬의 가장 안쪽 클래스 이름을 얻는다 */
	private String innermostCauseOfDirectCall(String url) {
		RestClient restClient = config.slackWebhookRestClient(propertiesWith(url, reconcileBacklog.url()));
		Throwable thrown = catchThrowable(() -> restClient.post().uri(URI.create(url)).retrieve().toBodilessEntity());
		assertThat(thrown).isInstanceOf(ResourceAccessException.class);
		Throwable cause = thrown;
		while (cause.getCause() != null) {
			cause = cause.getCause();
		}
		return cause.getClass().getSimpleName();
	}

	private String onlyText(String body) throws IOException {
		JsonNode json = objectMapper.readTree(body);
		assertThat(json.size()).isEqualTo(1);
		return json.get("text").asText();
	}

	private List<String> adapterLogs(Level level) {
		return logs.list.stream()
			.filter(event -> event.getLoggerName().equals(SlackNotificationAdapter.class.getName()))
			.filter(event -> event.getLevel() == level)
			.map(ILoggingEvent::getFormattedMessage)
			.toList();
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
