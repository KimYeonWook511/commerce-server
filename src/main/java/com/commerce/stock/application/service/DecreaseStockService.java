package com.commerce.stock.application.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.stock.domain.repository.StockRepository;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class DecreaseStockService {

	private final StockRepository stockRepository;

	@Transactional
	public void decrease(Long productId, int quantity) {
		if (quantity <= 0) {
			throw new StockException(StockErrorCode.INVALID_DECREASE_QUANTITY);
		}

		// 수량 확인과 차감을 UPDATE 한 번으로 한다. UPDATE가 잡은 행 잠금은 커밋까지 유지돼 동시 차감은 한 줄로 선다.
		if (stockRepository.decreaseIfEnough(productId, quantity) == 1) {
			return;
		}

		if (stockRepository.findByProductId(productId).isEmpty()) {
			throw new StockException(StockErrorCode.STOCK_NOT_FOUND);
		}
		throw new StockException(StockErrorCode.OUT_OF_STOCK);
	}
}
