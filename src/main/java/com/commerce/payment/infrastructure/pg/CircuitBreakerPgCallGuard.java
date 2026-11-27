package com.commerce.payment.infrastructure.pg;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.stereotype.Component;

import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

/**
 * 서킷브레이커로 결제사 호출을 허락하거나 거절한다. 거절을 진행 중 전이 앞에서 하고 실패를 예외가 아닌
 * 결과 값으로 가르므로, 흐름이 허락·완료·반납을 직접 부른다.
 */
@Component
public class CircuitBreakerPgCallGuard implements PgCallGuard {

	/** 서킷은 실패를 예외로 받으므로 결제사 실패를 이 표시로 넘긴다 */
	private static final GatewayFault GATEWAY_FAULT = new GatewayFault();

	private final CircuitBreaker circuitBreaker;

	public CircuitBreakerPgCallGuard(CircuitBreaker circuitBreaker) {
		this.circuitBreaker = circuitBreaker;
	}

	@Override
	public Optional<PgCallPermit> tryAcquire() {
		if (!circuitBreaker.tryAcquirePermission()) {
			return Optional.empty();
		}
		return Optional.of(new Permit(circuitBreaker.getCurrentTimestamp()));
	}

	private final class Permit implements PgCallPermit {

		private final long acquiredAt;
		private final AtomicBoolean finished = new AtomicBoolean();

		private Permit(long acquiredAt) {
			this.acquiredAt = acquiredAt;
		}

		@Override
		public void complete(boolean gatewayFault) {
			if (!finished.compareAndSet(false, true)) {
				return;
			}
			long duration = circuitBreaker.getCurrentTimestamp() - acquiredAt;
			if (gatewayFault) {
				circuitBreaker.onError(duration, circuitBreaker.getTimestampUnit(), GATEWAY_FAULT);
			} else {
				circuitBreaker.onSuccess(duration, circuitBreaker.getTimestampUnit());
			}
		}

		@Override
		public void release() {
			if (finished.compareAndSet(false, true)) {
				circuitBreaker.releasePermission();
			}
		}
	}

	private static final class GatewayFault extends RuntimeException {

		private GatewayFault() {
			super("결제사 실패", null, false, false);
		}
	}
}
