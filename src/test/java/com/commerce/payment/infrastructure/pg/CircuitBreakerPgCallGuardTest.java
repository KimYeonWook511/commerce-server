package com.commerce.payment.infrastructure.pg;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.commerce.payment.application.port.PgCallPermit;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;

/**
 * 운영 값(최근 20건, 최소 10건, 50%, 열림 30초, 시험 호출 5건)을 그대로 쓴 실제 서킷으로 허락·완료·반납을
 * 확인한다. 열림 시간은 시계를 움직여 지나게 하므로 기다리지 않는다.
 */
@DisplayName("결제사 서킷 허락")
class CircuitBreakerPgCallGuardTest {

	private static final Duration OPEN_DURATION = Duration.ofSeconds(30);

	private MutableClock clock;
	private CircuitBreaker circuitBreaker;
	private CircuitBreakerPgCallGuard guard;

	@BeforeEach
	void setUp() {
		clock = new MutableClock();
		circuitBreaker = CircuitBreaker.of("pg-test", CircuitBreakerConfig.custom()
			.slidingWindowType(SlidingWindowType.COUNT_BASED)
			.slidingWindowSize(20)
			.minimumNumberOfCalls(10)
			.failureRateThreshold(50)
			.waitDurationInOpenState(OPEN_DURATION)
			.permittedNumberOfCallsInHalfOpenState(5)
			.automaticTransitionFromOpenToHalfOpenEnabled(false)
			.clock(clock)
			.build());
		guard = new CircuitBreakerPgCallGuard(circuitBreaker);
	}

	@DisplayName("결제사 실패가 9건이면 아직 판단하지 않아 10번째 요청을 허락한다")
	@Test
	void tryAcquire_afterNineFaults_permits() {
		// Given
		finishCalls(9, true);

		// When
		Optional<PgCallPermit> permit = guard.tryAcquire();

		// Then
		assertThat(permit).isPresent();
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	@DisplayName("10번째도 결제사 실패로 끝나면 열려 다음 요청을 거절한다")
	@Test
	void complete_whenTenthCallFaults_opens() {
		// Given
		finishCalls(9, true);

		// When
		finishCalls(1, true);

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.OPEN);
		assertThat(guard.tryAcquire()).isEmpty();
	}

