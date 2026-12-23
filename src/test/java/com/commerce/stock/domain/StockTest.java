package com.commerce.stock.domain;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;

class StockTest {

	@DisplayName("재고는 수량 0으로 만들 수 있다")
	@Test
	void create_whenQuantityIsZero_createsStock() {
		// when
		Stock stock = Stock.create(1L, 0);

		// then
		assertThat(stock.getProductId()).isEqualTo(1L);
		assertThat(stock.getQuantity()).isZero();
	}

	@DisplayName("재고를 음수 수량으로 만들면 거부한다")
	@Test
	void create_whenQuantityIsNegative_throwsException() {
		// when & then
		assertThatThrownBy(() -> Stock.create(1L, -1))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("재고가 충분하면 차감된다")
	@Test
	void decrease_whenQuantityEnough_decreaseStock() {
		// given
		Stock stock = createStock(10);

		// when
		stock.decrease(3);

		// then
		assertThat(stock.getQuantity()).isEqualTo(7);
	}

	@DisplayName("재고가 부족하면 예외가 발생한다")
	@Test
	void decrease_whenOutOfStock_throwException() {
		// given
		Stock stock = createStock(2);

		// when & then
		assertThatThrownBy(() -> stock.decrease(3))
			.isInstanceOf(StockException.class)
			.satisfies(exception -> {
				StockException stockException = (StockException) exception;
				assertThat(stockException.getErrorCode()).isEqualTo(StockErrorCode.STOCK_NOT_ENOUGH);
			});
	}

	@DisplayName("차감 수량이 0 이하이면 예외가 발생한다")
	@Test
	void decrease_whenInvalidQuantity_throwException() {
		// given
		Stock stock = createStock(5);

		// when & then
		assertThatThrownBy(() -> stock.decrease(0))
			.isInstanceOf(StockException.class)
			.satisfies(exception -> {
				StockException stockException = (StockException) exception;
				assertThat(stockException.getErrorCode()).isEqualTo(StockErrorCode.INVALID_DECREASE_QUANTITY);
			});
	}

	@DisplayName("재고 증가 요청이 유효하면 수량이 늘어난다")
	@Test
	void increase_whenQuantityValid_increaseStock() {
		// given
		Stock stock = createStock(5);

		// when
		stock.increase(3);

		// then
		assertThat(stock.getQuantity()).isEqualTo(8);
	}

	@DisplayName("증가 수량이 0 이하이면 예외가 발생한다")
	@Test
	void increase_whenInvalidQuantity_throwException() {
		// given
		Stock stock = createStock(5);

		// when & then
		assertThatThrownBy(() -> stock.increase(0))
			.isInstanceOf(StockException.class)
			.satisfies(exception -> {
				StockException stockException = (StockException) exception;
				assertThat(stockException.getErrorCode()).isEqualTo(StockErrorCode.INVALID_INCREASE_QUANTITY);
			});
	}

	@DisplayName("운영자의 늘리기는 재고 수량을 재고 상한까지 늘릴 수 있다")
	@Test
	void increaseByOperator_whenReachesLimit_increaseStock() {
		// given
		Stock stock = createStock(999_995);

		// when
		stock.increaseByOperator(5);

		// then
		assertThat(stock.getQuantity()).isEqualTo(1_000_000);
	}

	@DisplayName("운영자의 늘리기가 재고 상한을 넘으면 거부하고 재고 수량은 그대로다")
	@ParameterizedTest(name = "재고 {0}에 {1}")
	@CsvSource({"999995, 6", "1000000, 1", "1000005, 1", "2147483647, 1"})
	void increaseByOperator_whenExceedsLimit_throwsAndKeepsQuantity(int current, int quantity) {
		// given
		Stock stock = createStock(current);

		// when & then
		assertThatThrownBy(() -> stock.increaseByOperator(quantity))
			.isInstanceOfSatisfying(StockException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(StockErrorCode.STOCK_LIMIT_EXCEEDED));
		assertThat(stock.getQuantity()).isEqualTo(current);
	}

	@DisplayName("운영자가 늘리는 수량이 0 이하이면 거부한다")
	@Test
	void increaseByOperator_whenInvalidQuantity_throwException() {
		// given
		Stock stock = createStock(5);

		// when & then
		assertThatThrownBy(() -> stock.increaseByOperator(0))
			.isInstanceOfSatisfying(StockException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(StockErrorCode.INVALID_INCREASE_QUANTITY));
	}

	@DisplayName("주문으로 돌아오는 재고는 재고 상한을 넘을 수 있다")
	@Test
	void increase_whenExceedsOperatorLimit_increaseStock() {
		// given
		Stock stock = createStock(1_000_000);

		// when
		stock.increase(5);

		// then
		assertThat(stock.getQuantity()).isEqualTo(1_000_005);
	}

	private Stock createStock(int quantity) {
		return Stock.create(1L, quantity);
	}
}
