package com.commerce.common.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.ConnectException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.CannotCreateTransactionException;

import com.commerce.common.alert.slack.FakeSlackChannels;
import com.commerce.common.alert.slack.FakeSlackWebhook;
import com.commerce.common.scheduling.ScheduledJobRunner;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** 가짜 webhook 서버로 실제로 보내고, 시각은 손으로 움직여 알리는 때의 경계와 문구를 본다. */
@DisplayName("이어지는 실패 알림")
class SustainedFailureAlertTest {

	private static final OpsAlertKind JOB = OpsAlertKind.SCHEDULED_JOB_FAILURE;
	private static final String DISPATCH = "환불 발송";
	private static final String RECONCILE = "결제 대사";
	private static final String EXPIRE = "주문 만료";

	private final ManualOpsAlertExecutor executor = new ManualOpsAlertExecutor(at("10:00:00"));
	private FakeSlackChannels channels;
	private SustainedFailureAlert alert;
	private Logger rootLogger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() throws IOException {
		channels = new FakeSlackChannels();
		alert = new SustainedFailureAlert(executor.clock(), executor, channels.sender());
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

	@DisplayName("실패한 뒤 성공하면 알리지 않고, 다음 실패부터 처음 실패한 때를 다시 잡는다")
	@Test
	void recordFailure_afterSuccess_startsOver() {
		failAt("10:00:00", DISPATCH);
		executor.advanceTo(at("10:00:10"));
		alert.recordSuccess(JOB, DISPATCH);

		failAt("10:05:00", DISPATCH);
		failAt("10:07:59", DISPATCH);
		channels.assertNothingSent();
		failAt("10:08:00", DISPATCH);

		assertThat(channels.onlyTextSentTo(JOB)).contains("- 환불 발송: 2026-12-23 10:05:00부터");
	}

	@DisplayName("성공 없이 3분이 지난 실패에서 정기 작업 실패 주소로 이름, 처음 실패한 시각, 가장 안쪽 원인까지의 마지막 예외 종류를 알린다")
	@Test
	void recordFailure_atThreeMinutes_sendsToScheduledJobFailureWebhook() {
		failAt("10:00:00", DISPATCH);
		failAt("10:02:59", DISPATCH);
		channels.assertNothingSent();

		executor.advanceTo(at("10:03:00"));
		alert.recordFailure(JOB, DISPATCH, new CannotCreateTransactionException("DB",
			new SQLException(new ConnectException())));
		executor.runPending();

		assertThat(channels.onlyTextSentTo(JOB)).isEqualTo("""
			정기 작업이 계속 실패한다
			- 환불 발송: 2026-12-23 10:00:00부터, 마지막 예외 CannotCreateTransactionException(ConnectException)""");
	}

	@DisplayName("함께 실패하는 작업은 한 번만 실패한 것까지 한 알림에 모으고, 그 작업이 또 실패해도 새로 알리지 않는다")
	@Test
	void recordFailure_whenOtherJobsFailing_sendsOneAlertForAll() {
		failAt("10:00:00", DISPATCH);
		failAt("10:00:00", EXPIRE);
		failAt("10:00:10", RECONCILE);
		failAt("10:03:00", DISPATCH);

		assertThat(channels.onlyTextSentTo(JOB)).isEqualTo("""
			정기 작업이 계속 실패한다
			- 환불 발송: 2026-12-23 10:00:00부터, 마지막 예외 IllegalStateException
			- 주문 만료: 2026-12-23 10:00:00부터, 마지막 예외 IllegalStateException
			- 결제 대사: 2026-12-23 10:00:10부터, 마지막 예외 IllegalStateException""");

		failAt("10:03:10", RECONCILE);
		failAt("10:05:00", EXPIRE);
		assertThat(sentTexts()).hasSize(1);
	}

	@DisplayName("이어지는 실패는 1시간마다 다시 알리고 처음 실패한 시각은 그대로 싣는다")
	@Test
	void recordFailure_whileContinuing_realertsEveryHour() {
		failAt("10:00:00", DISPATCH);
		failAt("10:03:00", DISPATCH);
		failAt("10:30:00", DISPATCH);
		failAt("11:02:59", DISPATCH);
		assertThat(sentTexts()).hasSize(1);

		failAt("11:03:00", DISPATCH);

		assertThat(sentTexts()).hasSize(2).last().asString().contains("- 환불 발송: 2026-12-23 10:00:00부터");
	}

	@DisplayName("알림이 거절되면 주소 없는 ERROR 로그 하나만 남기고 1분이 지난 뒤의 실패에서 다시 보낸다")
	@Test
	void send_whenSlackRejects_resendsAfterOneMinute() {
		FakeSlackWebhook webhook = channels.webhook(JOB);
		webhook.respond(500, "");
		failAt("10:00:00", DISPATCH);
		failAt("10:03:00", DISPATCH);
		webhook.respond(200, "ok");

		assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.ERROR).singleElement()
			.satisfies(event -> {
				assertThat(event.getFormattedMessage()).doesNotContain(FakeSlackWebhook.SECRET);
				assertThat(event.getThrowableProxy().getMessage()).doesNotContain(FakeSlackWebhook.SECRET);
				assertThat(event.getThrowableProxy().getCause()).isNull();
			});

		for (int second = 10; second <= 50; second += 10) {
			failAt("10:03:" + second, DISPATCH);
		}
		assertThat(sentTexts()).hasSize(1);
		failAt("10:04:00", DISPATCH);
		assertThat(sentTexts()).hasSize(2);
		failAt("10:05:00", DISPATCH);
		assertThat(sentTexts()).hasSize(2);
	}

