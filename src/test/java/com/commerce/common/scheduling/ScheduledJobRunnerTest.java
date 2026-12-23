package com.commerce.common.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.BDDMockito.then;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.AppenderBase;

@ExtendWith(MockitoExtension.class)
class ScheduledJobRunnerTest {

	private static final OpsAlertKind JOB = OpsAlertKind.SCHEDULED_JOB_FAILURE;
	private static final String NAME = "환불 발송";

	@Mock
	private SustainedFailureAlert sustainedFailureAlert;

	@InjectMocks
	private ScheduledJobRunner runner;

	@DisplayName("회차가 끝까지 돌면 성공만 기록한다")
	@Test
	void run_whenJobFinishes_recordsSuccess() {
		runner.run(NAME, () -> { });

		then(sustainedFailureAlert).should().recordSuccess(JOB, NAME);
		then(sustainedFailureAlert).shouldHaveNoMoreInteractions();
	}

	@DisplayName("회차가 예외로 끝나면 실패만 기록하고 같은 예외를 다시 던진다")
	@Test
	void run_whenJobThrows_recordsFailureAndRethrows() {
		IllegalStateException failure = new IllegalStateException();

		assertThatThrownBy(() -> runner.run(NAME, () -> {
			throw failure;
		})).isSameAs(failure);

		then(sustainedFailureAlert).should().recordFailure(JOB, NAME, failure);
		then(sustainedFailureAlert).shouldHaveNoMoreInteractions();
	}

	@DisplayName("작업이 실패를 결과로 돌려주면 예외 없이 끝나고 실패만 기록한다")
	@Test
	void runWithResult_whenJobReturnsFailure_recordsFailureWithoutThrowing() {
		assertThatCode(() -> runner.runWithResult(NAME, () -> ScheduledJobResult.failedWithExitCode("FAILED")))
			.doesNotThrowAnyException();

		then(sustainedFailureAlert).should().recordFailure(JOB, NAME, "FAILED");
		then(sustainedFailureAlert).shouldHaveNoMoreInteractions();
	}

	@DisplayName("회차가 던진 예외는 스케줄러가 ERROR 로그로 남기고 다음 회차가 이어서 돈다")
	@Test
	void run_whenJobThrowsOnScheduler_leavesErrorLogAndNextRoundRuns() {
		IllegalStateException failure = new IllegalStateException("대상 조회 실패");
		AtomicInteger rounds = new AtomicInteger();
		ErrorLogs logs = new ErrorLogs();
		Logger rootLogger = (Logger)LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		logs.start();
		rootLogger.addAppender(logs);
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
		scheduler.initialize();
		try {
			scheduler.scheduleWithFixedDelay(() -> runner.run(NAME, () -> {
				rounds.incrementAndGet();
				throw failure;
			}), Duration.ofMillis(10));

			await().untilAsserted(() -> {
				assertThat(rounds).hasValueGreaterThanOrEqualTo(2);
				assertThat(logs.throwables).hasSizeGreaterThanOrEqualTo(2);
			});
		} finally {
			scheduler.shutdown();
			rootLogger.detachAppender(logs);
		}

		assertThat(logs.throwables).allSatisfy(thrown -> assertThat(thrown).isSameAs(failure));
	}

	private static final class ErrorLogs extends AppenderBase<ILoggingEvent> {

		private final List<Throwable> throwables = new CopyOnWriteArrayList<>();

		@Override
		protected void append(ILoggingEvent event) {
			if (event.getLevel() == Level.ERROR && event.getThrowableProxy() instanceof ThrowableProxy proxy) {
				throwables.add(proxy.getThrowable());
			}
		}
	}
}
