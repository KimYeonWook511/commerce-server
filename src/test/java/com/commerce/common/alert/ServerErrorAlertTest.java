package com.commerce.common.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.SocketException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;

import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.beans.ConversionNotSupportedException;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.commerce.common.alert.slack.FakeSlackChannels;
import com.commerce.common.alert.slack.FakeSlackWebhook;
import com.commerce.common.alert.slack.SlackAlertConfig;
import com.commerce.common.alert.slack.SlackAlertProperties;
import com.commerce.common.alert.slack.SlackAlertSender;
import com.commerce.common.alert.slack.SlackWebhookClient;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** 가짜 webhook 서버로 실제로 보내고, 시각은 손으로 움직여 묶음의 경계와 문구를 본다. */
@DisplayName("서버 오류 알림")
class ServerErrorAlertTest {

	private static final String ORDER = "POST /orders";
	private static final String ORDER_DETAIL = "GET /orders/{orderId}";

	private final ManualOpsAlertExecutor executor = new ManualOpsAlertExecutor(at("10:00:00"));
	private FakeSlackChannels channels;
	private ServerErrorAlert alert;
	private Logger rootLogger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() throws IOException {
		channels = new FakeSlackChannels();
		alert = new ServerErrorAlert(executor.clock(), executor, channels.sender());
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

	@DisplayName("첫 오류는 서버 오류 주소로만 바로 알리고 시각, 건수, 주소 틀, 가장 안쪽 원인까지의 예외 종류, traceId를 싣는다")
	@Test
	void record_firstError_sendsImmediatelyToServerErrorWebhook() {
		alert.record(new DataAccessResourceFailureException("DB", new IllegalStateException(new SocketException())),
			ORDER, "trace-1");
		executor.runPending();

		assertThat(channels.onlyTextSentTo(OpsAlertKind.SERVER_ERROR)).isEqualTo("""
			서버 오류가 났다
			2026-12-23 10:00:00부터 1건
			- 1건 POST /orders DataAccessResourceFailureException(SocketException)
			마지막 traceId: trace-1""");
	}

	@DisplayName("알린 뒤 10분 안에 난 오류는 10분이 될 때 한 번에 알리고, 많은 순서의 건수와 가장 이른 시각과 마지막 traceId를 싣는다")
	@Test
	void record_withinTenMinutes_sendsOneBundleAtTenMinutes() {
		record(new IllegalStateException(), ORDER, 1);
		executor.runPending();

		executor.advanceTo(at("10:01:00"));
		record(new NullPointerException(), ORDER_DETAIL, 19);
		executor.advanceTo(at("10:01:59"));
		record(new IllegalStateException(), ORDER, 79);
		alert.record(new IllegalStateException(), ORDER, "trace-last");

		executor.advanceTo(at("10:09:59"));
		assertThat(sentTexts()).hasSize(1);
		executor.advanceTo(at("10:10:00"));
		assertThat(sentTexts()).hasSize(2).last().isEqualTo("""
			서버 오류가 났다
			2026-12-23 10:01:00부터 99건
			- 80건 POST /orders IllegalStateException
			- 19건 GET /orders/{orderId} NullPointerException
			마지막 traceId: trace-last""");
	}

	@DisplayName("10분 동안 오류가 없으면 묶음을 보내지 않고, 그 뒤 첫 오류는 바로 알린다")
	@Test
	void record_afterQuietTenMinutes_sendsImmediatelyAgain() {
		record(new IllegalStateException(), ORDER, 1);
		executor.advanceTo(at("10:10:00"));
		assertThat(sentTexts()).hasSize(1);

		executor.advanceTo(at("10:15:00"));
		record(new IllegalStateException(), ORDER, 1);
		executor.runPending();

		assertThat(sentTexts()).hasSize(2).last().asString().contains("2026-12-23 10:15:00부터 1건");
	}

	@DisplayName("묶음을 보낸 뒤에 난 오류는 바로 알리지 않고 다음 10분에 알린다")
	@Test
	void record_afterBundle_waitsForNextTenMinutes() {
		record(new IllegalStateException(), ORDER, 1);
		executor.advanceTo(at("10:05:00"));
		record(new IllegalStateException(), ORDER, 1);
		executor.advanceTo(at("10:10:00"));
		assertThat(sentTexts()).hasSize(2);

		executor.advanceTo(at("10:11:00"));
		record(new IllegalStateException(), ORDER, 1);
		executor.advanceTo(at("10:19:59"));
		assertThat(sentTexts()).hasSize(2);
		executor.advanceTo(at("10:20:00"));

		assertThat(sentTexts()).hasSize(3).last().asString().contains("2026-12-23 10:11:00부터 1건");
	}

	@DisplayName("오류가 일곱 종류면 건수가 많은 다섯 종류와 나머지 종류 수를 싣고 전체 건수는 모두 더한다")
	@Test
	void record_moreThanFiveOrigins_listsTopFiveAndRemainder() {
		record(new IllegalStateException(), ORDER, 1);
		executor.runPending();
		for (int count = 1; count <= 7; count++) {
			record(new IllegalStateException(), "GET /test/" + count, count);
		}
		executor.advanceTo(at("10:10:00"));

		assertThat(sentTexts().get(1)).isEqualTo("""
			서버 오류가 났다
			2026-12-23 10:00:00부터 28건
			- 7건 GET /test/7 IllegalStateException
			- 6건 GET /test/6 IllegalStateException
			- 5건 GET /test/5 IllegalStateException
			- 4건 GET /test/4 IllegalStateException
			- 3건 GET /test/3 IllegalStateException
			- 그 밖 2종
			마지막 traceId: trace""");
	}

	@DisplayName("가장 안쪽 원인이 다르면 겉 예외와 주소가 같아도 따로 센다")
	@Test
	void record_whenInnermostCauseDiffers_countsSeparately() {
		record(new IllegalStateException(), ORDER, 1);
		executor.runPending();
		record(new DataAccessResourceFailureException("DB", new SocketException()), ORDER, 2);
		record(new DataAccessResourceFailureException("DB", new SQLException()), ORDER, 1);
		executor.advanceTo(at("10:10:00"));

		assertThat(sentTexts().get(1)).contains(
			"- 2건 POST /orders DataAccessResourceFailureException(SocketException)",
			"- 1건 POST /orders DataAccessResourceFailureException(SQLException)");
	}

	@DisplayName("보내기가 거절되면 주소 없는 ERROR 로그 하나만 남기고, 못 보낸 건수를 10분 뒤 묶음에 더한다")
	@Test
	void send_whenSlackRejects_addsCountToNextBundle() {
		FakeSlackWebhook webhook = channels.webhook(OpsAlertKind.SERVER_ERROR);
		webhook.respond(500, "");
		alert.record(new IllegalStateException(), ORDER, "trace-first");
		executor.runPending();
		webhook.respond(200, "ok");

		assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.ERROR).singleElement()
			.satisfies(event -> {
				assertThat(event.getFormattedMessage()).doesNotContain(FakeSlackWebhook.SECRET);
				assertThat(event.getThrowableProxy().getMessage()).doesNotContain(FakeSlackWebhook.SECRET);
				assertThat(event.getThrowableProxy().getCause()).isNull();
			});

		executor.advanceTo(at("10:05:00"));
		alert.record(new IllegalStateException(), ORDER, "trace-second");
		alert.record(new NullPointerException(), ORDER_DETAIL, "trace-third");
		executor.advanceTo(at("10:09:59"));
		assertThat(sentTexts()).hasSize(1);
		executor.advanceTo(at("10:10:00"));

		assertThat(sentTexts()).hasSize(2).last().isEqualTo("""
			서버 오류가 났다
			2026-12-23 10:00:00부터 3건
			- 2건 POST /orders IllegalStateException
			- 1건 GET /orders/{orderId} NullPointerException
			마지막 traceId: trace-third""");
		executor.advanceTo(at("10:30:00"));
		assertThat(sentTexts()).hasSize(2);
	}

