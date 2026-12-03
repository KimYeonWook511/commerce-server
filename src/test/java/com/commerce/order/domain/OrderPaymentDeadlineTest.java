package com.commerce.order.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderPaymentDeadlineTest {

	private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 5, 6, 9, 0);

	private final OrderPaymentDeadline deadline = new OrderPaymentDeadline(Duration.ofMinutes(60));

	@DisplayName("만료 시점은 생성 시각에 결제 기한을 더한 시각이다")
	@Test
	void expiresAt_whenAsked_addsPaymentWindow() {
		assertThat(deadline.expiresAt(CREATED_AT)).isEqualTo(CREATED_AT.plusMinutes(60));
	}

	@DisplayName("만료 시점과 같은 시각에 고르는 생성 시각 상한은 그 주문의 생성 시각이다")
	@Test
	void latestExpiredCreatedAt_whenAtExpiry_includesThatOrder() {
		LocalDateTime expiresAt = deadline.expiresAt(CREATED_AT);

		assertThat(deadline.latestExpiredCreatedAt(expiresAt)).isEqualTo(CREATED_AT);
	}
}
