package com.commerce.stock.domain.repository;

import java.util.List;
import java.util.Optional;

import com.commerce.stock.domain.Stock;

public interface StockRepository {

	Optional<Stock> findByProductId(Long productId);

	Optional<Integer> findQuantityByProductId(Long productId);

	Optional<Stock> findByProductIdWithPessimisticLock(Long productId);

	List<Stock> findAllByProductIdInWithPessimisticLock(List<Long> productIds);

	/** 재고가 충분할 때만 차감하고, 바뀐 행 수(0 또는 1)를 돌려준다. */
	int decreaseIfEnough(Long productId, int quantity);

	Stock save(Stock stock);
}
