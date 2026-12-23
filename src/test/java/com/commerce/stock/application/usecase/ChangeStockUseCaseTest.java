package com.commerce.stock.application.usecase;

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
import com.commerce.stock.application.dto.StockChangeCommand;
import com.commerce.stock.application.dto.StockChangeResult;
import com.commerce.stock.application.service.AdminStockService;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.exception.DuplicateStockIdempotencyKeyException;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;

class ChangeStockUseCaseTest {

	private static final StockChangeCommand COMMAND = StockChangeCommand.builder()
		.operatorMemberId(10L)
		.idempotencyKey("key")
		.productId(1L)
		.quantityChange(10)
		.reason(StockChangeReason.INBOUND)
		.build();

	private AdminStockService adminStockService;
	private ChangeStockUseCase changeStockUseCase;

	@BeforeEach
	void setUp() {
		adminStockService = mock(AdminStockService.class);
		changeStockUseCase = new ChangeStockUseCase(adminStockService, new ContentionRetry());
	}

	@DisplayName("같은 재고 멱등 키의 다른 변경에 지면 처음부터 다시 판정한 결과로 답한다")
	@Test
	void change_whenLostToSameKey_redecides() {
		given(adminStockService.change(COMMAND))
			.willThrow(new DuplicateStockIdempotencyKeyException())
			.willReturn(new StockChangeResult(15));

		assertThat(changeStockUseCase.change(COMMAND)).isEqualTo(new StockChangeResult(15));
		verify(adminStockService, times(2)).change(COMMAND);
	}

	@DisplayName("세 번 다 지면 서버 오류로 끝낸다")
	@Test
	void change_whenLostEveryRound_throwsInternalError() {
		given(adminStockService.change(COMMAND)).willThrow(new DuplicateStockIdempotencyKeyException());

		assertThatThrownBy(() -> changeStockUseCase.change(COMMAND))
			.isInstanceOfSatisfying(StockException.class, ex -> {
				assertThat(ex.getErrorCode()).isEqualTo(StockErrorCode.STOCK_CONTENTION_EXHAUSTED);
				assertThat(ex.getErrorCode().getCode()).isEqualTo("INTERNAL_ERROR");
			});
		verify(adminStockService, times(3)).change(COMMAND);
	}

	static Stream<RuntimeException> notLosses() {
		return Stream.of(
			new StockException(StockErrorCode.STOCK_NOT_ENOUGH),
			new StockException(StockErrorCode.STOCK_IDEMPOTENCY_KEY_CONFLICT),
			new DeadlockLoserDataAccessException("deadlock", null),
			new CannotAcquireLockException("lock wait timeout"));
	}

	@DisplayName("계약의 거부, 데드락, 락 대기 시간 초과는 다시 판정하지 않고 그대로 내보낸다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("notLosses")
	void change_whenNotLostToSameKey_propagatesWithoutRetry(RuntimeException failure) {
		given(adminStockService.change(COMMAND)).willThrow(failure);

		assertThatThrownBy(() -> changeStockUseCase.change(COMMAND)).isSameAs(failure);
		verify(adminStockService, times(1)).change(COMMAND);
	}
}
