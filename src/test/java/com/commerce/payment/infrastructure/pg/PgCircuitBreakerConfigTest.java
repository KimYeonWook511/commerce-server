package com.commerce.payment.infrastructure.pg;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;
import com.commerce.payment.infrastructure.pg.toss.TossClientConfig;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;

/**
 * 설정에서 서킷을 만드는 자리를 본다. 값이 설정에서 오는지, 열림 시간이 결제사 호출 한 건의 최대 시간보다
 * 길지 않으면 서버가 뜨지 않는지, 상태가 바뀔 때 로그가 남는지다. 결제사를 부르지 않으므로 외부 없이 돈다.
 */
@DisplayName("결제사 서킷 설정")
class PgCircuitBreakerConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(TossClientConfig.class, PgCircuitBreakerConfig.class, CircuitBreakerPgCallGuard.class)
		.withPropertyValues("payment.pg.toss.secret-key=test-secret");

	private Logger logger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() {
		logger = (Logger)LoggerFactory.getLogger(PgCircuitBreakerConfig.class);
		logger.setLevel(Level.TRACE);
		logs = new ListAppender<>();
		logs.start();
		logger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		logger.detachAppender(logs);
		logger.setLevel(null);
	}

	@DisplayName("설정이 없으면 최근 20건·최소 10건·50%·열림 30초·시험 호출 5건으로 만든다")
	@Test
	void pgCircuitBreaker_withoutProperties_usesDefaults() {
		// Given · When
		runner.run(context -> {
			CircuitBreakerConfig config = context.getBean(CircuitBreaker.class).getCircuitBreakerConfig();

			// Then
			assertThat(config.getSlidingWindowType()).isEqualTo(SlidingWindowType.COUNT_BASED);
			assertThat(config.getSlidingWindowSize()).isEqualTo(20);
			assertThat(config.getMinimumNumberOfCalls()).isEqualTo(10);
			assertThat(config.getFailureRateThreshold()).isEqualTo(50f);
			assertThat(config.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(30_000L);
			assertThat(config.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(5);
			assertThat(config.isAutomaticTransitionFromOpenToHalfOpenEnabled()).isFalse();
		});
	}

	@DisplayName("판단 시작 최소 호출 수를 4로 주면 결제사 실패 4건에서 열린다")
	@Test
	void pgCircuitBreaker_withMinimumNumberOfCalls_opensAtGivenCount() {
		runner.withPropertyValues("payment.pg.circuit-breaker.minimum-number-of-calls=4").run(context -> {
			// Given
			PgCallGuard guard = context.getBean(PgCallGuard.class);
			CircuitBreaker circuitBreaker = context.getBean(CircuitBreaker.class);
			finishCalls(guard, 3, true);
			assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);

			// When
			finishCalls(guard, 1, true);

			// Then
			assertThat(circuitBreaker.getState()).isEqualTo(State.OPEN);
		});
	}

	@DisplayName("열림 시간이 결제사 연결과 읽기 제한 시간의 합(13초)과 같으면 뜨지 않는다")
	@Test
	void pgCircuitBreaker_whenOpenDurationEqualsMaxCallDuration_failsToStart() {
		// Given · When
		runner.withPropertyValues("payment.pg.circuit-breaker.wait-duration-in-open-state=13s").run(context -> {
			// Then
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure())
				.rootCause()
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("열림 시간");
		});
	}

	@DisplayName("열림 시간이 결제사 연결과 읽기 제한 시간의 합(13초)보다 길면 뜬다")
	@Test
	void pgCircuitBreaker_whenOpenDurationExceedsMaxCallDuration_starts() {
		// Given · When
		runner.withPropertyValues("payment.pg.circuit-breaker.wait-duration-in-open-state=13001ms").run(context -> {
			// Then
			assertThat(context).hasNotFailed();
			assertThat(context.getBean(CircuitBreaker.class).getCircuitBreakerConfig()
				.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(13_001L);
		});
	}

	@DisplayName("열림 시간의 하한은 회원 요청 클라이언트의 제한 시간 설정을 따른다")
	@Test
	void pgCircuitBreaker_whenOpenDurationNotLongerThanConfiguredTimeouts_failsToStart() {
		// Given · When · Then
		runner.withPropertyValues(
			"payment.pg.toss.timeout.connect=1s",
			"payment.pg.toss.timeout.read=2s",
			"payment.pg.circuit-breaker.wait-duration-in-open-state=3s"
		).run(context -> assertThat(context).hasFailed());
	}

	@DisplayName("열림은 WARN, 반열림·닫힘은 INFO 한 줄씩 남기고 거절마다 남기지 않는다")
	@Test
	void stateTransition_logsOncePerTransition() {
		runner.withPropertyValues(
			"payment.pg.toss.timeout.connect=10ms",
			"payment.pg.toss.timeout.read=10ms",
			"payment.pg.circuit-breaker.wait-duration-in-open-state=100ms"
		).run(context -> {
			// Given
			PgCallGuard guard = context.getBean(PgCallGuard.class);

			// When
			finishCalls(guard, 10, true);
			assertThat(guard.tryAcquire()).isEmpty();
			assertThat(guard.tryAcquire()).isEmpty();

			AtomicReference<PgCallPermit> firstTrialCall = new AtomicReference<>();
			await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(20)).until(() -> {
				Optional<PgCallPermit> permit = guard.tryAcquire();
				permit.ifPresent(firstTrialCall::set);
				return permit.isPresent();
			});
			firstTrialCall.get().complete(false);
			finishCalls(guard, 4, false);

			// Then
			List<ILoggingEvent> events = logs.list;
			assertThat(events).extracting(ILoggingEvent::getLevel)
				.containsExactly(Level.WARN, Level.INFO, Level.INFO);
			assertThat(events).extracting(ILoggingEvent::getFormattedMessage)
				.satisfiesExactly(
					open -> assertThat(open).startsWith("결제사 서킷 열림"),
					halfOpen -> assertThat(halfOpen).startsWith("결제사 서킷 반열림"),
					closed -> assertThat(closed).startsWith("결제사 서킷 닫힘"));
		});
	}

	private static void finishCalls(PgCallGuard guard, int count, boolean gatewayFault) {
		for (int i = 0; i < count; i++) {
			guard.tryAcquire().orElseThrow().complete(gatewayFault);
		}
	}
}
