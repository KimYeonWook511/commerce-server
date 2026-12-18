package com.commerce.cart.application.usecase;

import java.util.function.Function;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;

import com.commerce.cart.application.service.RemoveCartItemService;
import com.commerce.common.retry.ContentionRetry;

import lombok.RequiredArgsConstructor;

/**
 * 장바구니 삭제가 낙관 락에 지면 처음부터 다시 한다. 결제 완료가 그 항목을 먼저 줄였으면 줄어든 항목을 지우고, 이미
 * 지웠으면 없는 항목의 삭제와 같은 답을 받는다. 다 지면 마지막 충돌을 그대로 던진다.
 */
@Component
@RequiredArgsConstructor
public class RemoveCartItemUseCase {

	private final RemoveCartItemService removeCartItemService;
	private final ContentionRetry contentionRetry;

	public void remove(Long memberId, Long productId) {
		contentionRetry.run("장바구니 삭제",
			() -> {
				removeCartItemService.remove(memberId, productId);
				return null;
			},
			OptimisticLockingFailureException.class::isInstance, Function.identity());
	}
}
