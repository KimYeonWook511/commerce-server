package com.commerce.cart.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;

import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.retry.ContentionRetry;

class UpdateCartItemQuantityUseCaseTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long PRODUCT_ID = 100L;

	private CartService cartService;
	private UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;

	@BeforeEach
	void setUp() {
		cartService = mock(CartService.class);
		updateCartItemQuantityUseCase = new UpdateCartItemQuantityUseCase(cartService, new ContentionRetry());
	}

	@DisplayName("수량 변경이 끝난 뒤 상품 수를 세어 답한다")
	@Test
	void update_countsItemsAfterWriting() {
		given(cartService.countItems(MEMBER_ID)).willReturn(2);

		CartItemSummaryResult result = updateCartItemQuantityUseCase.update(MEMBER_ID, PRODUCT_ID, 7);

		assertThat(result.getProductId()).isEqualTo(PRODUCT_ID);
		assertThat(result.getQuantity()).isEqualTo(7);
		assertThat(result.getItemCount()).isEqualTo(2);
		InOrder order = inOrder(cartService);
		order.verify(cartService).changeQuantity(MEMBER_ID, PRODUCT_ID, 7);
		order.verify(cartService).countItems(MEMBER_ID);
	}

	@DisplayName("데드락으로 두 번 져도 세 번째에 되면 성공으로 답한다")
	@Test
	void update_whenLostTwice_retriesAndSucceeds() {
		willThrow(new CartChangedConcurrentlyException())
			.willThrow(new CartChangedConcurrentlyException())
			.willDoNothing()
			.given(cartService).changeQuantity(MEMBER_ID, PRODUCT_ID, 7);
		given(cartService.countItems(MEMBER_ID)).willReturn(2);

		assertThat(updateCartItemQuantityUseCase.update(MEMBER_ID, PRODUCT_ID, 7).getItemCount()).isEqualTo(2);
		then(cartService).should(times(3)).changeQuantity(MEMBER_ID, PRODUCT_ID, 7);
	}

	@DisplayName("세 번 다 지면 CART_CONTENTION_EXHAUSTED를 던지고 상품 수를 세지 않는다")
	@Test
	void update_whenLostEveryRound_throwsExhausted() {
		CartChangedConcurrentlyException loss = new CartChangedConcurrentlyException();
		willThrow(loss).given(cartService).changeQuantity(MEMBER_ID, PRODUCT_ID, 7);

		assertThatThrownBy(() -> updateCartItemQuantityUseCase.update(MEMBER_ID, PRODUCT_ID, 7))
			.isInstanceOfSatisfying(CartException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(CartErrorCode.CART_CONTENTION_EXHAUSTED))
			.hasCause(loss);
		then(cartService).should(times(3)).changeQuantity(MEMBER_ID, PRODUCT_ID, 7);
		then(cartService).should(never()).countItems(any());
	}

	@DisplayName("락 대기 시간 초과는 다시 하지 않고 그대로 던진다")
	@Test
	void update_whenLockWaitTimedOut_propagatesWithoutRetry() {
		CannotAcquireLockException lockWaitTimeout = new CannotAcquireLockException("Lock wait timeout exceeded");
		willThrow(lockWaitTimeout).given(cartService).changeQuantity(MEMBER_ID, PRODUCT_ID, 7);

		assertThatThrownBy(() -> updateCartItemQuantityUseCase.update(MEMBER_ID, PRODUCT_ID, 7)).isSameAs(lockWaitTimeout);
		then(cartService).should(times(1)).changeQuantity(MEMBER_ID, PRODUCT_ID, 7);
	}
}
