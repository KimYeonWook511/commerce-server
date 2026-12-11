package com.commerce.payment.application.support;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;

@ExtendWith(MockitoExtension.class)
class PgAuthFailureAlertTest {

	private static final LocalDateTime START = LocalDateTime.of(2026, 12, 11, 9, 0);
	private static final String CODE = "UNAUTHORIZED_KEY";

	@Mock
	private NotificationPort notificationPort;

	@Mock
	private Clock clock;

	private PgAuthFailureAlert alert;

	@BeforeEach
	void setUp() {
		RefundPostProcessPolicy policy = new RefundPostProcessPolicy(
			List.of(Duration.ofSeconds(10)), Duration.ofHours(1), Duration.ofHours(1), 100);
		alert = new PgAuthFailureAlert(notificationPort, policy, clock);
		lenient().when(clock.getZone()).thenReturn(ZoneOffset.UTC);
		at(START);
	}

	@DisplayName("인증 실패를 처음 받으면 바로 알리고, 이어지는 동안 1시간 안에는 다시 알리지 않는다")
	@Test
	void onAuthFailure_whenRepeatedWithinInterval_alertsOnce() {
		alert.onAuthFailure(CODE);
		at(START.plusMinutes(59));
		alert.onAuthFailure(CODE);

		then(notificationPort).should(times(1)).notifyPgAuthFailure(CODE, START);
	}

	@DisplayName("인증 실패가 1시간 넘게 이어지면 처음 받은 시각을 실어 다시 알린다")
	@Test
	void onAuthFailure_whenContinuesPastInterval_realertsWithFirstFailedAt() {
		alert.onAuthFailure(CODE);
		at(START.plusHours(1).plusSeconds(1));
		alert.onAuthFailure(CODE);

		then(notificationPort).should(times(2)).notifyPgAuthFailure(CODE, START);
	}

	@DisplayName("결제사 호출이 인증을 통과하면 이어짐이 끝나 다음 인증 실패를 바로 새로 알린다")
	@Test
	void onAuthPassed_endsContinuation() {
		alert.onAuthFailure(CODE);
		alert.onAuthPassed();
		LocalDateTime again = START.plusMinutes(5);
		at(again);
		alert.onAuthFailure(CODE);

		then(notificationPort).should().notifyPgAuthFailure(CODE, START);
		then(notificationPort).should().notifyPgAuthFailure(CODE, again);
	}

	@DisplayName("알림이 실패하면 알린 것으로 남기지 않아 다음 인증 실패 때 다시 보낸다")
	@Test
	void onAuthFailure_whenNotificationFails_retriesOnNextFailure() {
		willThrow(new IllegalStateException("전송 실패")).willDoNothing()
			.given(notificationPort).notifyPgAuthFailure(any(), any());

		alert.onAuthFailure(CODE);
		at(START.plusMinutes(1));
		alert.onAuthFailure(CODE);
		at(START.plusMinutes(2));
		alert.onAuthFailure(CODE);

		then(notificationPort).should(times(2)).notifyPgAuthFailure(CODE, START);
	}

	@DisplayName("인증 실패를 받지 않았으면 알리지 않는다")
	@Test
	void onAuthPassed_whenNoFailure_doesNotAlert() {
		alert.onAuthPassed();

		then(notificationPort).should(never()).notifyPgAuthFailure(any(), any());
	}

	private void at(LocalDateTime time) {
		lenient().when(clock.instant()).thenReturn(time.toInstant(ZoneOffset.UTC));
	}
}
