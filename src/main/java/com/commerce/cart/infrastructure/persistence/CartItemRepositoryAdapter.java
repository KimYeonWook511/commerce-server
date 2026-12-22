package com.commerce.cart.infrastructure.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.repository.CartItemRepository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class CartItemRepositoryAdapter implements CartItemRepository {

	private final JpaCartItemRepository jpaCartItemRepository;

	@Override
	public CartItem save(CartItem cartItem) {
		return jpaCartItemRepository.save(cartItem);
	}

	@Override
	public Optional<CartItem> findByMemberIdAndProductId(Long memberId, Long productId) {
		return jpaCartItemRepository.findByMemberIdAndProductId(memberId, productId);
	}

	@Override
	public List<CartItem> findAllByMemberIdOrderByCreatedAtDescIdDesc(Long memberId) {
		return jpaCartItemRepository.findAllByMemberIdOrderByCreatedAtDescIdDesc(memberId);
	}

	@Override
	public List<CartItem> findAllByMemberIdAndProductIdInForUpdate(Long memberId, Collection<Long> productIds) {
		return jpaCartItemRepository.findAllByMemberIdAndProductIdInForUpdate(memberId, productIds);
	}

	@Override
	public void delete(CartItem cartItem) {
		jpaCartItemRepository.delete(cartItem);
	}
}
