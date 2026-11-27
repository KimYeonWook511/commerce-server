package com.commerce.payment.infrastructure.pg.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.commerce.payment.infrastructure.pg.CircuitBreakerPgCallGuard;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;

/**
 * 반열림에서 요청이 한꺼번에 몰려도 시험 호출 허락은 정해 둔 5건을 넘지 않는다. 누가 허락을 받는지는
 * 단언하지 않는다.
 */
@Tag("concurrency")
@DisplayName("결제사 서킷 반열림 동시 허락")
class CircuitBreakerPgCallGuardConcurrencyTest {

	private static final int THREADS = 50;

	@DisplayName("반열림에서 50건이 함께 허락을 구해도 허락은 5건이다")
	@Test
	void tryAcquire_concurrentlyInHalfOpen_permitsOnlyFiveTrialCalls() throws InterruptedException {
		// Given
		CircuitBreaker circuitBreaker = CircuitBreaker.of("pg-test", CircuitBreakerConfig.custom()
			.slidingWindowType(SlidingWindowType.COUNT_BASED)
			.slidingWindowSize(20)
			.minimumNumberOfCalls(10)
			.failureRateThreshold(50)
			.waitDurationInOpenState(Duration.ofSeconds(30))
			.permittedNumberOfCallsInHalfOpenState(5)
			.automaticTransitionFromOpenToHalfOpenEnabled(false)
			.build());
		circuitBreaker.transitionToOpenState();
		circuitBreaker.transitionToHalfOpenState();
		CircuitBreakerPgCallGuard guard = new CircuitBreakerPgCallGuard(circuitBreaker);

		ExecutorService executor = Executors.newFixedThreadPool(THREADS);
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(THREADS);
		AtomicInteger permitted = new AtomicInteger();

		// When
		for (int i = 0; i < THREADS; i++) {
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					if (guard.tryAcquire().isPresent()) {
						permitted.incrementAndGet();
					}
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				} finally {
					done.countDown();
				}
			});
		}
		ready.await();
		start.countDown();
		boolean finished = done.await(10, TimeUnit.SECONDS);
		executor.shutdownNow();

		// Then
		assertThat(finished).isTrue();
		assertThat(permitted.get()).isEqualTo(5);
	}
}
