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

import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class DecreaseStockServiceTest {

	@Mock
	private StockRepository stockRepository;

	@InjectMocks
	private DecreaseStockService decreaseStockService;

	@DisplayName("재고가 충분하면 차감한다")
	@Test
	void decrease_whenEnough_decrease() {
		// given
		given(stockRepository.decreaseIfEnough(1L, 4)).willReturn(1);

		// when
		decreaseStockService.decrease(1L, 4);

		// then
		then(stockRepository).should().decreaseIfEnough(1L, 4);
		then(stockRepository).should(never()).findByProductId(any());
	}

	@DisplayName("재고가 모자라면 재고 부족 예외를 던진다")
	@Test
	void decrease_whenNotEnough_throwOutOfStock() {
		// given
		given(stockRepository.decreaseIfEnough(1L, 4)).willReturn(0);
		given(stockRepository.findByProductId(1L)).willReturn(Optional.of(Stock.create(1L, 3)));

		// when & then
		assertThatThrownBy(() -> decreaseStockService.decrease(1L, 4))
			.isInstanceOf(StockException.class)
			.extracting(ex -> ((StockException)ex).getErrorCode())
			.isEqualTo(StockErrorCode.OUT_OF_STOCK);
	}

	@DisplayName("재고 행이 없으면 재고 없음 예외를 던진다")
	@Test
	void decrease_whenStockMissing_throwStockNotFound() {
		// given
		given(stockRepository.decreaseIfEnough(1L, 4)).willReturn(0);
		given(stockRepository.findByProductId(1L)).willReturn(Optional.empty());

		// when & then
		assertThatThrownBy(() -> decreaseStockService.decrease(1L, 4))
			.isInstanceOf(StockException.class)
			.extracting(ex -> ((StockException)ex).getErrorCode())
			.isEqualTo(StockErrorCode.STOCK_NOT_FOUND);
	}

	@DisplayName("차감 수량이 0 이하면 DB에 가지 않고 예외를 던진다")
	@Test
	void decrease_whenQuantityNotPositive_throwInvalidQuantity() {
		// when & then
		assertThatThrownBy(() -> decreaseStockService.decrease(1L, 0))
			.isInstanceOf(StockException.class)
			.extracting(ex -> ((StockException)ex).getErrorCode())
			.isEqualTo(StockErrorCode.INVALID_DECREASE_QUANTITY);
		then(stockRepository).shouldHaveNoInteractions();
	}
}
