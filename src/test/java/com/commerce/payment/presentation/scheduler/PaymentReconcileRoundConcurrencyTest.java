package com.commerce.payment.presentation.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.scheduling.ScheduledJobRunner;
import com.commerce.payment.application.usecase.NotifyPaymentUseCase;
import com.commerce.payment.application.usecase.NotifyRefundUseCase;
import com.commerce.payment.application.usecase.ReconcilePaymentUseCase;

/**
 * 결제 대사를 실제 진입점과 실제 풀 구성으로 띄워, 한 회차가 주기를 넘겨 돌 때 다음 회차가 어떻게 되는지 본다. 주기만
 * 1초로 줄이고, 대사 유스케이스는 테스트가 놓을 때까지 회차를 붙잡는 대역으로 바꾼다.
 */
@Tag("concurrency")
class PaymentReconcileRoundConcurrencyTest {

	private static final Duration LONGER_THAN_TWO_PERIODS = Duration.ofSeconds(3);
	private static final Duration TIMEOUT = Duration.ofSeconds(15);

	/** 테스트 프로필은 진입점을 띄우지 않아 직접 빈으로 등록한다 */
	@Configuration
	@EnableScheduling
	static class ReconcileEntryPoint {

		@Bean
		PaymentPostProcessScheduler paymentPostProcessScheduler(ReconcilePaymentUseCase reconcilePaymentUseCase) {
			return new PaymentPostProcessScheduler(reconcilePaymentUseCase, mock(NotifyPaymentUseCase.class),
				mock(NotifyRefundUseCase.class), new ScheduledJobRunner(mock(SustainedFailureAlert.class)));
		}
	}

	private final List<Instant> roundStarts = new CopyOnWriteArrayList<>();
	private final CountDownLatch releaseRound = new CountDownLatch(1);
	private final ReconcilePaymentUseCase reconcilePaymentUseCase = mock(ReconcilePaymentUseCase.class);

	// run이 끝나면 컨텍스트가 닫혀 주기 실행이 다른 테스트에 남지 않는다.
	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withInitializer(new ConfigDataApplicationContextInitializer())
		.withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
		.withUserConfiguration(PaymentSchedulerConfig.class, ReconcileEntryPoint.class)
		.withBean(ReconcilePaymentUseCase.class, () -> reconcilePaymentUseCase)
		.withPropertyValues("payment.postprocess.reconcile.cron=* * * * * *");

	@BeforeEach
	void setUp() {
		willAnswer(invocation -> {
			roundStarts.add(Instant.now());
			releaseRound.await(1, TimeUnit.MINUTES);
			return null;
		}).given(reconcilePaymentUseCase).reconcile();
	}

	@DisplayName("대사 한 회차가 끝나지 않으면 주기가 여러 번 지나도 다음 회차가 시작하지 않는다")
	@Test
	void reconcile_whileRoundIsRunning_doesNotStartNextRound() {
		runner.run(context -> {
			// Given
			await().atMost(TIMEOUT).until(() -> !roundStarts.isEmpty());

			// When · Then
			await().during(LONGER_THAN_TWO_PERIODS).atMost(TIMEOUT)
				.untilAsserted(() -> assertThat(roundStarts).hasSize(1));
		});
	}

	@DisplayName("주기를 여러 번 넘긴 회차가 끝나면 건너뛴 만큼 몰아서 돌지 않고 다음 주기부터 한 번씩 돈다")
	@Test
	void reconcile_whenLongRoundEnds_doesNotCatchUpSkippedRounds() {
		runner.run(context -> {
			// Given
			await().atMost(TIMEOUT).until(() -> !roundStarts.isEmpty());
			Instant skippedTwoPeriods = roundStarts.getFirst().plus(LONGER_THAN_TWO_PERIODS);
			await().atMost(TIMEOUT).until(() -> Instant.now().isAfter(skippedTwoPeriods));
			int startedBeforeRelease = roundStarts.size();

			// When
			releaseRound.countDown();

			// Then
			await().atMost(TIMEOUT).until(() -> roundStarts.size() >= startedBeforeRelease + 2);
			assertThat(List.copyOf(roundStarts).stream().skip(startedBeforeRelease))
				.extracting(start -> start.truncatedTo(ChronoUnit.SECONDS))
				.doesNotHaveDuplicates();
		});
	}
}
