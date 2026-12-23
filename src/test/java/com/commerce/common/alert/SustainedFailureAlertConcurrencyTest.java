package com.commerce.common.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.commerce.common.alert.slack.SlackAlertSender;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;

/** 여러 스레드가 실제 부품에 함께 기록해도 나가는 알림이 하나인지 본다. */
@Tag("concurrency")
class SustainedFailureAlertConcurrencyTest {

	private static final OpsAlertKind KIND = OpsAlertKind.LOGIN_STORE_FAILURE;
	private static final String NAME = "로그인 저장소";
	private static final int THREADS = 32;

	private final SlackAlertSender sender = mock(SlackAlertSender.class);
	private final ManualOpsAlertExecutor executor =
		new ManualOpsAlertExecutor(LocalDateTime.parse("2026-12-23T10:00:00"));
	private final SustainedFailureAlert alert = new SustainedFailureAlert(executor.clock(), executor, sender);
	private final Logger logger = (Logger)LoggerFactory.getLogger(SustainedFailureAlert.class);
	private final RecordFailureLogs logs = new RecordFailureLogs();

	@BeforeEach
	void setUp() {
		logs.start();
		logger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		logger.detachAppender(logs);
	}

	@DisplayName("3분이 된 때 여러 스레드가 동시에 실패를 기록해도 알림은 하나다")
	@Test
	void recordFailure_concurrentlyAtThreeMinutes_sendsOneAlert() throws Exception {
		alert.recordFailure(KIND, NAME, new IllegalStateException());
		executor.advance(Duration.ofMinutes(3));

		runConcurrently(thread -> alert.recordFailure(KIND, NAME, new IllegalStateException()));
		executor.runPending();

		then(sender).should(times(1)).send(eq(KIND), any());
	}

	@DisplayName("실패와 성공을 여러 스레드가 섞어 기록해도 기록 중에 예외가 나지 않는다")
	@Test
	void record_failuresAndSuccessesConcurrently_neverFails() throws Exception {
		alert.recordFailure(KIND, NAME, new IllegalStateException());
		executor.advance(Duration.ofMinutes(3));

		runConcurrently(thread -> {
			for (int i = 0; i < 1_000; i++) {
				String name = NAME + i % 5;
				if (thread % 2 == 0) {
					alert.recordFailure(KIND, name, new IllegalStateException());
				} else {
					alert.recordSuccess(KIND, name);
				}
			}
		});

		assertThat(logs.messages).isEmpty();
	}

	private static void runConcurrently(IntConsumer task) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		List<Future<?>> futures = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
			for (int i = 0; i < THREADS; i++) {
				int thread = i;
				futures.add(pool.submit(() -> {
					start.await();
					task.accept(thread);
					return null;
				}));
			}
			start.countDown();
			for (Future<?> future : futures) {
				future.get(30, TimeUnit.SECONDS);
			}
		}
	}

	/** 기록 중에 난 예외는 던져지지 않고 로그로만 남아 로그로 본다 */
	private static final class RecordFailureLogs extends AppenderBase<ILoggingEvent> {

		private final List<String> messages = new ArrayList<>();

		@Override
		protected void append(ILoggingEvent event) {
			messages.add(event.getFormattedMessage());
		}
	}
}
