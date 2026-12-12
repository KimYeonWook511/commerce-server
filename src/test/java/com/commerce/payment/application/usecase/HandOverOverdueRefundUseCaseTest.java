package com.commerce.payment.application.usecase;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.usecase.DispatchRefundUseCaseTest.MovableClock;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;

/**
 * 1시간 넘기기가 정책의 경계로 고르고, 건마다 고를 때 본 값으로 넘기며, 한 건의 실패나 경합이 나머지를 막지 않는지
 * 본다. 정책은 진짜를 쓴다.
 */
@ExtendWith(MockitoExtension.class)
class HandOverOverdueRefundUseCaseTest {

	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 11, 0);

	@Mock
	private RefundRepository refundRepository;
	@Mock
	private RefundService refundService;

	private HandOverOverdueRefundUseCase useCase;

	@BeforeEach
	void setUp() {
		RefundPostProcessPolicy policy = new RefundPostProcessPolicy(
			List.of(Duration.ofSeconds(10)), Duration.ofHours(1), 100);
		useCase = new HandOverOverdueRefundUseCase(refundRepository, refundService, policy, new MovableClock(NOW));
	}

	@DisplayName("열린 지 1시간이 된 환불을 고르고 고를 때 본 값과 지금 시각으로 넘긴다")
	@Test
	void handOver_selectsAtHourAndPassesObservedBasis() {
		List<RefundTarget> targets = givenTargets(1);

		useCase.handOver();

		then(refundRepository).should().findHandOverTargets(NOW.minusHours(1));
		then(refundService).should().handOver(1L, targets.get(0).basis(), NOW);
	}

	@DisplayName("한 건이 예외로 끝나거나 경합에 져도 다음 건을 넘긴다")
	@Test
	void handOver_whenOneFailsOrLoses_handsOverNext() {
		givenTargets(3);
		given(refundService.handOver(eq(1L), any(), any())).willThrow(new IllegalStateException("깨짐"));
		given(refundService.handOver(eq(2L), any(), any()))
			.willThrow(new PaymentException(PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED));

		assertThatCode(useCase::handOver).doesNotThrowAnyException();

		then(refundService).should().handOver(eq(3L), any(), any());
	}

	private List<RefundTarget> givenTargets(int count) {
		List<RefundTarget> targets = LongStream.rangeClosed(1, count)
			.mapToObj(id -> new RefundTarget(id, RefundStatus.UNKNOWN, 0, 2, NOW.minusMinutes(50)))
			.toList();
		given(refundRepository.findHandOverTargets(any())).willReturn(targets);
		return targets;
	}
}
