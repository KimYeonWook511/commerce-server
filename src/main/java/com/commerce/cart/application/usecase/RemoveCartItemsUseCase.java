package com.commerce.cart.application.usecase;

import java.util.Collection;

import org.springframework.stereotype.Component;

import com.commerce.cart.application.dto.CartItemCountResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.retry.ContentionRetry;

import lombok.RequiredArgsConstructor;

/** 삭제가 데드락으로 지면 다시 한다 */
@Component
@RequiredArgsConstructor
public class RemoveCartItemsUseCase {

	private final CartService cartService;
	private final ContentionRetry contentionRetry;

	public CartItemCountResult remove(Long memberId, Collection<Long> productIds) {
		contentionRetry.run("장바구니 삭제",
			() -> {
				cartService.remove(memberId, productIds);
				return null;
			},
			CartChangedConcurrentlyException.class::isInstance,
			lastLoss -> new CartException(CartErrorCode.CART_CONTENTION_EXHAUSTED, lastLoss));

		return new CartItemCountResult(cartService.countItems(memberId));
	}
}
