package com.commerce.stock.domain;

import java.math.BigInteger;
import java.util.Objects;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.commerce.common.jpa.BaseTimeEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 재고 변경 하나의 기록. 만든 뒤 바뀌지 않는다. 같은 상품의 이력은 재고 행을 잠근 채 저장되므로 번호의 순서가
 * 처리된 차례다.
 */
@Entity
@Table(name = "tbl_stock_history", uniqueConstraints = {
	@UniqueConstraint(name = "uk_stock_history_operator_idempotency",
		columnNames = {"operator_member_id", "idempotency_key"})
}, indexes = {
	@Index(name = "idx_stock_history_product_id_id", columnList = "product_id,id")
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class StockHistory extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private Long productId;

	/** 늘면 양수, 줄면 음수 */
	@Column(nullable = false)
	private int quantityChange;

	/** 바뀐 뒤 재고 수량 */
	@Column(nullable = false)
	private int stockQuantity;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false)
	private StockChangeReason reason;

	@Column(length = StockRules.MEMO_MAX_LENGTH)
	private String memo;

	private Long operatorMemberId;

	@Column(length = StockRules.IDEMPOTENCY_KEY_MAX_LENGTH)
	private String idempotencyKey;

	private Long orderId;

	private StockHistory(Long productId, int quantityChange, int stockQuantity, StockChangeReason reason) {
		require(productId != null, "Stock history product id is required.");
		require(reason != null, "Stock history reason is required.");
		require(reason.allows(quantityChange), "Stock history quantity change does not match the reason.");
		require(stockQuantity >= 0, "Stock history stock quantity must not be negative.");

		this.productId = productId;
		this.quantityChange = quantityChange;
		this.stockQuantity = stockQuantity;
		this.reason = reason;
	}

	/** 운영자의 변경. 메모는 다듬어 담는다. 규칙을 어긴 값이면 {@link IllegalArgumentException}이다 */
	public static StockHistory byOperator(
		Long productId,
		int quantityChange,
		int stockQuantity,
		StockChangeReason reason,
		String memo,
		Long operatorMemberId,
		String idempotencyKey
	) {
		StockHistory history = new StockHistory(productId, quantityChange, stockQuantity, reason);
		String normalizedMemo = StockRules.normalizeMemo(memo);
		require(reason.isByOperator(), "Operator stock history requires an operator reason.");
		require(StockRules.isValidChangeQuantity(BigInteger.valueOf(quantityChange).abs()),
			"Operator stock change quantity is out of range.");
		require(StockRules.isValidMemo(normalizedMemo), "Stock history memo is too long.");
		require(operatorMemberId != null, "Operator member id is required.");
		require(StockRules.isValidIdempotencyKey(idempotencyKey), "Stock idempotency key must be 1 to 64 characters.");

		history.memo = normalizedMemo;
		history.operatorMemberId = operatorMemberId;
		history.idempotencyKey = idempotencyKey;
		return history;
	}

	/** 주문의 변경. 규칙을 어긴 값이면 {@link IllegalArgumentException}이다 */
	public static StockHistory byOrder(
		Long productId,
		int quantityChange,
		int stockQuantity,
		StockChangeReason reason,
		Long orderId
	) {
		StockHistory history = new StockHistory(productId, quantityChange, stockQuantity, reason);
		require(!reason.isByOperator(), "Order stock history requires an order reason.");
		require(orderId != null, "Order id is required.");

		history.orderId = orderId;
		return history;
	}

	/** 같은 재고 멱등 키로 다시 온 변경이 이 이력과 같은 내용인지. 늘리기인지 줄이기인지는 바뀐 수량의 부호로 가른다 */
	public boolean isSameChange(Long productId, int quantityChange, StockChangeReason reason, String memo) {
		return this.productId.equals(productId)
			&& this.quantityChange == quantityChange
			&& this.reason == reason
			&& Objects.equals(this.memo, StockRules.normalizeMemo(memo));
	}

	private static void require(boolean satisfied, String message) {
		if (!satisfied) {
			throw new IllegalArgumentException(message);
		}
	}
}
