package com.commerce.payment.infrastructure.pg;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 회원 요청 흐름의 결제사 서킷 값. 기본값이 운영 값이다.
 *
 * @param slidingWindowSize                   실패율을 보는 최근 호출 수
 * @param minimumNumberOfCalls                판단을 시작하는 최소 호출 수
 * @param failureRateThreshold                이 비율(%) 이상 실패하면 연다
 * @param waitDurationInOpenState             열린 뒤 결제사를 부르지 않는 시간
 * @param permittedNumberOfCallsInHalfOpenState 반열림에서 내보내는 시험 호출 수
 */
@ConfigurationProperties("payment.pg.circuit-breaker")
public record PgCircuitBreakerProperties(
	@DefaultValue("20") int slidingWindowSize,
	@DefaultValue("10") int minimumNumberOfCalls,
	@DefaultValue("50") float failureRateThreshold,
	@DefaultValue("30s") Duration waitDurationInOpenState,
	@DefaultValue("5") int permittedNumberOfCallsInHalfOpenState
) {
}
