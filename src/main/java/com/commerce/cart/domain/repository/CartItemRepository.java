package com.commerce.cart.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.commerce.cart.domain.CartItem;

public interface CartItemRepository {

	CartItem save(CartItem cartItem);

	Optional<CartItem> findByMemberIdAndProductId(Long memberId, Long productId);

	List<CartItem> findAllByMemberIdOrderByCreatedAtDesc(Long memberId);

	/** 그 회원의 그 상품 항목만 상품 번호 순으로 잠가 읽는다 */
	List<CartItem> findAllByMemberIdAndProductIdInForUpdate(Long memberId, Collection<Long> productIds);

	void delete(CartItem cartItem);

	void deleteByMemberIdAndProductIdIn(Long memberId, List<Long> productIds);
}
