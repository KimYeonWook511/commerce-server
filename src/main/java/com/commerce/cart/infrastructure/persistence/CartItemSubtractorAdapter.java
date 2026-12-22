package com.commerce.cart.infrastructure.persistence;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.payment.application.port.CartItemSubtractor;

import lombok.RequiredArgsConstructor;

/**
 * 결제 완료 트랜잭션 안에서 구매자의 장바구니 상품을 잠가 주문 수량만큼 뺀다. 그 상품의 겹친 담기·수량 변경·삭제는
 * 이 트랜잭션이 끝나기를 기다린 뒤 뺀 다음의 수량으로 처리된다. 재고는 건드리지 않는다.
 */
@Component
@RequiredArgsConstructor
public class CartItemSubtractorAdapter implements CartItemSubtractor {

	private final CartItemRepository cartItemRepository;

	@Override
	public void subtract(Long memberId, Map<Long, Integer> quantitiesByProductId) {
		List<CartItem> cartItems =
			cartItemRepository.findAllByMemberIdAndProductIdInForUpdate(memberId, quantitiesByProductId.keySet());
		for (CartItem cartItem : cartItems) {
			if (cartItem.subtractOrdered(quantitiesByProductId.get(cartItem.getProductId()))) {
				cartItemRepository.delete(cartItem);
			} else {
				cartItemRepository.save(cartItem);
			}
		}
	}
}
