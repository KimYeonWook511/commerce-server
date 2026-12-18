package com.commerce.cart.infrastructure.persistence;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.repository.CartItemRepository;
import com.commerce.payment.application.port.CartItemSubtractor;

import lombok.RequiredArgsConstructor;

/**
 * 결제 완료 트랜잭션 안에서 구매자의 장바구니 항목을 잠가 주문 수량만큼 뺀다. 잠근 항목은 버전이 올라, 겹친 회원의
 * 장바구니 변경은 낙관 락에 져 뺀 뒤의 수량으로 다시 처리한다. 재고는 건드리지 않는다.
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
