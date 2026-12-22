package com.commerce.cart.application.usecase;

import org.springframework.stereotype.Component;

import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.retry.ContentionRetry;

import lombok.RequiredArgsConstructor;

/** 수량 변경이 데드락으로 지면 다시 한다 */
@Component
@RequiredArgsConstructor
public class UpdateCartItemQuantityUseCase {

	private final CartService cartService;
	private final ContentionRetry contentionRetry;

	public CartItemSummaryResult update(Long memberId, Long productId, int quantity) {
		contentionRetry.run("장바구니 수량 변경",
			() -> {
				cartService.changeQuantity(memberId, productId, quantity);
				return null;
			},
			CartChangedConcurrentlyException.class::isInstance,
			lastLoss -> new CartException(CartErrorCode.CART_CONTENTION_EXHAUSTED, lastLoss));

		return CartItemSummaryResult.builder()
			.productId(productId)
			.quantity(quantity)
			.itemCount(cartService.countItems(memberId))
			.build();
	}
}
