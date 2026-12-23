package com.commerce.stock.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class DecreaseStockServiceTest {

	@Mock
	private StockRepository stockRepository;

	@Mock
	private StockHistoryRepository stockHistoryRepository;

	@InjectMocks
	private DecreaseStockService decreaseStockService;

	@DisplayName("비관적 락으로 조회한 재고를 줄이고, 바뀐 수량과 바뀐 뒤 재고 수량·사유·주문 번호를 이력으로 저장한다")
	@Test
	void decrease_whenStockExists_decreaseQuantityAndSavesHistory() {
		// given
		Stock stock = createStock(10);
		given(stockRepository.findByProductIdWithPessimisticLock(1L)).willReturn(Optional.of(stock));

		// when
		decreaseStockService.decrease(1L, 4, 77L);

		// then
		assertThat(stock.getQuantity()).isEqualTo(6);
		ArgumentCaptor<StockHistory> saved = ArgumentCaptor.forClass(StockHistory.class);
		then(stockHistoryRepository).should().save(saved.capture());
		StockHistory history = saved.getValue();
		assertThat(history.getProductId()).isEqualTo(1L);
		assertThat(history.getQuantityChange()).isEqualTo(-4);
		assertThat(history.getStockQuantity()).isEqualTo(6);
		assertThat(history.getReason()).isEqualTo(StockChangeReason.ORDER_CREATED);
		assertThat(history.getOrderId()).isEqualTo(77L);
		assertThat(history.getOperatorMemberId()).isNull();
	}

	@DisplayName("재고가 모자라면 STOCK_NOT_ENOUGH로 거부하고 이력을 저장하지 않는다")
	@Test
	void decrease_whenStockNotEnough_savesNoHistory() {
		// given
		given(stockRepository.findByProductIdWithPessimisticLock(1L)).willReturn(Optional.of(createStock(3)));

		// when & then
		assertThatThrownBy(() -> decreaseStockService.decrease(1L, 4, 77L))
			.isInstanceOfSatisfying(StockException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(StockErrorCode.STOCK_NOT_ENOUGH));
		then(stockHistoryRepository).shouldHaveNoInteractions();
	}

	private Stock createStock(int quantity) {
		return Stock.create(1L, quantity);
	}
}
