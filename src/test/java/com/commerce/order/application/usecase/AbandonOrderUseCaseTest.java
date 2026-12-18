package com.commerce.order.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.order.application.dto.OrderAbandonResult;
import com.commerce.order.application.service.AbandonOrderService;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

class AbandonOrderUseCaseTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long ORDER_ID = 10L;

	private AbandonOrderService abandonOrderService;
	private AbandonOrderUseCase abandonOrderUseCase;

	@BeforeEach
	void setUp() {
		abandonOrderService = mock(AbandonOrderService.class);
		abandonOrderUseCase = new AbandonOrderUseCase(abandonOrderService, new ContentionRetry());
	}

	static Stream<RuntimeException> losses() {
		return Stream.of(
			new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED),
			new OrderException(OrderErrorCode.ORDER_CONCURRENTLY_MODIFIED));
	}

	@DisplayName("결제 시도나 주문 행 버전에서 지면 처음부터 다시 판정해 이긴 쪽이 커밋한 상태로 답한다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("losses")
	void abandon_whenLostContention_redecides(RuntimeException loss) {
		OrderAbandonResult expected = new OrderAbandonResult(ORDER_ID, OrderStatus.CANCELED);
		given(abandonOrderService.abandon(MEMBER_ID, ORDER_ID)).willThrow(loss).willReturn(expected);

		OrderAbandonResult result = abandonOrderUseCase.abandon(MEMBER_ID, ORDER_ID);

		assertThat(result).isEqualTo(expected);
		verify(abandonOrderService, times(2)).abandon(MEMBER_ID, ORDER_ID);
	}

	@DisplayName("세 번 다 경합에 지면 서버 오류로 끝낸다")
	@Test
	void abandon_whenLostEveryRound_throwsInternalError() {
		given(abandonOrderService.abandon(MEMBER_ID, ORDER_ID))
			.willThrow(new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED));

		assertThatThrownBy(() -> abandonOrderUseCase.abandon(MEMBER_ID, ORDER_ID))
			.isInstanceOfSatisfying(OrderException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ABANDON_CONTENTION_EXHAUSTED);
				assertThat(ex.getErrorCode().getCode()).isEqualTo("INTERNAL_ERROR");
			});
		verify(abandonOrderService, times(3)).abandon(MEMBER_ID, ORDER_ID);
	}

	static Stream<RuntimeException> notLosses() {
		return Stream.of(
			new OrderException(OrderErrorCode.ORDER_NOT_FOUND),
			new OrderException(OrderErrorCode.ABANDON_PAYMENT_RESULT_PENDING),
			new OrderException(OrderErrorCode.ABANDON_ORDER_ALREADY_PAID),
			new DeadlockLoserDataAccessException("deadlock", null),
			new CannotAcquireLockException("lock wait timeout"));
	}

	@DisplayName("계약의 거부, 데드락, 락 대기 시간 초과는 다시 판정하지 않고 그대로 내보낸다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("notLosses")
	void abandon_whenNotContentionLoss_propagatesWithoutRetry(RuntimeException failure) {
		given(abandonOrderService.abandon(MEMBER_ID, ORDER_ID)).willThrow(failure);

		assertThatThrownBy(() -> abandonOrderUseCase.abandon(MEMBER_ID, ORDER_ID)).isSameAs(failure);
		verify(abandonOrderService, times(1)).abandon(MEMBER_ID, ORDER_ID);
	}
}
