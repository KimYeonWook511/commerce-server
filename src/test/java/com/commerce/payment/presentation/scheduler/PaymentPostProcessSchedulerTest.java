package com.commerce.payment.presentation.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.stubbing.Answer;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.scheduling.ScheduledJobRunner;
import com.commerce.payment.application.usecase.NotifyPaymentUseCase;
import com.commerce.payment.application.usecase.NotifyRefundUseCase;
import com.commerce.payment.application.usecase.ReconcilePaymentUseCase;

class PaymentPostProcessSchedulerTest {

	/** 대사 전용 풀에서 돌아야 하는 진입점 */
	private static final Set<String> RECONCILE_METHODS = Set.of("reconcile");

	@DisplayName("대사는 대사 전용 풀에서, 나머지 후처리는 후처리 풀에서 돈다")
	@Test
	void scheduledMethods_whenDeclared_targetTheirOwnPool() {
		assertThat(scheduledMethods()).allSatisfy(method -> {
			String expected = RECONCILE_METHODS.contains(method.getName())
				? PaymentSchedulerConfig.RECONCILE_SCHEDULER_BEAN
				: PaymentSchedulerConfig.SCHEDULER_BEAN;
			assertThat(method.getAnnotation(Scheduled.class).scheduler())
				// 대사가 나머지와 같은 풀에 있으면 밀린 대사가 스레드를 오래 잡아 통지가 굶고,
				// 풀 지정을 빠뜨리면 공용 풀에서 돌아 결제사 지연이 주문 만료·재고 복구로 번진다.
				// 둘 다 실행 중에는 아무 증상이 없어 이 검사가 아니면 드러나지 않는다.
				.as("%s 가 가리키는 풀이 다르다", method.getName())
				.isEqualTo(expected);
		});
	}

	@DisplayName("대사 진입점을 빠짐없이 센다 — 새로 붙인 대사가 검사 밖으로 새지 않는다")
	@Test
	void reconcileMethods_whenDeclared_areAllAccountedFor() {
		List<String> declared = scheduledMethods().stream()
			.map(Method::getName)
			.filter(RECONCILE_METHODS::contains)
			.toList();

		assertThat(declared).containsExactlyInAnyOrderElementsOf(RECONCILE_METHODS);
	}

	@DisplayName("실제 설정에서 결제 대사는 매분 0초부터 10초마다 돈다")
	@Test
	void reconcileCron_withDefaultConfig_firesEveryTenSeconds() throws NoSuchMethodException {
		String cron = PaymentPostProcessScheduler.class.getDeclaredMethod("reconcile")
			.getAnnotation(Scheduled.class).cron();

		new ApplicationContextRunner()
			.withInitializer(new ConfigDataApplicationContextInitializer())
			.run(context -> {
				CronExpression schedule =
					CronExpression.parse(context.getEnvironment().resolveRequiredPlaceholders(cron));
				LocalDateTime noon = LocalDateTime.of(2026, 1, 1, 12, 0);

				assertThat(Stream.iterate(schedule.next(noon.plusSeconds(3)), schedule::next).limit(3))
					.containsExactly(noon.plusSeconds(10), noon.plusSeconds(20), noon.plusSeconds(30));
			});
	}

	@DisplayName("정기 작업이 실패하면 자기 작업 이름으로 기록하고 예외를 그대로 던진다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("scheduledJobs")
	void scheduledMethods_whenUseCaseFails_recordFailureUnderJobNameAndRethrow(
		String jobName, Consumer<PaymentPostProcessScheduler> entryPoint
	) {
		IllegalStateException failure = new IllegalStateException();
		SustainedFailureAlert alert = mock(SustainedFailureAlert.class);
		Answer<Object> failing = invocation -> {
			throw failure;
		};
		PaymentPostProcessScheduler scheduler = new PaymentPostProcessScheduler(
			mock(ReconcilePaymentUseCase.class, failing),
			mock(NotifyPaymentUseCase.class, failing),
			mock(NotifyRefundUseCase.class, failing),
			new ScheduledJobRunner(alert));

		assertThatThrownBy(() -> entryPoint.accept(scheduler)).isSameAs(failure);

		then(alert).should().recordFailure(OpsAlertKind.SCHEDULED_JOB_FAILURE, jobName, failure);
	}

	static Stream<Arguments> scheduledJobs() {
		return Stream.of(
			arguments("결제 대사", (Consumer<PaymentPostProcessScheduler>)PaymentPostProcessScheduler::reconcile),
			arguments("결제 통지", (Consumer<PaymentPostProcessScheduler>)PaymentPostProcessScheduler::notifyStalled),
			arguments("환불 통지", (Consumer<PaymentPostProcessScheduler>)PaymentPostProcessScheduler::notifyStalledRefunds));
	}

	private static List<Method> scheduledMethods() {
		List<Method> scheduled = Arrays.stream(PaymentPostProcessScheduler.class.getDeclaredMethods())
			.filter(method -> method.isAnnotationPresent(Scheduled.class))
			.toList();
		assertThat(scheduled).isNotEmpty();
		return scheduled;
	}
}