	@DisplayName("서버 오류 주소가 비어 있으면 보내지 않고 알림 문구를 WARN 로그로 남긴다")
	@Test
	void send_whenUrlBlank_logsTextAsWarn() {
		alert = new ServerErrorAlert(executor.clock(), executor,
			channels.senderWithUrl(OpsAlertKind.SERVER_ERROR, ""));

		alert.record(new IllegalStateException(), ORDER, "trace-1");
		executor.advanceTo(at("10:10:00"));

		channels.assertNothingSent();
		assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).singleElement()
			.extracting(ILoggingEvent::getFormattedMessage).asString()
			.contains("서버 오류가 났다", "- 1건 POST /orders IllegalStateException", "trace-1");
	}

	@DisplayName("예외와 원인의 메시지에 든 이메일은 알림에 나오지 않는다")
	@Test
	void record_whenMessageHasEmail_doesNotSendMessage() {
		String message = "Duplicate entry 'a@b.com' for key";
		alert.record(new DataIntegrityViolationException(message, new SQLException(message)), ORDER, "trace-1");
		executor.runPending();

		assertThat(channels.onlyTextSentTo(OpsAlertKind.SERVER_ERROR))
			.contains("DataIntegrityViolationException(SQLException)")
			.doesNotContain("a@b.com", "Duplicate");
	}

	@DisplayName("요청이 틀렸거나 회원이 연결을 끊어 난 예외는 세지 않는다")
	@ParameterizedTest
	@MethodSource("notServerErrors")
	void record_whenNotServerError_doesNotCount(Exception ex) {
		alert.record(ex, ORDER, "trace-1");
		executor.advanceTo(at("10:20:00"));

		channels.assertNothingSent();
	}

	static Stream<Exception> notServerErrors() {
		return Stream.of(
			new NoResourceFoundException(HttpMethod.GET, "/missing"),
			new HttpRequestMethodNotSupportedException("PATCH"),
			new TypeMismatchException("abc", Long.class),
			new ClientAbortException(new IOException("Broken pipe")),
			new HttpMessageNotWritableException("쓰기 실패",
				new AsyncRequestNotUsableException("응답을 쓸 수 없음", new IOException("Connection reset by peer"))));
	}

	@DisplayName("서버 탓인 변환 실패, 5xx로 분류된 예외, 연결 끊김과 같은 문구를 가진 DB 예외는 센다")
	@ParameterizedTest
	@MethodSource("serverErrors")
	void record_whenServerError_counts(Exception ex) {
		alert.record(ex, ORDER, "trace-1");
		executor.runPending();

		assertThat(channels.onlyTextSentTo(OpsAlertKind.SERVER_ERROR)).contains(ex.getClass().getSimpleName());
	}

	static Stream<Exception> serverErrors() {
		return Stream.of(
			new ConversionNotSupportedException("abc", Clock.class, null),
			new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR),
			new DataAccessResourceFailureException("DB",
				new SQLException("Connection reset by peer", new SocketException("Broken pipe"))));
	}

	@DisplayName("Slack이 답하지 않는 동안에도 오류를 기록하는 스레드는 기다리지 않는다")
	@Test
	@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void record_whenSlackSilent_returnsWithoutWaiting() {
		FakeSlackWebhook webhook = channels.webhook(OpsAlertKind.SERVER_ERROR);
		webhook.neverRespond();
		OpsAlertExecutor realExecutor = new OpsAlertExecutor();
		try {
			alert = new ServerErrorAlert(Clock.systemDefaultZone(), realExecutor, senderWaitingLongerThanTest(webhook));

			// 첫 건을 보내는 스레드가 Slack을 기다리는 중에 난 오류도 기다리지 않는다
			alert.record(new IllegalStateException(), ORDER, "trace-1");
			await().until(() -> webhook.received().size() == 1);
			alert.record(new IllegalStateException(), ORDER, "trace-2");
		} finally {
			realExecutor.shutdown();
		}
	}

	@DisplayName("세다가 예외가 나도 부른 쪽에 던지지 않고 WARN 로그로 남긴다")
	@Test
	void record_whenCountingFails_logsWarnWithoutThrowing() {
		Clock broken = Mockito.mock(Clock.class, invocation -> {
			throw new IllegalStateException("시계 고장");
		});
		alert = new ServerErrorAlert(broken, executor, channels.sender());

		assertThatCode(() -> alert.record(new IllegalStateException(), ORDER, "trace-1")).doesNotThrowAnyException();

		assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).singleElement()
			.satisfies(event -> assertThat(event.getThrowableProxy().getMessage()).isEqualTo("시계 고장"));
	}

	/** 읽기 제한 시간을 테스트 제한 시간보다 길게 두어, 기록하는 스레드가 기다리면 테스트가 실패하게 한다 */
	private static SlackAlertSender senderWaitingLongerThanTest(FakeSlackWebhook webhook) {
		SlackAlertProperties properties = new SlackAlertProperties(
			new SlackAlertProperties.Webhooks(null, null, null, null, null, null, webhook.url(), null, null),
			new SlackAlertProperties.Timeout(Duration.ofSeconds(2), Duration.ofMinutes(5)), false);
		return new SlackAlertSender(properties,
			new SlackWebhookClient(new SlackAlertConfig().slackWebhookRestClient(properties)));
	}

	private void record(Exception ex, String address, int times) {
		for (int i = 0; i < times; i++) {
			alert.record(ex, address, "trace");
		}
	}

	private List<String> sentTexts() {
		return channels.webhook(OpsAlertKind.SERVER_ERROR).received().stream().map(FakeSlackChannels::textOf).toList();
	}

	private static LocalDateTime at(String time) {
		return LocalDateTime.parse("2026-12-23T" + time);
	}
}
