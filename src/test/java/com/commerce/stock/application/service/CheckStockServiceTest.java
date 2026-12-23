package com.commerce.stock.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class CheckStockServiceTest {

	@Mock
	private StockRepository stockRepository;

	@InjectMocks
	private CheckStockService checkStockService;

	@DisplayName("남은 수량이 주문 수량 이상이면 통과한다")
	@Test
	void ensureAvailable_whenEnough_pass() {
		// given
		given(stockRepository.findQuantityByProductId(1L)).willReturn(Optional.of(4));

		// when & then
		assertThatCode(() -> checkStockService.ensureAvailable(1L, 4)).doesNotThrowAnyException();
	}

	@DisplayName("남은 수량이 주문 수량보다 적으면 재고 부족 예외를 던진다")
	@Test
	void ensureAvailable_whenNotEnough_throwOutOfStock() {
		// given
		given(stockRepository.findQuantityByProductId(1L)).willReturn(Optional.of(3));

		// when & then
		assertThatThrownBy(() -> checkStockService.ensureAvailable(1L, 4))
			.isInstanceOf(StockException.class)
			.extracting(ex -> ((StockException)ex).getErrorCode())
			.isEqualTo(StockErrorCode.STOCK_NOT_ENOUGH);
	}

	@DisplayName("재고 행이 없으면 재고 없음 예외를 던진다")
	@Test
	void ensureAvailable_whenStockMissing_throwStockNotFound() {
		// given
		given(stockRepository.findQuantityByProductId(1L)).willReturn(Optional.empty());

		// when & then
		assertThatThrownBy(() -> checkStockService.ensureAvailable(1L, 4))
			.isInstanceOf(StockException.class)
			.extracting(ex -> ((StockException)ex).getErrorCode())
			.isEqualTo(StockErrorCode.STOCK_NOT_FOUND);
	}
}
