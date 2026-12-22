package com.commerce.common.retry;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.commerce.common.exception.CustomException;

import lombok.extern.slf4j.Slf4j;

/**
 * 회원 요청이 경합에 지면 판정부터 통째로 다시 한다. 진 요청은 이긴 쪽이 커밋한 상태로 다시 판정해야
 * 계약의 답을 받는다.
 *
 * <p>트랜잭션 밖에서 불러야 한다. 넘긴 작업이 부르는 트랜잭션 단위작업은 매번 새 트랜잭션으로 열리고 행도
 * 새로 읽는다.
 *
 * <p>무엇이 경합에 진 것인지와 다 졌을 때 무엇을 던질지는 부르는 흐름이 정한다. 데드락과 락 대기 시간
 * 초과는 경합에 진 것으로 넘기지 않는다. 락 대기는 한 번에 수십 초라 다시 하면 요청 스레드와 DB 연결을
 * 그만큼 더 쥔다. 장바구니 쓰기만은 데드락으로 져도 다시 한다. 데드락은 MySQL이 곧바로 알아채 오래 기다리지
 * 않고, 다시 하면 계약의 답이 나온다.
 */
@Slf4j
@Component
public class ContentionRetry {

	static final int MAX_ROUNDS = 3;

	/** 이긴 쪽이 커밋할 시간을 주면서, 같은 순간에 진 요청들이 다시 같은 순간에 부딪히지 않게 흩는다 */
	private static final long MIN_BACKOFF_MILLIS = 10;
	private static final long MAX_BACKOFF_MILLIS = 50;

	/**
	 * 판정은 처음 것을 포함해 {@value #MAX_ROUNDS}번까지다.
	 *
	 * @param flow        로그에 남길 흐름 이름
	 * @param isLoss      경합에 져서 다시 판정할 예외인지
	 * @param onExhausted 다 졌을 때 던질 예외를 마지막에 진 예외로 만든다
	 */
	public <T> T run(
		String flow,
		Supplier<T> attempt,
		Predicate<RuntimeException> isLoss,
		Function<RuntimeException, RuntimeException> onExhausted
	) {
		RuntimeException lastLoss = null;
		for (int round = 1; round <= MAX_ROUNDS; round++) {
			try {
				return attempt.get();
			} catch (RuntimeException ex) {
				if (!isLoss.test(ex)) {
					throw ex;
				}
				lastLoss = ex;
				if (round < MAX_ROUNDS) {
					log.info("경합에 져 처음부터 다시 판정한다 flow={} round={} loss={}", flow, round, describe(ex));
					backoff(lastLoss, onExhausted);
				}
			}
		}
		throw onExhausted.apply(lastLoss);
	}

	private String describe(RuntimeException ex) {
		if (ex instanceof CustomException customException) {
			return customException.getErrorCode().toString();
		}
		return ex.getClass().getSimpleName();
	}

	private void backoff(RuntimeException lastLoss, Function<RuntimeException, RuntimeException> onExhausted) {
		try {
			Thread.sleep(ThreadLocalRandom.current().nextLong(MIN_BACKOFF_MILLIS, MAX_BACKOFF_MILLIS + 1));
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw onExhausted.apply(lastLoss);
		}
	}
}
