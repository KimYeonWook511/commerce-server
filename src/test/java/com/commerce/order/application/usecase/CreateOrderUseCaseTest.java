package com.commerce.order.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.service.CreateOrderService;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.domain.exception.DuplicateOrderAttemptException;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.payment.domain.Payment;

class CreateOrderUseCaseTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-18T03:00:00Z"), ZoneId.of("Asia/Seoul"));
	private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);

	private CreateOrderService createOrderService;
	private CreateOrderUseCase createOrderUseCase;

	@BeforeEach
	void setUp() {
		createOrderService = mock(CreateOrderService.class);
		createOrderUseCase = new CreateOrderUseCase(createOrderService, new ContentionRetry(), CLOCK);
	}

	static Stream<RuntimeException> losses() {
		return Stream.of(
			new DuplicateOrderAttemptException(),
			new OrderException(OrderErrorCode.ORDER_CONCURRENTLY_MODIFIED),
			new ObjectOptimisticLockingFailureException(Payment.class, 1L));
	}

	@DisplayName("유일 제약이나 주문·결제 행 버전에서 지면 처음부터 다시 판정해 이긴 쪽이 커밋한 상태로 답한다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("losses")
	void createOrder_whenLostContention_redecides(RuntimeException loss) {
		OrderCreateResult expected = mock(OrderCreateResult.class);
		given(createOrderService.execute(any(), eq(NOW))).willThrow(loss).willReturn(expected);

		OrderCreateResult result = createOrderUseCase.createOrder(command());

		assertThat(result).isSameAs(expected);
		verify(createOrderService, times(2)).execute(any(), eq(NOW));
	}

	@DisplayName("세 번 다 경합에 지면 서버 오류로 끝낸다")
	@Test
	void createOrder_whenLostEveryRound_throwsInternalError() {
		given(createOrderService.execute(any(), any())).willThrow(new DuplicateOrderAttemptException());

		assertThatThrownBy(() -> createOrderUseCase.createOrder(command()))
			.isInstanceOfSatisfying(OrderException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_CREATE_CONTENTION_EXHAUSTED);
				assertThat(ex.getErrorCode().getCode()).isEqualTo("INTERNAL_ERROR");
			});
		verify(createOrderService, times(3)).execute(any(), any());
	}

	static Stream<RuntimeException> notLosses() {
		return Stream.of(
			new OrderException(OrderErrorCode.ORDER_IN_PROGRESS),
			new DeadlockLoserDataAccessException("deadlock", null),
			new CannotAcquireLockException("lock wait timeout"));
	}

	@DisplayName("계약의 거부, 데드락, 락 대기 시간 초과는 다시 판정하지 않고 그대로 내보낸다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("notLosses")
	void createOrder_whenNotContentionLoss_propagatesWithoutRetry(RuntimeException failure) {
		given(createOrderService.execute(any(), any())).willThrow(failure);

		assertThatThrownBy(() -> createOrderUseCase.createOrder(command())).isSameAs(failure);
		verify(createOrderService, times(1)).execute(any(), any());
	}

	private static OrderCreateCommand command() {
		return OrderCreateCommand.builder()
			.memberId(1L)
			.idempotencyKey("idem-key")
			.items(List.of(OrderCreateItem.builder().productId(10L).quantity(1).build()))
			.expectedAmount(1000)
			.orderSource(OrderSource.DIRECT)
			.build();
	}
}
