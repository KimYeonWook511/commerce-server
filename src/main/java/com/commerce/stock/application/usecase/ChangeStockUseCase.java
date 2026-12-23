package com.commerce.stock.application.usecase;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.stock.application.dto.StockChangeCommand;
import com.commerce.stock.application.dto.StockChangeResult;
import com.commerce.stock.application.service.AdminStockService;
import com.commerce.stock.domain.exception.DuplicateStockIdempotencyKeyException;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;

import lombok.RequiredArgsConstructor;

/**
 * 같은 재고 멱등 키로 다른 상품의 변경과 겹치면 잠그는 재고 행이 달라 이력의 유일 제약에서 하나만 이긴다. 진 요청은
 * 이긴 이력이 보이도록 처음부터 다시 판정한다.
 */
@Component
@RequiredArgsConstructor
public class ChangeStockUseCase {

	private final AdminStockService adminStockService;
	private final ContentionRetry contentionRetry;

	public StockChangeResult change(StockChangeCommand command) {
		return contentionRetry.run("재고 운영 변경",
			() -> adminStockService.change(command),
			DuplicateStockIdempotencyKeyException.class::isInstance,
			lastLoss -> new StockException(StockErrorCode.STOCK_CONTENTION_EXHAUSTED, lastLoss));
	}
}
