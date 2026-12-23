package com.commerce.stock.domain;

import static com.commerce.stock.domain.StockChangeReason.ADJUSTMENT;
import static com.commerce.stock.domain.StockChangeReason.DISPOSAL;
import static com.commerce.stock.domain.StockChangeReason.INBOUND;
import static com.commerce.stock.domain.StockChangeReason.ORDER_CREATED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class StockHistoryTest {

	private static final Long PRODUCT_ID = 1L;
	private static final Long OPERATOR_ID = 10L;
	private static final Long ORDER_ID = 100L;
	private static final String KEY = "stock-key";

	// ── 운영자의 변경 ─────────────────────────────────────────────

	@DisplayName("운영자의 이력에는 회원 번호·재고 멱등 키·다듬은 메모가 있고 주문 번호가 없다")
	@Test
	void byOperator_whenValid_hasOperatorValuesOnly() {
		// when
		StockHistory history = StockHistory.byOperator(PRODUCT_ID, 10, 15, INBOUND, "  restock  ", OPERATOR_ID, KEY);

		// then
		assertThat(history.getProductId()).isEqualTo(PRODUCT_ID);
		assertThat(history.getQuantityChange()).isEqualTo(10);
		assertThat(history.getStockQuantity()).isEqualTo(15);
		assertThat(history.getReason()).isEqualTo(INBOUND);
		assertThat(history.getMemo()).isEqualTo("restock");
		assertThat(history.getOperatorMemberId()).isEqualTo(OPERATOR_ID);
		assertThat(history.getIdempotencyKey()).isEqualTo(KEY);
		assertThat(history.getOrderId()).isNull();
	}

	@DisplayName("운영자 사유와 맞는 부호의 변경 수량 1~10,000만 이력이 된다")
	@ParameterizedTest(name = "{0} {1}")
	@CsvSource({
		"INBOUND, 1", "INBOUND, 10000", "DISPOSAL, -1", "DISPOSAL, -10000",
		"ADJUSTMENT, 1", "ADJUSTMENT, 10000", "ADJUSTMENT, -1", "ADJUSTMENT, -10000"
	})
	void byOperator_whenQuantityMatchesReason_creates(StockChangeReason reason, int quantityChange) {
		assertThat(StockHistory.byOperator(PRODUCT_ID, quantityChange, 0, reason, null, OPERATOR_ID, KEY)
			.getQuantityChange()).isEqualTo(quantityChange);
	}

	@DisplayName("바뀐 수량이 0이거나 부호가 사유와 다르거나 10,000을 넘거나 주문 사유면 운영자의 이력을 거부한다")
	@ParameterizedTest(name = "{0} {1}")
	@CsvSource({
		"INBOUND, 0", "DISPOSAL, 0", "ADJUSTMENT, 0", "INBOUND, -1", "DISPOSAL, 1",
		"INBOUND, 10001", "DISPOSAL, -10001", "ADJUSTMENT, -2147483648",
		"ORDER_CREATED, -1", "ORDER_EXPIRED, 1", "ORDER_ABANDONED, 1", "ORDER_CANCELED, 1"
	})
	void byOperator_whenQuantityOrReasonInvalid_throws(StockChangeReason reason, int quantityChange) {
		assertThatThrownBy(() ->
			StockHistory.byOperator(PRODUCT_ID, quantityChange, 5, reason, null, OPERATOR_ID, KEY))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@DisplayName("상품 번호·사유·회원 번호·재고 멱등 키가 빠지거나 재고 멱등 키나 메모가 길면 운영자의 이력을 거부한다")
	@Test
	void byOperator_whenValueMissingOrTooLong_throws() {
		assertRejected(() -> StockHistory.byOperator(null, 1, 1, INBOUND, null, OPERATOR_ID, KEY));
		assertRejected(() -> StockHistory.byOperator(PRODUCT_ID, 1, 1, null, null, OPERATOR_ID, KEY));
		assertRejected(() -> StockHistory.byOperator(PRODUCT_ID, 1, 1, INBOUND, null, null, KEY));
		assertRejected(() -> StockHistory.byOperator(PRODUCT_ID, 1, 1, INBOUND, null, OPERATOR_ID, null));
		assertRejected(() -> StockHistory.byOperator(PRODUCT_ID, 1, 1, INBOUND, null, OPERATOR_ID, ""));
		assertRejected(() -> StockHistory.byOperator(PRODUCT_ID, 1, 1, INBOUND, null, OPERATOR_ID, "k".repeat(65)));
		assertRejected(() -> StockHistory.byOperator(PRODUCT_ID, 1, 1, INBOUND, "m".repeat(101), OPERATOR_ID, KEY));
	}

	// ── 주문의 변경 ─────────────────────────────────────────────

	@DisplayName("주문의 이력에는 주문 번호가 있고 메모·회원 번호·재고 멱등 키가 없다")
	@Test
	void byOrder_whenValid_hasOrderIdOnly() {
		// when
		StockHistory history = StockHistory.byOrder(PRODUCT_ID, -2, 8, ORDER_CREATED, ORDER_ID);

		// then
		assertThat(history.getProductId()).isEqualTo(PRODUCT_ID);
		assertThat(history.getQuantityChange()).isEqualTo(-2);
		assertThat(history.getStockQuantity()).isEqualTo(8);
		assertThat(history.getReason()).isEqualTo(ORDER_CREATED);
		assertThat(history.getOrderId()).isEqualTo(ORDER_ID);
		assertThat(history.getMemo()).isNull();
		assertThat(history.getOperatorMemberId()).isNull();
		assertThat(history.getIdempotencyKey()).isNull();
	}

	@DisplayName("주문 만료·기존 주문 포기·주문 취소로 돌아오는 수량은 운영자의 변경 수량 상한을 따지지 않는다")
	@ParameterizedTest
	@EnumSource(value = StockChangeReason.class, names = {"ORDER_EXPIRED", "ORDER_ABANDONED", "ORDER_CANCELED"})
	void byOrder_whenRestoringOverOperatorMaximum_creates(StockChangeReason reason) {
		assertThat(StockHistory.byOrder(PRODUCT_ID, 10_001, 10_001, reason, ORDER_ID).getReason()).isEqualTo(reason);
	}

	@DisplayName("바뀐 수량이 0이거나 부호가 사유와 다르거나 운영자 사유면 주문의 이력을 거부한다")
	@ParameterizedTest(name = "{0} {1}")
	@CsvSource({
		"ORDER_CREATED, 0", "ORDER_EXPIRED, 0", "ORDER_CREATED, 1", "ORDER_EXPIRED, -1", "ORDER_ABANDONED, -1",
		"ORDER_CANCELED, -1", "INBOUND, 1", "DISPOSAL, -1", "ADJUSTMENT, 1", "ADJUSTMENT, -1"
	})
	void byOrder_whenQuantityOrReasonInvalid_throws(StockChangeReason reason, int quantityChange) {
		assertRejected(() -> StockHistory.byOrder(PRODUCT_ID, quantityChange, 5, reason, ORDER_ID));
	}

	@DisplayName("주문 번호가 없으면 주문의 이력을 거부한다")
	@Test
	void byOrder_whenOrderIdMissing_throws() {
		assertRejected(() -> StockHistory.byOrder(PRODUCT_ID, -1, 5, ORDER_CREATED, null));
	}

	@DisplayName("바뀐 뒤 재고 수량은 0은 되고 음수는 거부한다")
	@Test
	void create_whenStockQuantityNegative_throws() {
		assertThat(StockHistory.byOperator(PRODUCT_ID, -1, 0, DISPOSAL, null, OPERATOR_ID, KEY).getStockQuantity())
			.isZero();
		assertThat(StockHistory.byOrder(PRODUCT_ID, -1, 0, ORDER_CREATED, ORDER_ID).getStockQuantity()).isZero();
		assertRejected(() -> StockHistory.byOperator(PRODUCT_ID, -1, -1, DISPOSAL, null, OPERATOR_ID, KEY));
		assertRejected(() -> StockHistory.byOrder(PRODUCT_ID, -1, -1, ORDER_CREATED, ORDER_ID));
	}

	// ── 같은 내용인지 ─────────────────────────────────────────────

	@DisplayName("상품·바뀐 수량·사유가 같고 메모가 앞뒤 공백만 다르면 같은 내용이다")
	@ParameterizedTest(name = "\"{0}\"")
	@ValueSource(strings = {"memo", " memo", "memo  "})
	void isSameChange_whenOnlySurroundingSpacesDiffer_returnsTrue(String memo) {
		assertThat(adjustment("memo").isSameChange(PRODUCT_ID, 10, ADJUSTMENT, memo)).isTrue();
	}

	@DisplayName("메모가 없는 것과 공백뿐인 것은 같은 내용이다")
	@Test
	void isSameChange_whenMemoAbsent_returnsTrue() {
		assertThat(adjustment(null).isSameChange(PRODUCT_ID, 10, ADJUSTMENT, null)).isTrue();
		assertThat(adjustment(null).isSameChange(PRODUCT_ID, 10, ADJUSTMENT, "  ")).isTrue();
	}

	@DisplayName("상품·방향·사유·변경 수량·메모 가운데 하나만 달라도 다른 내용이다")
	@Test
	void isSameChange_whenAnyValueDiffers_returnsFalse() {
		StockHistory history = adjustment("memo");

		assertThat(history.isSameChange(2L, 10, ADJUSTMENT, "memo")).isFalse();
		assertThat(history.isSameChange(null, 10, ADJUSTMENT, "memo")).isFalse();
		assertThat(history.isSameChange(PRODUCT_ID, -10, ADJUSTMENT, "memo")).isFalse();
		assertThat(history.isSameChange(PRODUCT_ID, 10, INBOUND, "memo")).isFalse();
		assertThat(history.isSameChange(PRODUCT_ID, 11, ADJUSTMENT, "memo")).isFalse();
		assertThat(history.isSameChange(PRODUCT_ID, 10, ADJUSTMENT, "Memo")).isFalse();
		assertThat(history.isSameChange(PRODUCT_ID, 10, ADJUSTMENT, "memo\n")).isFalse();
		assertThat(history.isSameChange(PRODUCT_ID, 10, ADJUSTMENT, null)).isFalse();
	}

	private static StockHistory adjustment(String memo) {
		return StockHistory.byOperator(PRODUCT_ID, 10, 10, ADJUSTMENT, memo, OPERATOR_ID, KEY);
	}

	private static void assertRejected(ThrowingCallable creation) {
		assertThatThrownBy(creation).isInstanceOf(IllegalArgumentException.class);
	}
}