	@DisplayName("최근 20건의 실패가 9건에서 10건이 되면 열린다")
	@Test
	void complete_whenFailuresReachHalfOfWindow_opens() {
		// Given
		finishCalls(11, false);
		finishCalls(9, true);

		// When
		finishCalls(1, true);

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.OPEN);
		assertThat(guard.tryAcquire()).isEmpty();
	}

	@DisplayName("최근 20건의 실패가 9건일 때 다음 호출이 성공하면 열리지 않는다")
	@Test
	void complete_whenFailuresStayBelowHalfOfWindow_staysClosed() {
		// Given
		finishCalls(11, false);
		finishCalls(9, true);

		// When
		finishCalls(1, false);

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
		assertThat(guard.tryAcquire()).isPresent();
	}

	@DisplayName("결제사 실패가 아닌 결과는 몇 건이 모여도 열지 않는다")
	@Test
	void complete_whenNoGatewayFault_staysClosed() {
		// Given
		finishCalls(20, false);

		// When
		Optional<PgCallPermit> permit = guard.tryAcquire();

		// Then
		assertThat(permit).isPresent();
		assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isZero();
	}

	@DisplayName("열린 지 30초가 지나기 전에는 모두 거절한다")
	@Test
	void tryAcquire_beforeOpenDurationElapses_rejects() {
		// Given
		open();
		clock.advance(Duration.ofSeconds(29));

		// When
		Optional<PgCallPermit> permit = guard.tryAcquire();

		// Then
		assertThat(permit).isEmpty();
		assertThat(circuitBreaker.getState()).isEqualTo(State.OPEN);
	}

	@DisplayName("열린 지 30초가 지나면 시험 호출 5건만 허락하고 6번째는 거절한다")
	@Test
	void tryAcquire_afterOpenDurationElapses_permitsOnlyFiveTrialCalls() {
		// Given
		open();
		clock.advance(OPEN_DURATION.plusSeconds(1));

		// When
		List<Optional<PgCallPermit>> permits = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			permits.add(guard.tryAcquire());
		}

		// Then
		assertThat(permits.subList(0, 5)).allMatch(Optional::isPresent);
		assertThat(permits.get(5)).isEmpty();
		assertThat(circuitBreaker.getState()).isEqualTo(State.HALF_OPEN);
	}

	@DisplayName("시험 호출 5건 중 결제사 실패가 2건이면 닫히고 다음 요청을 허락한다")
	@Test
	void complete_whenTwoOfFiveTrialCallsFault_closes() {
		// Given
		List<PgCallPermit> trialCalls = halfOpenWithFiveTrialCalls();

		// When
		trialCalls.get(0).complete(true);
		trialCalls.get(1).complete(true);
		trialCalls.get(2).complete(false);
		trialCalls.get(3).complete(false);
		trialCalls.get(4).complete(false);

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
		assertThat(guard.tryAcquire()).isPresent();
	}

	@DisplayName("시험 호출 5건 중 결제사 실패가 3건이면 다시 열려 30초 동안 거절한다")
	@Test
	void complete_whenThreeOfFiveTrialCallsFault_reopens() {
		// Given
		List<PgCallPermit> trialCalls = halfOpenWithFiveTrialCalls();

		// When
		trialCalls.get(0).complete(true);
		trialCalls.get(1).complete(true);
		trialCalls.get(2).complete(true);
		trialCalls.get(3).complete(false);
		trialCalls.get(4).complete(false);

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.OPEN);
		assertThat(guard.tryAcquire()).isEmpty();
		clock.advance(Duration.ofSeconds(29));
		assertThat(guard.tryAcquire()).isEmpty();
		clock.advance(Duration.ofSeconds(2));
		assertThat(guard.tryAcquire()).isPresent();
	}

	@DisplayName("반열림에서 닫힌 뒤에는 결과를 0건부터 다시 세어 결제사 실패 9건 뒤에도 허락한다")
	@Test
	void tryAcquire_afterClosingFromHalfOpen_countsFromZero() {
		// Given
		halfOpenWithFiveTrialCalls().forEach(permit -> permit.complete(false));
		finishCalls(9, true);

		// When
		Optional<PgCallPermit> permit = guard.tryAcquire();

		// Then
		assertThat(permit).isPresent();
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(9);
	}

	@DisplayName("반열림에서 받은 허락을 반납하면 다음 요청이 시험 호출로 허락된다")
	@Test
	void release_inHalfOpen_returnsTrialSlot() {
		// Given
		List<PgCallPermit> trialCalls = halfOpenWithFiveTrialCalls();

		// When
		trialCalls.get(0).release();

		// Then
		assertThat(guard.tryAcquire()).isPresent();
		assertThat(guard.tryAcquire()).isEmpty();
	}

	@DisplayName("반납된 자리로 나간 시험 호출까지 5건의 결과가 모이면 닫힌다")
	@Test
	void complete_afterReleasedTrialSlotIsReused_closes() {
		// Given
		List<PgCallPermit> trialCalls = halfOpenWithFiveTrialCalls();
		trialCalls.get(0).release();
		PgCallPermit replacement = guard.tryAcquire().orElseThrow();

		// When
		trialCalls.subList(1, 5).forEach(permit -> permit.complete(false));
		replacement.complete(false);

		// Then
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	@DisplayName("같은 허락을 두 번 반납해도 시험 호출 자리는 하나만 돌아온다")
	@Test
	void release_twice_returnsOneTrialSlot() {
		// Given
		List<PgCallPermit> trialCalls = halfOpenWithFiveTrialCalls();

		// When
		trialCalls.get(0).release();
		trialCalls.get(0).release();

		// Then
		assertThat(guard.tryAcquire()).isPresent();
		assertThat(guard.tryAcquire()).isEmpty();
	}

	@DisplayName("결과를 알린 허락은 뒤이은 반납을 무시한다")
	@Test
	void release_afterComplete_isIgnored() {
		// Given
		List<PgCallPermit> trialCalls = halfOpenWithFiveTrialCalls();
		trialCalls.get(0).complete(false);

		// When
		trialCalls.get(0).release();

		// Then
		assertThat(guard.tryAcquire()).isEmpty();
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(1);
	}

	@DisplayName("같은 허락으로 결과를 두 번 알려도 한 건만 센다")
	@Test
	void complete_twice_recordsOnce() {
		// Given
		PgCallPermit permit = guard.tryAcquire().orElseThrow();
		permit.complete(true);

		// When
		permit.complete(true);

		// Then
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isEqualTo(1);
		assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
	}

	@DisplayName("반납한 허락은 판정에 들어가지 않는다")
	@Test
	void release_isNotRecorded() {
		// Given
		PgCallPermit permit = guard.tryAcquire().orElseThrow();

		// When
		permit.release();

		// Then
		assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isZero();
	}

	private void finishCalls(int count, boolean gatewayFault) {
		for (int i = 0; i < count; i++) {
			guard.tryAcquire().orElseThrow().complete(gatewayFault);
		}
	}

	private void open() {
		finishCalls(10, true);
	}

	private List<PgCallPermit> halfOpenWithFiveTrialCalls() {
		open();
		clock.advance(OPEN_DURATION.plusSeconds(1));
		List<PgCallPermit> permits = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			permits.add(guard.tryAcquire().orElseThrow());
		}
		return permits;
	}

	private static final class MutableClock extends Clock {

		private Instant now = Instant.parse("2026-01-01T00:00:00Z");

		void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}
	}
}
