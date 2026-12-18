package com.commerce.cart.application.usecase;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import com.commerce.cart.application.service.RemoveCartItemService;
import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.retry.ContentionRetry;

class RemoveCartItemUseCaseTest {

	private static final Long MEMBER_ID = 1L;
	private static final Long PRODUCT_ID = 100L;

	private RemoveCartItemService removeCartItemService;
	private RemoveCartItemUseCase removeCartItemUseCase;

	@BeforeEach
	void setUp() {
		removeCartItemService = mock(RemoveCartItemService.class);
		removeCartItemUseCase = new RemoveCartItemUseCase(removeCartItemService, new ContentionRetry());
	}

	@DisplayName("낙관 락에 지면 처음부터 다시 삭제한다")
	@Test
	void remove_whenLostOptimisticLock_retriesAndSucceeds() {
		willThrow(conflict()).willDoNothing().given(removeCartItemService).remove(MEMBER_ID, PRODUCT_ID);

		assertThatCode(() -> removeCartItemUseCase.remove(MEMBER_ID, PRODUCT_ID)).doesNotThrowAnyException();

		verify(removeCartItemService, times(2)).remove(MEMBER_ID, PRODUCT_ID);
	}

	@DisplayName("다시 했을 때 항목이 이미 없으면 없는 항목의 삭제와 같은 거부를 그대로 내보낸다")
	@Test
	void remove_whenItemGoneOnRetry_propagatesNotFound() {
		CartException notFound = new CartException(CartErrorCode.CART_ITEM_NOT_FOUND);
		willThrow(conflict()).willThrow(notFound).given(removeCartItemService).remove(MEMBER_ID, PRODUCT_ID);

		assertThatThrownBy(() -> removeCartItemUseCase.remove(MEMBER_ID, PRODUCT_ID)).isSameAs(notFound);
		verify(removeCartItemService, times(2)).remove(MEMBER_ID, PRODUCT_ID);
	}

	@DisplayName("세 번 다 낙관 락에 지면 마지막 충돌을 그대로 던진다")
	@Test
	void remove_whenLostEveryRound_throwsLastConflict() {
		ObjectOptimisticLockingFailureException last = conflict();
		willThrow(conflict()).willThrow(conflict()).willThrow(last)
			.given(removeCartItemService).remove(MEMBER_ID, PRODUCT_ID);

		assertThatThrownBy(() -> removeCartItemUseCase.remove(MEMBER_ID, PRODUCT_ID)).isSameAs(last);
		verify(removeCartItemService, times(3)).remove(MEMBER_ID, PRODUCT_ID);
	}

	@DisplayName("낙관 락 충돌이 아니면 다시 하지 않는다")
	@Test
	void remove_whenNotOptimisticLock_propagatesWithoutRetry() {
		CartException notFound = new CartException(CartErrorCode.CART_ITEM_NOT_FOUND);
		willThrow(notFound).given(removeCartItemService).remove(MEMBER_ID, PRODUCT_ID);

		assertThatThrownBy(() -> removeCartItemUseCase.remove(MEMBER_ID, PRODUCT_ID)).isSameAs(notFound);
		verify(removeCartItemService, times(1)).remove(MEMBER_ID, PRODUCT_ID);
	}

	private static ObjectOptimisticLockingFailureException conflict() {
		return new ObjectOptimisticLockingFailureException(CartItem.class, PRODUCT_ID);
	}
}
