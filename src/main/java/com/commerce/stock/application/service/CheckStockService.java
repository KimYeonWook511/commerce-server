package com.commerce.stock.application.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.stock.domain.repository.StockRepository;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class CheckStockService {

	private final StockRepository stockRepository;

	/**
	 * 잠금 없이 읽은 수량으로 재고가 모자란 요청을 미리 거른다.
	 * 읽은 뒤 수량이 바뀔 수 있으므로 통과해도 차감이 보장되지 않는다. 최종 판단은 재고 차감이 한다.
	 */
	@Transactional(readOnly = true)
	public void ensureAvailable(Long productId, int quantity) {
		int available = stockRepository.findQuantityByProductId(productId)
			.orElseThrow(() -> new StockException(StockErrorCode.STOCK_NOT_FOUND));
		if (available < quantity) {
			throw new StockException(StockErrorCode.OUT_OF_STOCK);
		}
	}
}
