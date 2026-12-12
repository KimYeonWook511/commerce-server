package com.commerce.common.retry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ContentionRetryTest {

	private final ContentionRetry contentionRetry = new ContentionRetry();

	private final Predicate<RuntimeException> isLoss = ex -> ex instanceof Lost;
	private final Function<RuntimeException, RuntimeException> onExhausted = Exhausted::new;

	@DisplayName("부른 쪽이 경합에 졌다고 본 예외면 다시 판정해 다음 판정의 답을 돌려준다")
	@Test
	void run_whenLosesThenWins_returnsLaterAnswer() {
		AtomicInteger calls = new AtomicInteger();
		Supplier<String> attempt = () -> {
			if (calls.incrementAndGet() < 3) {
				throw new Lost();
			}
			return "won";
		};

		assertThat(contentionRetry.run("test", attempt, isLoss, onExhausted)).isEqualTo("won");
		assertThat(calls).hasValue(3);
	}

	@DisplayName("세 번 모두 지면 부른 쪽이 마지막에 진 예외로 만든 예외를 던진다")
	@Test
	void run_whenLosesEveryRound_throwsWhatCallerBuiltFromLastLoss() {
		AtomicInteger calls = new AtomicInteger();
		Lost last = new Lost();
		Supplier<String> attempt = () -> {
			if (calls.incrementAndGet() < 3) {
				throw new Lost();
			}
			throw last;
		};

		assertThatThrownBy(() -> contentionRetry.run("test", attempt, isLoss, onExhausted))
			.isInstanceOfSatisfying(Exhausted.class, ex -> assertThat(ex.getCause()).isSameAs(last));
		assertThat(calls).hasValue(3);
	}

	@DisplayName("부른 쪽이 경합으로 보지 않은 예외는 다시 하지 않고 그대로 던진다")
	@Test
	void run_whenNotLoss_doesNotRetry() {
		AtomicInteger calls = new AtomicInteger();
		IllegalStateException rejection = new IllegalStateException("rejected");

		assertThatThrownBy(() -> contentionRetry.run("test", () -> {
			calls.incrementAndGet();
			throw rejection;
		}, isLoss, onExhausted)).isSameAs(rejection);

		assertThat(calls).hasValue(1);
	}

	private static class Lost extends RuntimeException {
	}

	private static class Exhausted extends RuntimeException {

		Exhausted(RuntimeException cause) {
			super(cause);
		}
	}
}
