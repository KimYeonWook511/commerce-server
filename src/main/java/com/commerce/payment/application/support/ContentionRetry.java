package com.commerce.payment.application.support;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CustomException;
import com.commerce.payment.domain.exception.DuplicatePaymentAttemptException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

import lombok.extern.slf4j.Slf4j;

/**
 * 회원 결제 요청이 경합에 지면 판정부터 통째로 다시 한다. 진 요청은 이긴 쪽이 커밋한 상태로 다시 판정해야
 * 계약의 답을 받는다.
 *
 * <p>트랜잭션 밖에서 불러야 한다. 넘긴 작업이 부르는 트랜잭션 단위작업은 매번 새 트랜잭션으로 열리고 행도
 * 새로 읽는다.
 *
 * <p>경합에 졌다는 것은 유일 제약 위반, 낙관 락 충돌, 새로 읽은 행에서 할 수 없는 전이뿐이다. 데드락과 락
 * 대기 시간 초과는 다시 하지 않는다. 락 대기는 한 번에 수십 초라 다시 하면 요청 스레드와 DB 연결을 그만큼
 * 더 쥔다.
 */
@Slf4j
@Component
public class ContentionRetry {

	static final int MAX_ROUNDS = 3;

	/** 이긴 쪽이 커밋할 시간을 주면서, 같은 순간에 진 요청들이 다시 같은 순간에 부딪히지 않게 흩는다 */
	private static final long MIN_BACKOFF_MILLIS = 10;
	private static final long MAX_BACKOFF_MILLIS = 50;

	/**
	 * 판정은 처음 것을 포함해 {@value #MAX_ROUNDS}번까지다. 다 지면 서버 오류다. 낙관 락 충돌을 그대로 던지면
	 * 계약에 없는 409가 된다.
	 *
	 * @param flow 로그에 남길 흐름 이름
	 */
	public <T> T run(String flow, Supplier<T> attempt) {
		RuntimeException lastLoss = null;
		for (int round = 1; round <= MAX_ROUNDS; round++) {
			try {
				return attempt.get();
			} catch (RuntimeException ex) {
				if (!isLoss(ex)) {
					throw ex;
				}
				lastLoss = ex;
				if (round < MAX_ROUNDS) {
					log.info("경합에 져 처음부터 다시 판정한다 flow={} round={} loss={}", flow, round, describe(ex));
					backoff(lastLoss);
				}
			}
		}
		throw new CustomException(CommonErrorCode.INTERNAL_ERROR, lastLoss);
	}

	private boolean isLoss(RuntimeException ex) {
		if (ex instanceof DuplicatePaymentAttemptException) {
			return true;
		}
		return ex instanceof PaymentException paymentException
			&& (paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED
			|| paymentException.getErrorCode() == PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED);
	}

	private String describe(RuntimeException ex) {
		if (ex instanceof PaymentException paymentException) {
			return paymentException.getErrorCode().toString();
		}
		return ex.getClass().getSimpleName();
	}

	private void backoff(RuntimeException lastLoss) {
		try {
			Thread.sleep(ThreadLocalRandom.current().nextLong(MIN_BACKOFF_MILLIS, MAX_BACKOFF_MILLIS + 1));
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new CustomException(CommonErrorCode.INTERNAL_ERROR, lastLoss);
		}
	}
}