	@DisplayName("보내는 사이 성공한 작업은 알림이 실패해도 이어지는 실패로 되살아나지 않는다")
	@Test
	void send_whenRejectedAfterSuccess_doesNotRevive() {
		channels.webhook(JOB).respond(500, "");
		failAt("10:00:00", DISPATCH);
		executor.advanceTo(at("10:03:00"));
		alert.recordFailure(JOB, DISPATCH, new IllegalStateException());
		alert.recordSuccess(JOB, DISPATCH);
		executor.runPending();

		failAt("10:04:00", DISPATCH);
		failAt("10:06:59", DISPATCH);

		assertThat(sentTexts()).hasSize(1);
	}

	@DisplayName("예외와 원인의 메시지에 든 이메일은 알림에 나오지 않는다")
	@Test
	void recordFailure_whenMessageHasEmail_doesNotSendMessage() {
		String message = "Duplicate entry 'a@b.com' for key";
		failAt("10:00:00", DISPATCH);
		executor.advanceTo(at("10:03:00"));
		alert.recordFailure(JOB, DISPATCH, new DataIntegrityViolationException(message, new SQLException(message)));
		executor.runPending();

		assertThat(channels.onlyTextSentTo(JOB))
			.contains("DataIntegrityViolationException(SQLException)")
			.doesNotContain("a@b.com", "Duplicate");
	}

	@DisplayName("정기 작업이 아닌 종류는 이름 없이 자기 주소로 알리고, 다른 종류의 실패를 함께 싣지 않는다")
	@ParameterizedTest
	@CsvSource({
		"STOCK_RESTORE_PUBLISH_FAILURE, 재고 복구 메시지를 Kafka로 보내지 못한다",
		"LOGIN_STORE_FAILURE, 로그인 저장소에 닿지 못한다"
	})
	void recordFailure_ofOtherKind_sendsToItsOwnWebhook(OpsAlertKind kind, String headline) {
		failAt("10:00:00", DISPATCH);
		alert.recordFailure(kind, "이름", new IllegalStateException());
		executor.advanceTo(at("10:03:00"));
		alert.recordFailure(kind, "이름", new IllegalStateException(new ConnectException()));
		executor.runPending();

		assertThat(channels.onlyTextSentTo(kind)).isEqualTo(headline + "\n"
			+ "2026-12-23 10:00:00부터, 마지막 예외 IllegalStateException(ConnectException)");
	}

	@DisplayName("Slack이 답하지 않는 동안에도 정기 작업은 기다리지 않고 알림이 없을 때와 같은 결과로 끝난다")
	@Test
	@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void run_whenSlackSilent_finishesWithoutWaiting() {
		FakeSlackWebhook webhook = channels.webhook(JOB);
		webhook.neverRespond();
		OpsAlertExecutor realExecutor = new OpsAlertExecutor();
		try {
			alert = new SustainedFailureAlert(executor.clock(), realExecutor,
				channels.senderWithReadTimeout(Duration.ofMinutes(5)));
			ScheduledJobRunner runner = new ScheduledJobRunner(alert);
			IllegalStateException failure = new IllegalStateException();
			Runnable failingRound = () -> runner.run(DISPATCH, () -> {
				throw failure;
			});

			assertThatThrownBy(failingRound::run).isSameAs(failure);
			executor.advanceTo(at("10:03:00"));
			assertThatThrownBy(failingRound::run).isSameAs(failure);

			// 보내는 스레드가 Slack을 기다리는 중에 돈 회차도 기다리지 않는다
			await().until(() -> webhook.received().size() == 1);
			assertThatThrownBy(failingRound::run).isSameAs(failure);
			assertThatCode(() -> runner.run(DISPATCH, () -> { })).doesNotThrowAnyException();
		} finally {
			realExecutor.shutdown();
		}
	}

	@DisplayName("세다가 예외가 나도 정기 작업의 결과는 그대로이고 난 예외는 WARN 로그로 남는다")
	@Test
	void run_whenCountingFails_keepsRoundResultAndLogsWarn() {
		Clock broken = Mockito.mock(Clock.class, invocation -> {
			throw new IllegalStateException("시계 고장");
		});
		ScheduledJobRunner runner = new ScheduledJobRunner(
			new SustainedFailureAlert(broken, executor, channels.sender()));
		IllegalArgumentException failure = new IllegalArgumentException();

		assertThatThrownBy(() -> runner.run(DISPATCH, () -> {
			throw failure;
		})).isSameAs(failure);

		assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).singleElement()
			.satisfies(event -> assertThat(event.getThrowableProxy().getMessage()).isEqualTo("시계 고장"));
	}

	private void failAt(String time, String name) {
		executor.advanceTo(at(time));
		alert.recordFailure(JOB, name, new IllegalStateException());
		executor.runPending();
	}

	private List<String> sentTexts() {
		return channels.webhook(JOB).received().stream().map(FakeSlackChannels::textOf).toList();
	}

	private static LocalDateTime at(String time) {
		return LocalDateTime.parse("2026-12-23T" + time);
	}
}
