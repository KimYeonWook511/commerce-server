package com.commerce.stock.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.commerce.stock.domain.Stock;

public interface StockRepository {

	Optional<Stock> findByProductId(Long productId);

	Optional<Integer> findQuantityByProductId(Long productId);

	/** 상품 번호별 재고 수량. 재고 행이 없는 상품은 0이다 */
	Map<Long, Integer> findQuantitiesByProductIds(Collection<Long> productIds);

	Optional<Stock> findByProductIdWithPessimisticLock(Long productId);

	List<Stock> findAllByProductIdInWithPessimisticLock(List<Long> productIds);

	Stock save(Stock stock);
}
