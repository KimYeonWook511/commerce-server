package com.commerce.common.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.commerce.common.alert.slack.SlackAlertSender;
import com.commerce.common.alert.slack.SlackWebhookException;

/** 여러 스레드가 실제 집계에 함께 기록해도 알림에 실린 건수의 합이 난 오류 수와 같은지 본다. */
@Tag("concurrency")
class ServerErrorAlertConcurrencyTest {

	private static final Pattern TOTAL = Pattern.compile("부터 (\\d+)건\n");

	private final SlackAlertSender sender = mock(SlackAlertSender.class);
	private final List<Integer> sentTotals = new CopyOnWriteArrayList<>();

	@DisplayName("요청 100개가 동시에 서버 오류로 끝나면 10분 뒤까지 알림은 많아야 둘이고 건수의 합은 100이다")
	@Test
	void record_hundredConcurrentErrors_sendsAtMostTwoAlertsAddingUpToHundred() throws Exception {
		recordSentTotals();
		ManualOpsAlertExecutor executor = new ManualOpsAlertExecutor(LocalDateTime.parse("2026-12-23T10:00:00"));
		ServerErrorAlert alert = new ServerErrorAlert(executor.clock(), executor, sender);

		recordConcurrently(alert, 100, 1);
		executor.advance(Duration.ofMinutes(10));

		assertThat(sentTotals).hasSizeBetween(1, 2);
		assertThat(sentTotal()).isEqualTo(100);
	}

	@DisplayName("보내는 스레드가 묶음을 꺼내고 닫고 되돌려 넣는 동안 오류가 더 나도 빠지거나 두 번 세는 건수가 없다")
	@Test
	void record_whileSenderDrainsClosesAndRestores_losesNothing() throws Exception {
		int threads = 16;
		int errorsPerThread = 2_000;
		AtomicInteger attempts = new AtomicInteger();
		willAnswer(invocation -> {
			if (attempts.incrementAndGet() % 3 == 0) {
				throw new SlackWebhookException("거절");
			}
			return sentTotals.add(totalOf(invocation.getArgument(1)));
		}).given(sender).send(eq(OpsAlertKind.SERVER_ERROR), any());
		OpsAlertExecutor executor = new OpsAlertExecutor() {
			/** 10분을 기다리지 않고 이어서 돌려, 꺼내기와 닫기가 기록과 계속 겹치게 한다 */
			@Override
			public void schedule(Runnable task, Duration delay) {
				super.schedule(task, Duration.ZERO);
			}
		};
		try {
			ServerErrorAlert alert = new ServerErrorAlert(Clock.systemDefaultZone(), executor, sender);

			recordConcurrently(alert, threads, errorsPerThread);

			await().untilAsserted(() -> assertThat(sentTotal()).isEqualTo(threads * errorsPerThread));
			// 남은 건수가 있으면 다음 오류의 알림에 함께 실린다
			alert.record(new IllegalStateException(), "GET /last", "trace");
			await().untilAsserted(() -> assertThat(sentTotal()).isEqualTo(threads * errorsPerThread + 1));
			assertThat(sentTotals.get(sentTotals.size() - 1)).isEqualTo(1);
		} finally {
			executor.shutdown();
		}
	}

	private void recordSentTotals() {
		willAnswer(invocation -> sentTotals.add(totalOf(invocation.getArgument(1))))
			.given(sender).send(eq(OpsAlertKind.SERVER_ERROR), any());
	}

	private static void recordConcurrently(ServerErrorAlert alert, int threads, int errorsPerThread) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		List<Future<?>> futures = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
			for (int i = 0; i < threads; i++) {
				String address = "GET /test/" + i % 3;
				futures.add(pool.submit(() -> {
					start.await();
					for (int n = 0; n < errorsPerThread; n++) {
						alert.record(new IllegalStateException(), address, "trace");
					}
					return null;
				}));
			}
			start.countDown();
			for (Future<?> future : futures) {
				future.get(30, TimeUnit.SECONDS);
			}
		}
	}

	private int sentTotal() {
		return sentTotals.stream().mapToInt(Integer::intValue).sum();
	}

	private static int totalOf(String text) {
		Matcher matcher = TOTAL.matcher(text);
		assertThat(matcher.find()).isTrue();
		return Integer.parseInt(matcher.group(1));
	}
}
