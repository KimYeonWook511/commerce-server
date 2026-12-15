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

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.policy.PaymentPostProcessPolicy;
import com.commerce.payment.domain.policy.PgLookupAction;
import com.commerce.payment.domain.policy.PgLookupVerdict;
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

	@DisplayName("그런 결제가 없다고 답하는 결제는 승인 요청 뒤 19분 10초 안에 실패로 끝난다")
	@Test
	void paymentPolicy_whenPgKeepsAnsweringNotFound_failsWithinNineteenMinutesTenSeconds() {
		runner.run(context -> {
			PaymentPostProcessPolicy policy = context.getBean(PaymentPostProcessPolicy.class);
			Payment attempt = Payment.start(1L, 1L, PaymentPg.TOSSPAYMENTS, "PAY-1", "IDEM-1", 10_000);
			attempt.markInProgress("tgen_sent", NOW);

			assertThat(firstNotFoundFailAt(policy, attempt))
				.isBeforeOrEqualTo(NOW.plusMinutes(19).plusSeconds(10));
		});
	}

	/**
	 * 답을 기다리는 결제가 가장 늦게 처음 집히는 승인 요청 40초 뒤부터 10초 주기마다 대상 조회의 조건대로 집고,
	 * 집을 때마다 그런 결제가 없다는 답으로 판정해 처음 실패로 끝나는 주기 시각을 돌려준다.
	 */
	private static LocalDateTime firstNotFoundFailAt(PaymentPostProcessPolicy policy, Payment attempt) {
		int reconcileCount = 0;
		LocalDateTime lastReconcileAt = null;
		for (LocalDateTime at = NOW.plusSeconds(40); at.isBefore(NOW.plusHours(1)); at = at.plusSeconds(10)) {
			if (!isPicked(policy.reconcileWindows(at), reconcileCount, lastReconcileAt)) {
				continue;
			}
			if (PgLookupVerdict.decide(attempt, PgLookupAnswer.notFound(), at) == PgLookupAction.FAIL_NOT_FOUND) {
				return at;
			}
			reconcileCount++;
			lastReconcileAt = at;
		}
		throw new AssertionError("승인 요청 뒤 1시간 안에 실패로 끝나지 않았다");
	}

	private static boolean isPicked(List<ReconcileWindow> windows, int reconcileCount, LocalDateTime lastReconcileAt) {
		return windows.stream().anyMatch(window -> window.minReconcileCount() <= reconcileCount
			&& reconcileCount <= window.maxReconcileCount()
			&& (lastReconcileAt == null || lastReconcileAt.isBefore(window.reconciledBefore())));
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
