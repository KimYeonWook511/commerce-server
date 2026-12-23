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
import com.commerce.stock.domain.StockRules;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.domain.repository.StockRepository;

@ExtendWith(MockitoExtension.class)
class IncreaseStockServiceTest {

	@Mock
	private StockRepository stockRepository;

	@Mock
	private StockHistoryRepository stockHistoryRepository;

	@InjectMocks
	private IncreaseStockService increaseStockService;

	@DisplayName("비관적 락으로 조회한 재고를 늘리고, 바뀐 수량과 바뀐 뒤 재고 수량·사유·주문 번호를 이력으로 저장한다")
	@Test
	void increase_whenStockExists_increaseQuantityAndSavesHistory() {
		// given
		Stock stock = createStock(5);
		given(stockRepository.findByProductIdWithPessimisticLock(1L)).willReturn(Optional.of(stock));

		// when
		increaseStockService.increase(1L, 3, StockChangeReason.ORDER_CANCELED, 77L);

		// then
		assertThat(stock.getQuantity()).isEqualTo(8);
		ArgumentCaptor<StockHistory> saved = ArgumentCaptor.forClass(StockHistory.class);
		then(stockHistoryRepository).should().save(saved.capture());
		StockHistory history = saved.getValue();
		assertThat(history.getProductId()).isEqualTo(1L);
		assertThat(history.getQuantityChange()).isEqualTo(3);
		assertThat(history.getStockQuantity()).isEqualTo(8);
		assertThat(history.getReason()).isEqualTo(StockChangeReason.ORDER_CANCELED);
		assertThat(history.getOrderId()).isEqualTo(77L);
		assertThat(history.getOperatorMemberId()).isNull();
	}

	@DisplayName("주문으로 돌아오는 재고는 재고 상한을 넘어도 늘어난다")
	@Test
	void increase_whenOverOperatorLimit_increasesQuantity() {
		// given
		Stock stock = createStock(StockRules.OPERATOR_LIMIT);
		given(stockRepository.findByProductIdWithPessimisticLock(1L)).willReturn(Optional.of(stock));

		// when
		increaseStockService.increase(1L, 5, StockChangeReason.ORDER_EXPIRED, 77L);

		// then
		assertThat(stock.getQuantity()).isEqualTo(StockRules.OPERATOR_LIMIT + 5);
	}

	private Stock createStock(int quantity) {
		return Stock.create(1L, quantity);
	}
}
