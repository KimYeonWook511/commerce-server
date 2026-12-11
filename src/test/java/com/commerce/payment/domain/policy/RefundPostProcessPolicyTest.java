package com.commerce.payment.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RefundPostProcessPolicyTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 1, 1, 12, 0);
	private static final Duration TICK = Duration.ofNanos(1_000);

	private static final List<Duration> INTERVALS = List.of(
		Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(5),
		Duration.ofMinutes(10));

	private static final int BACKLOG_THRESHOLD = 500;

	private final RefundPostProcessPolicy policy =
		new RefundPostProcessPolicy(INTERVALS, Duration.ofHours(1), Duration.ofHours(2), BACKLOG_THRESHOLD);

	@Nested
	@DisplayName("기다렸다 집는 규칙은 기준 시각이 경계보다 앞서야 지난 것이다")
	class WaitRules {

		@DisplayName("발송 배치는 열린 지 10초가 지난 접수 환불만 집는다")
		@Test
		void dispatchOpenedBefore_whenAsked_isTenSecondsBefore() {
			assertThat(policy.dispatchOpenedBefore(NOW)).isEqualTo(NOW.minusSeconds(10));
		}

		@DisplayName("보낸 지 90초가 지나야 대사가 보낸 환불을 집는다")
		@Test
		void isPastSendGrace_whenAroundNinetySeconds_turnsOnlyAfterBoundary() {
			assertThat(policy.sendGraceRequestedBefore(NOW)).isEqualTo(NOW.minusSeconds(90));
			assertThat(policy.isPastSendGrace(NOW.minusSeconds(90), NOW)).isFalse();
			assertThat(policy.isPastSendGrace(NOW.minusSeconds(90).minus(TICK), NOW)).isTrue();
			assertThat(policy.isPastSendGrace(NOW.minusSeconds(89), NOW)).isFalse();
		}

		@DisplayName("결과를 모르는 환불은 대사 횟수마다 10초·30초·2분·5분·10분, 그 뒤로 10분을 기다린다")
		@ParameterizedTest(name = "대사 횟수 {0} → {1}초")
		@CsvSource({"0,10", "1,30", "2,120", "3,300", "4,600", "5,600", "9,600"})
		void isReconcileDue_whenEachCount_waitsThatInterval(int reconcileCount, long seconds) {
			LocalDateTime boundary = NOW.minusSeconds(seconds);

			assertThat(policy.isReconcileDue(reconcileCount, boundary, null, NOW)).isFalse();
			assertThat(policy.isReconcileDue(reconcileCount, boundary.minus(TICK), null, NOW)).isTrue();
		}

		@DisplayName("간격의 기준 시각은 마지막으로 집은 때이고, 집은 적이 없으면 마지막으로 보낸 때다")
		@Test
		void isReconcileDue_whenNeverPicked_countsFromLastRequest() {
			LocalDateTime longAgo = NOW.minusHours(1);
			LocalDateTime justNow = NOW.minusSeconds(5);

			assertThat(policy.isReconcileDue(0, null, longAgo, NOW)).isTrue();
			assertThat(policy.isReconcileDue(0, justNow, longAgo, NOW)).isFalse();
			assertThat(policy.isReconcileDue(0, null, justNow, NOW)).isFalse();
		}

		@DisplayName("대사 대상 창은 결제 대사와 같은 간격표로 회차마다 벌어진다")
		@Test
		void reconcileWindows_whenBuilt_followTheIntervalTable() {
			List<ReconcileWindow> windows = policy.reconcileWindows(NOW);

			assertThat(windows).extracting(ReconcileWindow::reconciledBefore).containsExactly(
				NOW.minusSeconds(10), NOW.minusSeconds(30), NOW.minusMinutes(2), NOW.minusMinutes(5),
				NOW.minusMinutes(10));
			assertThat(windows.get(windows.size() - 1).maxReconcileCount()).isEqualTo(Integer.MAX_VALUE);
		}

		@DisplayName("넘긴 환불은 마지막으로 집은 때에서 10분이 지나야 다시 조회한다")
		@Test
		void isRecheckDue_whenAroundTenMinutesFromLastPick_turnsOnlyAfterBoundary() {
			LocalDateTime requestedAt = NOW.minusHours(2);

			assertThat(policy.recheckBasedBefore(NOW)).isEqualTo(NOW.minusMinutes(10));
			assertThat(policy.isRecheckDue(NOW.minusMinutes(10), requestedAt, NOW)).isFalse();
			assertThat(policy.isRecheckDue(NOW.minusMinutes(10).minus(TICK), requestedAt, NOW)).isTrue();
		}

		@DisplayName("넘긴 뒤 한 번도 집지 않았으면 마지막으로 보낸 때에서 10분을 잰다")
		@Test
		void isRecheckDue_whenNeverPicked_countsFromLastRequest() {
			assertThat(policy.isRecheckDue(null, NOW.minusMinutes(10), NOW)).isFalse();
			assertThat(policy.isRecheckDue(null, NOW.minusMinutes(10).minus(TICK), NOW)).isTrue();
		}

		@DisplayName("결제사에 보낸 적 없는 넘긴 환불은 결제사 취소가 생길 수 없어 조회하지 않는다")
		@Test
		void isRecheckDue_whenNeverSent_isFalse() {
			assertThat(policy.isRecheckDue(null, null, NOW)).isFalse();
			assertThat(policy.isRecheckDue(NOW.minusDays(1), null, NOW)).isFalse();
		}

		@DisplayName("인증 실패는 처음엔 바로 알리고, 이어지면 1시간이 지나야 다시 알린다")
		@Test
		void shouldAlertAuthFailure_whenAroundOneHour_realertsOnlyAfterBoundary() {
			assertThat(policy.shouldAlertAuthFailure(null, NOW)).isTrue();
			assertThat(policy.shouldAlertAuthFailure(NOW.minusHours(1), NOW)).isFalse();
			assertThat(policy.shouldAlertAuthFailure(NOW.minusHours(1).minus(TICK), NOW)).isTrue();
		}

		@DisplayName("밀림은 처음엔 바로 알리고, 이어지면 1시간이 지나야 다시 알린다")
		@Test
		void shouldAlertBacklog_whenAroundOneHour_realertsOnlyAfterBoundary() {
			assertThat(policy.shouldAlertBacklog(null, NOW)).isTrue();
			assertThat(policy.shouldAlertBacklog(NOW.minusHours(1), NOW)).isFalse();
			assertThat(policy.shouldAlertBacklog(NOW.minusHours(1).minus(TICK), NOW)).isTrue();
		}
	}

	@Nested
	@DisplayName("마감 규칙은 경계와 같아도 된 것이다")
	class DeadlineRules {

		@DisplayName("열린 지 55분이 되는 순간부터 새 취소를 보내지 않는다")
		@Test
		void isSendStopped_whenAroundFiftyFiveMinutes_stopsAtBoundary() {
			LocalDateTime boundary = NOW.minusMinutes(55);

			assertThat(policy.sendStopOpenedAtOrBefore(NOW)).isEqualTo(boundary);
			assertThat(policy.isSendStopped(boundary.plus(TICK), NOW)).isFalse();
			assertThat(policy.isSendStopped(boundary, NOW)).isTrue();
		}

		@DisplayName("열린 지 1시간이 되는 순간부터 사람이 처리로 넘긴다")
		@Test
		void isHandOverDue_whenAroundOneHour_isDueAtBoundary() {
			LocalDateTime boundary = NOW.minusHours(1);

			assertThat(policy.handOverOpenedAtOrBefore(NOW)).isEqualTo(boundary);
			assertThat(policy.isHandOverDue(boundary.plus(TICK), NOW)).isFalse();
			assertThat(policy.isHandOverDue(boundary, NOW)).isTrue();
		}

		@DisplayName("보내기를 멈춘 뒤 배치 읽기 제한과 연결 제한을 기다려도 넘기는 때보다 앞선다")
		@Test
		void sendStop_whenLastCallWaitsFullTimeout_endsBeforeHandOver() {
			Duration batchReadAndConnect = Duration.ofSeconds(65 + 3);

			assertThat(RefundPostProcessPolicy.SEND_STOP.plus(batchReadAndConnect))
				.isLessThan(RefundPostProcessPolicy.HAND_OVER);
			assertThat(RefundPostProcessPolicy.SEND_GRACE).isGreaterThan(batchReadAndConnect);
		}
	}

	@Nested
	@DisplayName("밀림 판정")
	class Backlog {

		@DisplayName("한 차례 대상이 기준을 넘어야 밀린 것으로 본다 — 같은 수는 아직 아니다")
		@Test
		void isBacklogged_whenAtThreshold_isNotYetBacklogged() {
			assertThat(policy.isBacklogged(BACKLOG_THRESHOLD)).isFalse();
			assertThat(policy.isBacklogged(BACKLOG_THRESHOLD + 1)).isTrue();
			assertThat(policy.backlogThreshold()).isEqualTo(BACKLOG_THRESHOLD);
		}

		@DisplayName("밀림 기준이 1보다 작으면 정책을 만들 수 없다")
		@Test
		void construct_whenBacklogThresholdIsNotPositive_isRejected() {
			assertThatThrownBy(() -> new RefundPostProcessPolicy(INTERVALS, Duration.ofHours(1), Duration.ofHours(1), 0))
				.isInstanceOf(IllegalArgumentException.class);
		}
	}

	@DisplayName("통지 승급과 간격을 시각으로 바꿔 준다")
	@Test
	void thresholds_whenAsked_areDerivedFromTheGivenTime() {
		assertThat(policy.createdBeforeForNotify(NOW)).isEqualTo(NOW.minusHours(1));
		assertThat(policy.notifiedBefore(NOW)).isEqualTo(NOW.minusHours(2));
	}
}
