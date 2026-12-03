package com.commerce.payment.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RefundPostProcessPolicyTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);

	private final RefundPostProcessPolicy policy =
		new RefundPostProcessPolicy(Duration.ofHours(1), Duration.ofHours(2));

	@DisplayName("통지 승급과 간격을 시각으로 바꿔 준다")
	@Test
	void thresholds_whenAsked_areDerivedFromTheGivenTime() {
		assertThat(policy.createdBeforeForNotify(NOW)).isEqualTo(NOW.minusHours(1));
		assertThat(policy.notifiedBefore(NOW)).isEqualTo(NOW.minusHours(2));
	}
}
