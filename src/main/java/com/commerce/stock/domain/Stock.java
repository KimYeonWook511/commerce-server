package com.commerce.stock.domain;

import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;
import com.commerce.common.jpa.BaseTimeEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tbl_stock", uniqueConstraints = {
	@UniqueConstraint(name = "uk_stock_product_id", columnNames = {"product_id"})
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class Stock extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Version
	@Column(nullable = false)
	private Long version;

	@Column(name = "product_id", nullable = false)
	private Long productId;

	@Column(nullable = false)
	private int quantity;

	private Stock(Long productId, int quantity) {
		this.productId = productId;
		this.quantity = quantity;
	}

	public static Stock create(Long productId, int quantity) {
		if (quantity < 0) {
			throw new IllegalArgumentException("재고 수량은 음수일 수 없습니다 quantity=" + quantity);
		}

		return new Stock(productId, quantity);
	}

	public void decrease(int quantity) {
		if (quantity <= 0) {
			throw new StockException(StockErrorCode.INVALID_DECREASE_QUANTITY);
		}

		// 재고 수량 확인이 잦아지면 메소드로 분리하기
		if (this.quantity < quantity) {
			throw new StockException(StockErrorCode.STOCK_NOT_ENOUGH);
		}

		this.quantity -= quantity;
	}

	public void increase(int quantity) {
		if (quantity <= 0) {
			throw new StockException(StockErrorCode.INVALID_INCREASE_QUANTITY);
		}

		this.quantity += quantity;
	}

	/** 운영자의 늘리기만 재고 상한을 따진다. 주문으로 돌아오는 재고는 {@link #increase}로 상한을 넘을 수 있다 */
	public void increaseByOperator(int quantity) {
		if ((long)this.quantity + quantity > StockRules.OPERATOR_LIMIT) {
			throw new StockException(StockErrorCode.STOCK_LIMIT_EXCEEDED);
		}

		increase(quantity);
	}

}
