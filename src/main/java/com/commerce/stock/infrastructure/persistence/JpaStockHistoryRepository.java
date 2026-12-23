package com.commerce.stock.infrastructure.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import com.commerce.stock.domain.StockHistory;

public interface JpaStockHistoryRepository extends JpaRepository<StockHistory, Long> {

	Optional<StockHistory> findByOperatorMemberIdAndIdempotencyKey(Long operatorMemberId, String idempotencyKey);

	long countByProductId(Long productId);

	List<StockHistory> findAllByProductIdOrderByIdDesc(Long productId, Pageable pageable);
}
