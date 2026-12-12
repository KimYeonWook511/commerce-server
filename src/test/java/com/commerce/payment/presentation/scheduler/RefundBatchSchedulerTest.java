package com.commerce.payment.presentation.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

class RefundBatchSchedulerTest {

	/** 진입점마다 가리켜야 하는 풀 */
	private static final Map<String, String> EXPECTED_SCHEDULERS = Map.of(
		"dispatch", PaymentSchedulerConfig.REFUND_SCHEDULER_BEAN,
		"reconcile", PaymentSchedulerConfig.REFUND_SCHEDULER_BEAN,
		"recheck", PaymentSchedulerConfig.REFUND_SCHEDULER_BEAN,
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

	@DisplayName("네 배치 모두 앞 차례가 끝난 뒤 10초 쉬고 다시 돈다")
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

	private static List<Method> scheduledMethods() {
		return Arrays.stream(RefundBatchScheduler.class.getDeclaredMethods())
			.filter(method -> method.isAnnotationPresent(Scheduled.class))
			.toList();
	}
}
