package com.commerce.stock.infrastructure.persistence.support;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;

import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.infrastructure.persistence.JpaStockHistoryRepository;
import com.commerce.stock.infrastructure.persistence.JpaStockRepository;

import lombok.RequiredArgsConstructor;
import com.commerce.support.CleanupOrder;
import com.commerce.support.PersistenceTestSupport;

@TestComponent
@RequiredArgsConstructor
public class StockPersistenceTestSupport implements PersistenceTestSupport {

	private final JpaStockRepository stockRepository;
	private final JpaStockHistoryRepository stockHistoryRepository;
	private final JdbcTemplate jdbcTemplate;

	@Override
	public CleanupOrder cleanupOrder() {
		return CleanupOrder.STOCK;
	}

	@Override
	public void deleteAllInBatch() {
		stockHistoryRepository.deleteAllInBatch();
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

	/** 상품의 이력 전부. 최신순이다 */
	public List<StockHistory> findHistories(Long productId) {
		return stockHistoryRepository.findAllByProductIdOrderByIdDesc(productId, Pageable.unpaged());
	}

	/** 상품의 이력을 만든 때를 하나로 맞춘다. 감사 컬럼이라 엔티티로는 바꿀 수 없어 행을 직접 고친다 */
	public void alignHistoryCreatedAt(Long productId, LocalDateTime createdAt) {
		jdbcTemplate.update("UPDATE tbl_stock_history SET created_at = ? WHERE product_id = ?", createdAt, productId);
	}
}
