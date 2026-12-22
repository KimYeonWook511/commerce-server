package com.commerce.cart.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.domain.exception.CartChangedConcurrentlyException;

/**
 * 담기·수량 변경·삭제가 쓰는 {@link #addQuantity}·{@link #insertIfNotFull}·{@link #changeQuantity}·{@link #deleteAll}은
 * 조건과 쓰기가 한 문장이라 그 사이에 다른 요청이 끼어들지 못한다. 넷 모두 데드락으로 지면
 * {@link CartChangedConcurrentlyException}을 던진다.
 */
public interface CartItemRepository {

	/** 이미 있는 행의 수량을 저장할 때만 쓴다. 새 상품은 {@link #insertIfNotFull}로 넣는다 */
	CartItem save(CartItem cartItem);

	Optional<CartItem> findByMemberIdAndProductId(Long memberId, Long productId);

	/** 늦게 담은 것부터. 담은 때가 같으면 늦게 저장된 것부터라 조회마다 순서가 같다 */
	List<CartItem> findAllByMemberIdOrderByCreatedAtDescIdDesc(Long memberId);

	/** 그 회원의 그 상품 항목만 상품 번호 순으로 잠가 읽는다 */
	List<CartItem> findAllByMemberIdAndProductIdInForUpdate(Long memberId, Collection<Long> productIds);

	int countByMemberId(Long memberId);

	/** @return 그 상품이 없거나 더한 수량이 상한을 넘어 바꾸지 않았으면 false */
	boolean addQuantity(Long memberId, Long productId, int delta);

	/**
	 * 장바구니가 가득 차지 않았으면 새 상품을 넣는다. 가득 찼어도 그 상품이 이미 있으면 가득 찼다고 답하지 않고
	 * {@link CartChangedConcurrentlyException}을 던져, 다시 하면서 수량을 더하게 한다. 상한은 반복 읽기 트랜잭션에서만
	 * 지켜진다.
	 *
	 * @return 가득 차서 넣지 않았으면 false
	 */
	boolean insertIfNotFull(CartItem cartItem);

	/** @return 그 상품이 없으면 false */
	boolean changeQuantity(Long memberId, Long productId, int quantity);

	/** 장바구니에 없는 상품 번호는 건너뛴다. 모두 지워지거나 하나도 지워지지 않는다 */
	void deleteAll(Long memberId, Collection<Long> productIds);

	void delete(CartItem cartItem);
}
