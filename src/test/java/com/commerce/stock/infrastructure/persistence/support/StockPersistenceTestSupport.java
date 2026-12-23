package com.commerce.stock.infrastructure.persistence.support;

import java.util.Optional;

import org.springframework.boot.test.context.TestComponent;

import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.JpaStockRepository;

import lombok.RequiredArgsConstructor;
import com.commerce.support.CleanupOrder;
import com.commerce.support.PersistenceTestSupport;

@TestComponent
@RequiredArgsConstructor
public class StockPersistenceTestSupport implements PersistenceTestSupport {

	private final JpaStockRepository stockRepository;

	@Override
	public CleanupOrder cleanupOrder() {
		return CleanupOrder.STOCK;
	}

	@Override
	public void deleteAllInBatch() {
		stockRepository.deleteAllInBatch();
	}

	public Stock save(Stock stock) {
		return stockRepository.save(stock);
	}

	public Optional<Stock> findByProductId(Long productId) {
		return stockRepository.findByProductId(productId);
	}

	public long count() {
		return stockRepository.count();
	}

	/** 이미 있는 재고 행의 수량을 도메인 메서드로 늘리거나 줄인 뒤 저장한다 */
	public void changeQuantity(Long productId, int delta) {
		Stock stock = findByProductId(productId).orElseThrow();
		if (delta < 0) {
			stock.decrease(-delta);
		} else {
			stock.increase(delta);
		}
		stockRepository.save(stock);
	}
}
