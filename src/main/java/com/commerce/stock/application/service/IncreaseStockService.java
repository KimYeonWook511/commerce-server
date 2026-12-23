package com.commerce.stock.application.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.domain.repository.StockRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class IncreaseStockService {

	private final StockRepository stockRepository;
	private final StockHistoryRepository stockHistoryRepository;

	/** 주문이 돌려준 재고를 늘리고 그 이력을 같은 트랜잭션에서 남긴다. 재고 상한은 따지지 않는다 */
	@Transactional
	public void increase(Long productId, int quantity, StockChangeReason reason, Long orderId) {
		// 주문/복구 흐름의 실제 재고 변경은 동시 요청 정합성을 위해 비관적 락으로 처리한다.
		Stock stock = stockRepository.findByProductIdWithPessimisticLock(productId)
			.orElseThrow(() -> new StockException(StockErrorCode.STOCK_NOT_FOUND));

		stock.increase(quantity);
		stockHistoryRepository.save(StockHistory.byOrder(
			productId, quantity, stock.getQuantity(), reason, orderId));
	}
}
