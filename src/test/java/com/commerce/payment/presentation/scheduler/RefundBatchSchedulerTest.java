package com.commerce.payment.presentation.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.stubbing.Answer;
import org.springframework.scheduling.annotation.Scheduled;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.scheduling.ScheduledJobRunner;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.HandOverOverdueRefundUseCase;
import com.commerce.payment.application.usecase.ReconcileRefundUseCase;

class RefundBatchSchedulerTest {

	/** 진입점마다 가리켜야 하는 풀 */
	private static final Map<String, String> EXPECTED_SCHEDULERS = Map.of(
		"dispatch", PaymentSchedulerConfig.REFUND_SCHEDULER_BEAN,
		"reconcile", PaymentSchedulerConfig.REFUND_SCHEDULER_BEAN,
		"handOver", PaymentSchedulerConfig.REFUND_HAND_OVER_SCHEDULER_BEAN);

	@DisplayName("결제사를 부르는 환불 배치는 환불 풀에서, 1시간 넘기기는 자기 스레드에서 돈다")
	@Test
	void scheduledMethods_whenDeclared_targetTheirOwnPool() {
		List<Method> scheduled = scheduledMethods();

		// 1시간 넘기기가 환불 풀에 섞이면 결제사가 답하지 않는 동안 스레드를 얻지 못하고, 풀 지정을 빠뜨리면 공용 풀에서
		// 돌아 결제사 지연이 주문 만료·재고 복구로 번진다. 둘 다 실행 중에는 증상이 없어 이 검사가 아니면 드러나지 않는다.
		assertThat(scheduled).extracting(Method::getName)
			.containsExactlyInAnyOrderElementsOf(EXPECTED_SCHEDULERS.keySet());
		assertThat(scheduled).allSatisfy(method -> assertThat(method.getAnnotation(Scheduled.class).scheduler())
			.as("%s 가 가리키는 풀이 다르다", method.getName())
			.isEqualTo(EXPECTED_SCHEDULERS.get(method.getName())));
	}

	@DisplayName("세 배치 모두 앞 차례가 끝난 뒤 10초 쉬고 다시 돈다")
	@Test
	void scheduledMethods_whenDeclared_runWithTenSecondFixedDelay() {
		assertThat(scheduledMethods()).allSatisfy(method -> {
			Scheduled scheduled = method.getAnnotation(Scheduled.class);
			assertThat(scheduled.fixedDelay()).as(method.getName()).isEqualTo(10);
			assertThat(scheduled.timeUnit()).as(method.getName()).isEqualTo(TimeUnit.SECONDS);
			assertThat(scheduled.cron()).as(method.getName()).isEmpty();
			assertThat(scheduled.fixedRate()).as(method.getName()).isEqualTo(-1);
		});
	}

	@DisplayName("정기 작업이 실패하면 자기 작업 이름으로 기록하고 예외를 그대로 던진다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("scheduledJobs")
	void scheduledMethods_whenUseCaseFails_recordFailureUnderJobNameAndRethrow(
		String jobName, Consumer<RefundBatchScheduler> entryPoint
	) {
		IllegalStateException failure = new IllegalStateException();
		SustainedFailureAlert alert = mock(SustainedFailureAlert.class);
		Answer<Object> failing = invocation -> {
			throw failure;
		};
		RefundBatchScheduler scheduler = new RefundBatchScheduler(
			mock(DispatchRefundUseCase.class, failing),
			mock(ReconcileRefundUseCase.class, failing),
			mock(HandOverOverdueRefundUseCase.class, failing),
			new ScheduledJobRunner(alert));

		assertThatThrownBy(() -> entryPoint.accept(scheduler)).isSameAs(failure);

		then(alert).should().recordFailure(OpsAlertKind.SCHEDULED_JOB_FAILURE, jobName, failure);
	}

	static Stream<Arguments> scheduledJobs() {
		return Stream.of(
			arguments("환불 발송", (Consumer<RefundBatchScheduler>)RefundBatchScheduler::dispatch),
			arguments("환불 대사", (Consumer<RefundBatchScheduler>)RefundBatchScheduler::reconcile),
			arguments("환불 1시간 넘기기", (Consumer<RefundBatchScheduler>)RefundBatchScheduler::handOver));
	}

	private static List<Method> scheduledMethods() {
		return Arrays.stream(RefundBatchScheduler.class.getDeclaredMethods())
			.filter(method -> method.isAnnotationPresent(Scheduled.class))
			.toList();
	}
}
