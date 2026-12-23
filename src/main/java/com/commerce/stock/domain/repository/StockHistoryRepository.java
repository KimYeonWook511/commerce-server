package com.commerce.stock.domain.repository;

import java.util.List;
import java.util.Optional;

import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.DuplicateStockIdempotencyKeyException;

public interface StockHistoryRepository {

	/** 같은 운영자의 같은 재고 멱등 키가 이미 묶여 있으면 {@link DuplicateStockIdempotencyKeyException}이다 */
	StockHistory save(StockHistory stockHistory);

	Optional<StockHistory> findByOperatorMemberIdAndIdempotencyKey(Long operatorMemberId, String idempotencyKey);

	long countByProductId(Long productId);

	/** 상품의 이력을 최신순으로 offset만큼 건너뛰고 limit개까지 읽는다. offset은 limit의 배수다 */
	List<StockHistory> findPageByProductId(Long productId, long offset, int limit);
}
