package com.commerce.payment.application.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;

import com.commerce.common.exception.CommonErrorCode;
import com.commerce.common.exception.CustomException;
import com.commerce.common.retry.ContentionRetry;
import com.commerce.payment.domain.exception.DuplicatePaymentAttemptException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

class PaymentContentionTest {

	private final ContentionRetry contentionRetry = new ContentionRetry();

	@DisplayName("유일 제약 위반, 낙관 락 충돌, 할 수 없는 전이에 지면 다시 판정해 다음 판정의 답을 돌려준다")
	@Test
	void run_whenLosesThenWins_returnsLaterAnswer() {
		AtomicInteger calls = new AtomicInteger();
		Supplier<String> attempt = () -> switch (calls.incrementAndGet()) {
			case 1 -> throw new DuplicatePaymentAttemptException();
			case 2 -> throw new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
			default -> "won";
		};

		assertThat(run(attempt)).isEqualTo("won");
		assertThat(calls).hasValue(3);
	}

	@DisplayName("새로 읽은 행에서 할 수 없는 전이도 경합에 진 것이라 다시 판정한다")
	@Test
	void run_whenTransitionRejected_retries() {
		AtomicInteger calls = new AtomicInteger();
		Supplier<String> attempt = () -> {
			if (calls.incrementAndGet() == 1) {
				throw new PaymentException(PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED);
			}
			return "won";
		};

		assertThat(run(attempt)).isEqualTo("won");
		assertThat(calls).hasValue(2);
	}

	@DisplayName("세 번 모두 지면 마지막 예외를 원인으로 담은 서버 오류를 던진다")
	@Test
	void run_whenLosesEveryRound_throwsInternalErrorWithLastLoss() {
		AtomicInteger calls = new AtomicInteger();
		PaymentException last = new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
		Supplier<String> attempt = () -> {
			if (calls.incrementAndGet() < 3) {
				throw new DuplicatePaymentAttemptException();
			}
			throw last;
		};

		assertThatThrownBy(() -> run(attempt))
			.isInstanceOfSatisfying(CustomException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_ERROR);
				assertThat(ex.getCause()).isSameAs(last);
			});
		assertThat(calls).hasValue(3);
	}

	@DisplayName("데드락과 락 대기 시간 초과는 다시 하지 않고 그대로 던진다")
	@Test
	void run_whenLockFailure_doesNotRetry() {
		AtomicInteger deadlockCalls = new AtomicInteger();
		AtomicInteger lockWaitCalls = new AtomicInteger();

		assertThatThrownBy(() -> run(() -> {
			deadlockCalls.incrementAndGet();
			throw new PessimisticLockingFailureException("deadlock");
		})).isInstanceOf(PessimisticLockingFailureException.class);
		assertThatThrownBy(() -> run(() -> {
			lockWaitCalls.incrementAndGet();
			throw new CannotAcquireLockException("lock wait timeout");
		})).isInstanceOf(CannotAcquireLockException.class);

		assertThat(deadlockCalls).hasValue(1);
		assertThat(lockWaitCalls).hasValue(1);
	}

	@DisplayName("경합이 아닌 결제 거부는 다시 하지 않고 그대로 던진다")
	@Test
	void run_whenBusinessRejection_doesNotRetry() {
		AtomicInteger calls = new AtomicInteger();

		assertThatThrownBy(() -> run(() -> {
			calls.incrementAndGet();
			throw new PaymentException(PaymentErrorCode.PAYMENT_RESULT_PENDING);
		})).isInstanceOfSatisfying(PaymentException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_RESULT_PENDING));

		assertThat(calls).hasValue(1);
	}

	private String run(Supplier<String> attempt) {
		return contentionRetry.run("test", attempt, PaymentContention::isLoss, PaymentContention::exhausted);
	}
}
