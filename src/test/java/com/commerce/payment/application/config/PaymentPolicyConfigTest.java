package com.commerce.payment.application.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.commerce.payment.domain.policy.PaymentPostProcessPolicy;
import com.commerce.payment.domain.policy.ReconcileWindow;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;

/** 실제 설정 파일로 만든 정책이 결제와 환불을 각각 어떤 간격으로 다시 집는지 확인한다 */
class PaymentPolicyConfigTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);
	private static final Duration TICK = Duration.ofNanos(1_000);

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withInitializer(new ConfigDataApplicationContextInitializer())
		.withInitializer(context -> context.getBeanFactory()
			.setConversionService(ApplicationConversionService.getSharedInstance()))
		.withUserConfiguration(PaymentPolicyConfig.class);

	@DisplayName("결제는 첫 확인을 간격 없이 하고 그 뒤 10초·30초·2분·5분·10분 간격으로 다시 집는다")
	@Test
	void paymentPolicy_withDefaultConfig_startsWithoutInterval() {
		runner.run(context -> assertThat(intervals(
			context.getBean(PaymentPostProcessPolicy.class).reconcileWindows(NOW)))
			.containsExactly(Duration.ZERO, Duration.ofSeconds(10), Duration.ofSeconds(30),
				Duration.ofMinutes(2), Duration.ofMinutes(5), Duration.ofMinutes(10)));
	}

	@DisplayName("결과를 모르는 환불은 집은 횟수마다 10초·30초·2분·5분·10분, 그 뒤로 10분이 지나야 다시 집는다")
	@ParameterizedTest(name = "집은 횟수 {0} → {1}초")
	@CsvSource({"0,10", "1,30", "2,120", "3,300", "4,600", "9,600"})
	void refundPolicy_withDefaultConfig_waitsThatInterval(int reconcileCount, long seconds) {
		runner.run(context -> {
			RefundPostProcessPolicy policy = context.getBean(RefundPostProcessPolicy.class);
			LocalDateTime boundary = NOW.minusSeconds(seconds);

			assertThat(isDue(policy, reconcileCount, boundary)).isFalse();
			assertThat(isDue(policy, reconcileCount, boundary.minus(TICK))).isTrue();
		});
	}

	@DisplayName("결제의 간격표만 바꾸면 환불의 간격은 그대로다")
	@Test
	void refundPolicy_whenPaymentIntervalsChanged_keepsItsOwn() {
		runner.withPropertyValues("payment.postprocess.reconcile.intervals=1s,2s")
			.run(context -> {
				assertThat(intervals(context.getBean(PaymentPostProcessPolicy.class).reconcileWindows(NOW)))
					.containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2));
				assertThat(intervals(context.getBean(RefundPostProcessPolicy.class).reconcileWindows(NOW)))
					.containsExactly(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(2),
						Duration.ofMinutes(5), Duration.ofMinutes(10));
			});
	}

	/** 집은 적이 없으면 마지막으로 보낸 때부터 잰다 */
	private static boolean isDue(RefundPostProcessPolicy policy, int reconcileCount, LocalDateTime base) {
		return reconcileCount == 0
			? policy.isReconcileDue(reconcileCount, null, base, NOW)
			: policy.isReconcileDue(reconcileCount, base, NOW.minusHours(1), NOW);
	}

	private static List<Duration> intervals(List<ReconcileWindow> windows) {
		return windows.stream().map(window -> Duration.between(window.reconciledBefore(), NOW)).toList();
	}
}
