package com.commerce.payment.infrastructure.pg;

import java.time.Duration;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.commerce.payment.infrastructure.pg.toss.TossProperties;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import lombok.extern.slf4j.Slf4j;

/**
 * 회원 요청 흐름의 결제사 호출이 함께 쓰는 서킷 하나를 만든다. 열린 뒤 반열림으로는 열림 시간이 지난
 * 다음 첫 요청이 올 때 넘어간다. 느린 호출 판정은 기본값(60초 넘는 호출)이라 읽기 제한 시간에 걸려 해당하지 않는다.
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(PgCircuitBreakerProperties.class)
public class PgCircuitBreakerConfig {

	@Bean
	public CircuitBreaker pgCircuitBreaker(PgCircuitBreakerProperties properties, TossProperties tossProperties) {
		requireOpenLongerThanOneCall(
			properties.waitDurationInOpenState(), tossProperties.memberRequestMaxCallDuration());

		CircuitBreakerConfig config = CircuitBreakerConfig.custom()
			.slidingWindowType(SlidingWindowType.COUNT_BASED)
			.slidingWindowSize(properties.slidingWindowSize())
			.minimumNumberOfCalls(properties.minimumNumberOfCalls())
			.failureRateThreshold(properties.failureRateThreshold())
			.waitDurationInOpenState(properties.waitDurationInOpenState())
			.permittedNumberOfCallsInHalfOpenState(properties.permittedNumberOfCallsInHalfOpenState())
			.automaticTransitionFromOpenToHalfOpenEnabled(false)
			.build();

		CircuitBreaker circuitBreaker = CircuitBreaker.of("pg", config);
		circuitBreaker.getEventPublisher().onStateTransition(event -> {
			CircuitBreaker.State from = event.getStateTransition().getFromState();
			switch (event.getStateTransition().getToState()) {
				case OPEN -> log.warn("결제사 서킷 열림 from={} failureRate={}",
					from, circuitBreaker.getMetrics().getFailureRate());
				case HALF_OPEN -> log.info("결제사 서킷 반열림 from={}", from);
				case CLOSED -> log.info("결제사 서킷 닫힘 from={}", from);
			}
		});
		return circuitBreaker;
	}

	/**
	 * 열림 시간이 호출 한 건의 최대 시간보다 짧으면 닫힌 동안 받은 허락이 반열림에서 끝나 시험 호출 결과로
	 * 섞이므로 서버를 띄우지 않는다.
	 */
	private static void requireOpenLongerThanOneCall(Duration waitDurationInOpenState, Duration maxCallDuration) {
		if (waitDurationInOpenState.compareTo(maxCallDuration) <= 0) {
			throw new IllegalStateException(String.format(
				"결제사 서킷 열림 시간(%s)은 결제사 호출 한 건의 최대 시간(%s)보다 길어야 한다",
				waitDurationInOpenState, maxCallDuration));
		}
	}
}
