package com.commerce.cart.application.usecase;

import org.springframework.stereotype.Component;

import com.commerce.cart.application.dto.CartItemAddCommand;
import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.retry.ContentionRetry;

import lombok.RequiredArgsConstructor;

/**
 * 담기가 겹친 요청에 지면 처음부터 다시 한다. 같은 상품이 먼저 담겼으면 수량을 더하고, 읽은 상품이 빠졌으면 새로
 * 담는다.
 */
@Component
@RequiredArgsConstructor
public class AddCartItemUseCase {

	private final CartService cartService;
	private final ContentionRetry contentionRetry;

	public CartItemSummaryResult add(CartItemAddCommand command) {
		int quantity = contentionRetry.run("장바구니 담기",
			() -> cartService.add(command),
			CartChangedConcurrentlyException.class::isInstance,
			lastLoss -> new CartException(CartErrorCode.CART_CONTENTION_EXHAUSTED, lastLoss));

		return CartItemSummaryResult.builder()
			.productId(command.getProductId())
			.quantity(quantity)
			.itemCount(cartService.countItems(command.getMemberId()))
			.build();
	}
}
