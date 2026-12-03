package com.commerce.payment.application.port;

import static org.mockito.BDDMockito.willAnswer;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 테스트가 열고 닫는 서킷. 내준 허락 가운데 아직 결과를 받거나 돌려받지 못한 수를 센다 — 남은 허락이 있으면
 * 반열림 서킷의 시험 호출 결과가 다 모이지 않아 거절이 풀리지 않는다.
 */
public class FakePgCallGuard implements PgCallGuard {

	private volatile boolean open;
	private final AtomicInteger granted = new AtomicInteger();
	private final AtomicInteger outstanding = new AtomicInteger();

	/** mock으로 바꿔 끼운 port가 이 가짜에 물어 답하게 한다 */
	public static FakePgCallGuard delegatedFrom(PgCallGuard guard) {
		FakePgCallGuard fake = new FakePgCallGuard();
		willAnswer(invocation -> fake.tryAcquire()).given(guard).tryAcquire();
		return fake;
	}

	@Override
	public Optional<PgCallPermit> tryAcquire() {
		if (open) {
			return Optional.empty();
		}
		granted.incrementAndGet();
		outstanding.incrementAndGet();
		return Optional.of(new Permit());
	}

	public void open() {
		this.open = true;
	}

	public void close() {
		this.open = false;
	}

	public int granted() {
		return granted.get();
	}

	public int outstanding() {
		return outstanding.get();
	}

	private final class Permit implements PgCallPermit {

		private final AtomicBoolean finished = new AtomicBoolean();

		@Override
		public void complete(boolean gatewayFault) {
			finish();
		}

		@Override
		public void release() {
			finish();
		}

		private void finish() {
			if (finished.compareAndSet(false, true)) {
				outstanding.decrementAndGet();
			}
		}
	}
}
