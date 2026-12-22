package com.commerce.cart.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.retry.ContentionRetry;

class AddCartItemUseCaseTest {

	private static final CartItemAddCommand COMMAND =
		CartItemAddCommand.builder().memberId(1L).productId(100L).quantity(3).build();

	private CartService cartService;
	private AddCartItemUseCase addCartItemUseCase;

	@BeforeEach
	void setUp() {
		cartService = mock(CartService.class);
		addCartItemUseCase = new AddCartItemUseCase(cartService, new ContentionRetry());
	}

	@DisplayName("담기가 끝난 뒤 상품 수를 세어 담은 뒤의 수량과 함께 답한다")
	@Test
	void add_countsItemsAfterAdding() {
		given(cartService.add(COMMAND)).willReturn(5);
		given(cartService.countItems(1L)).willReturn(2);

		CartItemSummaryResult result = addCartItemUseCase.add(COMMAND);

		assertThat(result.getProductId()).isEqualTo(100L);
		assertThat(result.getQuantity()).isEqualTo(5);
		assertThat(result.getItemCount()).isEqualTo(2);
		InOrder order = inOrder(cartService);
		order.verify(cartService).add(COMMAND);
		order.verify(cartService).countItems(1L);
	}

	@DisplayName("두 번 지고 세 번째에 담기면 그 결과로 답한다")
	@Test
	void add_whenLostTwice_retriesAndSucceeds() {
		given(cartService.add(COMMAND))
			.willThrow(new CartChangedConcurrentlyException())
			.willThrow(new CartChangedConcurrentlyException())
			.willReturn(5);

		assertThat(addCartItemUseCase.add(COMMAND).getQuantity()).isEqualTo(5);
		then(cartService).should(times(3)).add(COMMAND);
	}

	@DisplayName("세 번 다 지면 CART_CONTENTION_EXHAUSTED를 던지고 상품 수를 세지 않는다")
	@Test
	void add_whenLostEveryRound_throwsExhausted() {
		CartChangedConcurrentlyException lastLoss = new CartChangedConcurrentlyException();
		given(cartService.add(COMMAND))
			.willThrow(new CartChangedConcurrentlyException(), new CartChangedConcurrentlyException(), lastLoss);

		assertThatThrownBy(() -> addCartItemUseCase.add(COMMAND))
			.isInstanceOfSatisfying(CartException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(CartErrorCode.CART_CONTENTION_EXHAUSTED))
			.hasCause(lastLoss);
		then(cartService).should(times(3)).add(COMMAND);
		then(cartService).should(never()).countItems(any());
	}

	@DisplayName("업무 거부와 락 대기 시간 초과는 다시 하지 않고 그대로 던진다")
	@Test
	void add_whenNotLost_propagatesWithoutRetry() {
		CartException full = new CartException(CartErrorCode.CART_FULL);
		CannotAcquireLockException lockWaitTimeout = new CannotAcquireLockException("Lock wait timeout exceeded");
		given(cartService.add(COMMAND)).willThrow(full, lockWaitTimeout);

		assertThatThrownBy(() -> addCartItemUseCase.add(COMMAND)).isSameAs(full);
		assertThatThrownBy(() -> addCartItemUseCase.add(COMMAND)).isSameAs(lockWaitTimeout);
		then(cartService).should(times(2)).add(COMMAND);
	}
}
