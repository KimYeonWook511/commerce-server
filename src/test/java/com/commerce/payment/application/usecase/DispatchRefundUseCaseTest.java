package com.commerce.payment.application.usecase;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.usecase.SendRefundUseCase.SendOutcome;
import com.commerce.payment.domain.RefundSendKey;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;

/**
 * 발송 배치가 건마다 격리해 보내고, 인증 실패에서만 그 차례를 멈추며, 밀림을 배치 이름으로 알리는지 본다.
 *
 * <p>정책은 진짜를 쓴다. 대상 경계와 밀림·재알림 판정이 이 유스케이스의 분기를 정하므로, 대역으로 답을 정해 주면
 * 그 경계가 검증되지 않는다.
 */
@ExtendWith(MockitoExtension.class)
class DispatchRefundUseCaseTest {

	private static final int THRESHOLD = 2;
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 10, 0);

	@Mock
	private RefundRepository refundRepository;
	@Mock
	private SendRefundUseCase sendRefundUseCase;
	@Mock
	private NotificationPort notificationPort;

	private MovableClock clock;
	private DispatchRefundUseCase useCase;

	@BeforeEach
	void setUp() {
		clock = new MovableClock(NOW);
		RefundPostProcessPolicy policy = new RefundPostProcessPolicy(
			List.of(Duration.ofSeconds(10)), Duration.ofHours(1), Duration.ofHours(1), THRESHOLD);
		useCase = new DispatchRefundUseCase(refundRepository, sendRefundUseCase, notificationPort, policy, clock);
	}

	@DisplayName("열린 지 10초가 지났고 55분이 안 된 접수 상태 환불을 고른다")
	@Test
	void dispatch_selectsReadyBetweenGapAndSendStop() {
		givenTargets(0);

		useCase.dispatch();

		then(refundRepository).should().findDispatchTargets(NOW.minusSeconds(10), NOW.minusMinutes(55));
	}

	@DisplayName("대상마다 고를 때 본 값과 같은 키로 보낸다")
	@Test
	void dispatch_sendsEveryTargetWithSameKey() {
		List<RefundTarget> targets = givenTargets(2);
		givenEverySendCalls();

		useCase.dispatch();

		for (RefundTarget target : targets) {
			then(sendRefundUseCase).should().send(target.id(), target.basis(), RefundSendKey.SAME);
		}
	}

	@DisplayName("한 건이 예외로 끝나도 다음 건을 보낸다")
	@Test
	void dispatch_whenOneFails_sendsNext() {
		givenTargets(2);
		given(sendRefundUseCase.send(eq(1L), any(), any())).willThrow(new IllegalStateException("깨짐"));
		given(sendRefundUseCase.send(eq(2L), any(), any())).willReturn(SendOutcome.CALLED);

		assertThatCode(useCase::dispatch).doesNotThrowAnyException();

		then(sendRefundUseCase).should().send(eq(2L), any(), any());
	}

	@DisplayName("결제사가 인증 실패로 답하면 그 차례의 나머지 환불을 보내지 않는다")
	@Test
	void dispatch_whenAuthFails_stopsRestOfRound() {
		givenTargets(3);
		given(sendRefundUseCase.send(eq(1L), any(), any())).willReturn(SendOutcome.CALLED);
		given(sendRefundUseCase.send(eq(2L), any(), any())).willReturn(SendOutcome.AUTH_FAILED);

		useCase.dispatch();

		then(sendRefundUseCase).should(never()).send(eq(3L), any(), any());
	}

	@DisplayName("대상 수가 밀림 기준을 넘으면 발송 배치 이름으로 알린다")
	@Test
	void dispatch_whenTargetsExceedThreshold_alertsWithBatchName() {
		givenTargets(THRESHOLD + 1);
		givenEverySendCalls();

		useCase.dispatch();

		then(notificationPort).should().notifyReconcileBacklog("환불 발송", THRESHOLD + 1, THRESHOLD);
	}

	@DisplayName("대상 수가 밀림 기준과 같으면 알리지 않는다")
	@Test
	void dispatch_whenTargetsAtThreshold_doesNotAlert() {
		givenTargets(THRESHOLD);
		givenEverySendCalls();

		useCase.dispatch();

		then(notificationPort).should(never()).notifyReconcileBacklog(anyString(), anyInt(), anyInt());
	}

	@DisplayName("밀림을 알린 뒤 1시간 안에는 다시 알리지 않고 1시간이 지나면 다시 알린다")
	@Test
	void dispatch_whenStillBacklogged_realertsOnlyAfterOneHour() {
		givenTargets(THRESHOLD + 1);
		givenEverySendCalls();

		useCase.dispatch();
		clock.move(Duration.ofHours(1));
		useCase.dispatch();
		clock.move(Duration.ofSeconds(1));
		useCase.dispatch();

		then(notificationPort).should(times(2)).notifyReconcileBacklog(anyString(), anyInt(), anyInt());
	}

	@DisplayName("밀림 알림이 실패해도 그 차례를 끝까지 돌고, 다음 차례에 다시 알린다")
	@Test
	void dispatch_whenBacklogAlertFails_finishesRoundAndRetriesNextRound() {
		givenTargets(THRESHOLD + 1);
		givenEverySendCalls();
		willThrow(new IllegalStateException("통지 실패"))
			.given(notificationPort).notifyReconcileBacklog(anyString(), anyInt(), anyInt());

		useCase.dispatch();
		useCase.dispatch();

		then(sendRefundUseCase).should(times(2 * (THRESHOLD + 1))).send(anyLong(), any(), any());
		then(notificationPort).should(times(2)).notifyReconcileBacklog(anyString(), anyInt(), anyInt());
	}

	private List<RefundTarget> givenTargets(int count) {
		List<RefundTarget> targets = LongStream.rangeClosed(1, count)
			.mapToObj(id -> new RefundTarget(id, RefundStatus.READY, 0, 0, null))
			.toList();
		given(refundRepository.findDispatchTargets(any(), any())).willReturn(targets);
		return targets;
	}

	private void givenEverySendCalls() {
		given(sendRefundUseCase.send(anyLong(), any(), any())).willReturn(SendOutcome.CALLED);
	}

	/** 테스트가 옮기는 시계 */
	static final class MovableClock extends Clock {

		private Instant instant;

		MovableClock(LocalDateTime at) {
			this.instant = at.atZone(ZoneId.systemDefault()).toInstant();
		}

		void move(Duration duration) {
			instant = instant.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneId.systemDefault();
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return instant;
		}
	}
}
