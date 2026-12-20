package com.commerce.order.domain;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;

class OrderTest {

	private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 5, 6, 9, 0);

	private static final OrderPaymentDeadline DEADLINE = new OrderPaymentDeadline(Duration.ofMinutes(60));

	private static final LocalDateTime EXPIRES_AT = CREATED_AT.plusMinutes(60);

	/** 1,000만 원짜리 상품 세 종류를 99개씩. 합계가 int 상한을 넘는다 */
	private static final List<OrderLine> LARGE_LINES = List.of(
		line(10L, 99, 10_000_000), line(11L, 99, 10_000_000), line(12L, 99, 10_000_000));

	private static final long LARGE_TOTAL = 2_970_000_000L;

	@DisplayName("관문으로 만든 주문은 결제 전이고, 실린 순서대로 품목을 두며 주문 금액이 단가 곱하기 수량의 합이다")
	@Test
	void create_whenValidLines_createsInitOrderWithItemsInGivenOrder() {
		// when
		Order order = Order.create(1L, "key-1", OrderSource.CART,
			List.of(line(20L, 2, 1500), line(10L, 1, 2000)), 5000);

		// then
		assertThat(order.getMemberId()).isEqualTo(1L);
		assertThat(order.getIdempotencyKey()).isEqualTo("key-1");
		assertThat(order.getOrderSource()).isEqualTo(OrderSource.CART);
		assertThat(order.getStatus()).isEqualTo(OrderStatus.INIT);
		assertThat(order.getTotalPrice()).isEqualTo(5000);
		assertThat(order.getOrderItems())
			.extracting(OrderItem::getProductId, OrderItem::getQuantity, OrderItem::getUnitPrice)
			.containsExactly(tuple(20L, 2, 1500), tuple(10L, 1, 2000));
		assertThat(order.getOrderItems()).allSatisfy(item -> assertThat(item.getOrder()).isSameAs(order));
	}

	@DisplayName("관문으로 만든 주문은 진행 중 자리에 회원 번호를 쥔다")
	@Test
	void create_whenCreated_holdsInProgressSlotForMember() {
		Order order = directOrder(7L, line(10L, 1, 1000));

		assertThat(order.getInProgressMemberId()).isEqualTo(7L);
	}

	@DisplayName("수량 1과 99는 받는다")
	@Test
	void create_whenQuantityAtBounds_accepts() {
		Order order = directOrder(1L, line(10L, 1, 1000), line(11L, 99, 1000));

		assertThat(order.getTotalPrice()).isEqualTo(100_000);
	}

	@DisplayName("품목이 없거나 같은 상품이 두 줄이거나 단가·수량이 범위 밖이면 요청 검사가 걸렀어야 하는 결함으로 거부한다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("brokenLines")
	void create_whenLinesBreakInvariant_throwsIllegalArgument(String description, List<OrderLine> lines) {
		assertThatThrownBy(() -> Order.create(1L, "key-1", OrderSource.DIRECT, lines, OrderFixture.totalOf(lines)))
			.isInstanceOf(IllegalArgumentException.class);
	}

	static Stream<Arguments> brokenLines() {
		return Stream.of(
			Arguments.of("품목 없음", List.of()),
			Arguments.of("같은 상품 두 줄", List.of(line(10L, 1, 1000), line(10L, 2, 1000))),
			Arguments.of("단가 0", List.of(line(10L, 1, 0))),
			Arguments.of("수량 0", List.of(line(10L, 0, 1000))),
			Arguments.of("수량 100", List.of(line(10L, 100, 1000)))
		);
	}

	@DisplayName("합계가 int 상한과 같으면 주문을 만든다")
	@Test
	void create_whenTotalEqualsIntMax_creates() {
		Order order = directOrder(1L, line(10L, 1, Integer.MAX_VALUE - 1), line(11L, 1, 1));

		assertThat(order.getTotalPrice()).isEqualTo(Integer.MAX_VALUE);
	}

	@DisplayName("합계가 int 상한을 넘어도 본 금액과 같으면 주문을 만들고 그 합계가 주문 금액이다")
	@Test
	void create_whenTotalExceedsIntAndMatchesExpected_createsWithThatTotal() {
		Order order = Order.create(1L, "key-1", OrderSource.DIRECT, LARGE_LINES, LARGE_TOTAL);

		assertThat(order.getStatus()).isEqualTo(OrderStatus.INIT);
		assertThat(order.getTotalPrice()).isEqualTo(2_970_000_000L);
	}

	@DisplayName("단가 곱하기 수량 하나가 int 상한을 넘어도 잘리지 않은 값이 주문 금액이다")
	@Test
	void create_whenSingleLineExceedsInt_keepsFullAmount() {
		Order order = Order.create(1L, "key-1", OrderSource.DIRECT,
			List.of(line(10L, 99, 22_000_000)), 2_178_000_000L);

		assertThat(order.getTotalPrice()).isEqualTo(2_178_000_000L);
	}

	@DisplayName("합계가 int 상한을 넘는 주문에서 본 금액이 다르면 정확히 2의 32제곱 차이여도 금액이 바뀌었다는 거부를 한다")
	@ParameterizedTest(name = "본 금액 {0}")
	@ValueSource(longs = {2_969_999_999L, 2_970_000_001L, 2_970_000_000L + (1L << 32), 2_970_000_000L - (1L << 32)})
	void create_whenLargeTotalDiffersFromExpected_throwsAmountChanged(long expectedAmount) {
		assertThatThrownBy(() -> Order.create(1L, "key-1", OrderSource.DIRECT, LARGE_LINES, expectedAmount))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException)ex).getErrorCode())
				.isEqualTo(OrderErrorCode.ORDER_AMOUNT_CHANGED));
	}

	@DisplayName("합계가 본 금액보다 크거나 작으면 금액이 바뀌었다는 거부를 한다")
	@ParameterizedTest(name = "본 금액 {0}")
	@ValueSource(longs = {2999, 3001, 3_000_000_000L})
	void create_whenTotalDiffersFromExpectedAmount_throwsAmountChanged(long expectedAmount) {
		assertThatThrownBy(() -> Order.create(1L, "key-1", OrderSource.DIRECT,
			List.of(line(10L, 2, 1500)), expectedAmount))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException)ex).getErrorCode())
				.isEqualTo(OrderErrorCode.ORDER_AMOUNT_CHANGED));
	}

	@DisplayName("상품별 수량·본 금액·주문 경로가 모두 같으면 품목 순서가 달라도 같은 주문 생성으로 본다")
	@Test
	void matchesCreateRequest_whenSameContentInDifferentOrder_isTrue() {
		Order order = Order.create(1L, "key-1", OrderSource.CART,
			List.of(line(10L, 2, 1000), line(11L, 1, 3000)), 5000);

		assertThat(order.matchesCreateRequest(Map.of(11L, 1, 10L, 2), 5000, OrderSource.CART)).isTrue();
	}

	@DisplayName("상품·수량·본 금액·주문 경로 가운데 하나라도 다르면 같은 주문 생성이 아니다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("differentCreateRequests")
	void matchesCreateRequest_whenAnyDiffers_isFalse(
		String description, Map<Long, Integer> quantities, long expectedAmount, OrderSource orderSource) {
		Order order = Order.create(1L, "key-1", OrderSource.CART,
			List.of(line(10L, 2, 1000), line(11L, 1, 3000)), 5000);

		assertThat(order.matchesCreateRequest(quantities, expectedAmount, orderSource)).isFalse();
	}

	static Stream<Arguments> differentCreateRequests() {
		return Stream.of(
			Arguments.of("다른 상품", Map.of(10L, 2, 12L, 1), 5000L, OrderSource.CART),
			Arguments.of("상품 하나 빠짐", Map.of(10L, 2), 5000L, OrderSource.CART),
			Arguments.of("다른 수량", Map.of(10L, 3, 11L, 1), 5000L, OrderSource.CART),
			Arguments.of("다른 본 금액", Map.of(10L, 2, 11L, 1), 5001L, OrderSource.CART),
			Arguments.of("다른 주문 경로", Map.of(10L, 2, 11L, 1), 5000L, OrderSource.DIRECT)
		);
	}

	@DisplayName("합계가 int 상한을 넘는 주문도 같은 내용이면 같은 주문 생성이고, 본 금액이 2의 32제곱만큼 다르면 아니다")
	@Test
	void matchesCreateRequest_whenTotalExceedsInt_comparesFullAmount() {
		Order order = Order.create(1L, "key-1", OrderSource.CART, LARGE_LINES, LARGE_TOTAL);
		Map<Long, Integer> quantities = Map.of(10L, 99, 11L, 99, 12L, 99);

		assertThat(order.matchesCreateRequest(quantities, LARGE_TOTAL, OrderSource.CART)).isTrue();
		assertThat(order.matchesCreateRequest(quantities, LARGE_TOTAL + (1L << 32), OrderSource.CART)).isFalse();
		assertThat(order.matchesCreateRequest(quantities, LARGE_TOTAL - (1L << 32), OrderSource.CART)).isFalse();
	}

	@DisplayName("장바구니에서 시작한 주문만 결제가 완료되면 장바구니에서 뺄 주문이다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(OrderSource.class)
	void removesFromCartOnPayment_answersByOrderSource(OrderSource orderSource) {
		Order order = Order.create(1L, "key-1", orderSource, List.of(line(10L, 2, 1500)), 3000);

		assertThat(order.removesFromCartOnPayment()).isEqualTo(orderSource == OrderSource.CART);
	}

	@DisplayName("결제 완료가 되면 진행 중 자리를 비운다")
	@Test
	void completePayment_whenInit_releasesInProgressSlot() {
		Order order = order();

		order.completePayment();

		assertThat(order.getInProgressMemberId()).isNull();
	}

	@DisplayName("결제 전에 취소되면 진행 중 자리를 비운다")
	@Test
	void cancelBeforePayment_whenInit_releasesInProgressSlot() {
		Order order = order();

		order.cancelBeforePayment();

		assertThat(order.getInProgressMemberId()).isNull();
	}

	@DisplayName("결제 전 주문은 만료 시점 1초 전까지 진행 중이고 만료 시점부터는 진행 중이 아니다")
	@Test
	void isInProgress_aroundExpiry_isTrueBeforeAndFalseAt() {
		Order order = createdOrder();

		assertThat(order.isInProgress(EXPIRES_AT.minusSeconds(1), DEADLINE, false)).isTrue();
		assertThat(order.isInProgress(EXPIRES_AT, DEADLINE, false)).isFalse();
	}

	@DisplayName("만료 시점이 지나도 확인 중인 결제 시도가 있으면 진행 중이다")
	@Test
	void isInProgress_whenAfterExpiryWithPendingPayment_isTrue() {
		Order order = createdOrder();

		assertThat(order.isInProgress(EXPIRES_AT.plusSeconds(1), DEADLINE, true)).isTrue();
	}

	@DisplayName("결제 완료이거나 취소인 주문은 진행 중이 아니다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = OrderStatus.class, names = {"PAID", "CANCELED"})
	void isInProgress_whenLeftInit_isFalse(OrderStatus status) {
		Order order = createdOrder();
		setStatus(order, status);

		assertThat(order.isInProgress(CREATED_AT, DEADLINE, true)).isFalse();
	}

	@DisplayName("확인 중인 결제 시도가 없는 결제 전 주문은 포기할 수 있다고 답하고, 판정만으로는 바뀌지 않는다")
	@Test
	void decideAbandon_whenInitWithoutPendingPayment_isAbandon() {
		Order order = createdOrder();

		assertThat(order.decideAbandon(false)).isEqualTo(Order.AbandonDecision.ABANDON);
		assertThat(order.getStatus()).isEqualTo(OrderStatus.INIT);
		assertThat(order.getInProgressMemberId()).isNotNull();
	}

	@DisplayName("이미 취소인 주문은 확인 중인 결제 시도가 있다고 해도 이미 취소라고 답한다")
	@ParameterizedTest(name = "확인 중인 결제 시도 {0}")
	@ValueSource(booleans = {false, true})
	void decideAbandon_whenCanceled_isAlreadyCanceled(boolean hasPendingPayment) {
		Order order = createdOrder();
		order.cancelBeforePayment();

		assertThat(order.decideAbandon(hasPendingPayment)).isEqualTo(Order.AbandonDecision.ALREADY_CANCELED);
		assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELED);
	}

	@DisplayName("결제 완료나 그 뒤 상태의 주문은 이미 결제됐다는 거부다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = OrderStatus.class, names = {"PAID", "RECEIVED", "COMPLETED"})
	void decideAbandon_whenPaid_throwsAlreadyPaid(OrderStatus status) {
		Order order = createdOrder();
		setStatus(order, status);

		assertThatThrownBy(() -> order.decideAbandon(true))
			.isInstanceOf(OrderException.class)
			.extracting(ex -> ((OrderException)ex).getErrorCode())
			.isEqualTo(OrderErrorCode.ABANDON_ORDER_ALREADY_PAID);
		assertThat(order.getStatus()).isEqualTo(status);
	}

	@DisplayName("확인 중인 결제 시도가 있는 결제 전 주문은 결제 결과 확인 중이라는 거부다")
	@Test
	void decideAbandon_whenPendingPayment_throwsResultPending() {
		Order order = createdOrder();

		assertThatThrownBy(() -> order.decideAbandon(true))
			.isInstanceOf(OrderException.class)
			.extracting(ex -> ((OrderException)ex).getErrorCode())
			.isEqualTo(OrderErrorCode.ABANDON_PAYMENT_RESULT_PENDING);
		assertThat(order.getStatus()).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("주문이 초기 상태면 취소된다")
	@Test
	void cancelBeforePayment_whenInitStatus_changeToCanceled() {
		// given
		Order order = order();

		// when
		order.cancelBeforePayment();

		// then
		assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELED);
	}

	@DisplayName("결제 완료 주문은 이 관문으로 취소되지 않는다 — 잔여수량을 보는 관문이 따로 받는다")
	@Test
	void cancelBeforePayment_whenPaidStatus_throwException() {
		// given
		Order order = order();
		setStatus(order, OrderStatus.PAID);

		// when & then
		assertThatThrownBy(order::cancelBeforePayment)
			.isInstanceOf(OrderException.class)
			.satisfies(exception -> {
				OrderException orderException = (OrderException) exception;
				assertThat(orderException.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_CANCEL_NOT_ALLOWED);
			});
		assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
	}

	@DisplayName("주문이 이미 취소된 상태면 취소에 실패한다")
	@Test
	void cancelBeforePayment_whenAlreadyCanceled_throwException() {
		// given
		Order order = order();
		setStatus(order, OrderStatus.CANCELED);

		// when & then
		assertThatThrownBy(order::cancelBeforePayment)
			.isInstanceOf(OrderException.class)
			.satisfies(exception -> {
				OrderException orderException = (OrderException) exception;
				assertThat(orderException.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_CANCEL_NOT_ALLOWED);
			});
	}

	@DisplayName("초기 상태가 아니면 취소에 실패한다")
	@Test
	void cancelBeforePayment_whenStatusNotInit_throwException() {
		// given
		Order order = order();
		setStatus(order, OrderStatus.RECEIVED);

		// when & then
		assertThatThrownBy(order::cancelBeforePayment)
			.isInstanceOf(OrderException.class)
			.satisfies(exception -> {
				OrderException orderException = (OrderException) exception;
				assertThat(orderException.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_CANCEL_NOT_ALLOWED);
			});
	}

	@DisplayName("주문이 초기 상태면 결제 완료로 변경된다")
	@Test
	void completePayment_whenInitStatus_changeToPaid() {
		// given
		Order order = order();

		// when
		order.completePayment();

		// then
		assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
	}

	@DisplayName("주문이 이미 PAID이면 결제 완료 처리 시 ORDER_ALREADY_PAID를 던진다")
	@Test
	void completePayment_whenStatusPaid_throwOrderAlreadyPaid() {
		// given
		Order order = order();
		setStatus(order, OrderStatus.PAID);

		// when & then
		assertThatThrownBy(order::completePayment)
			.isInstanceOf(OrderException.class)
			.satisfies(exception -> {
				OrderException orderException = (OrderException) exception;
				assertThat(orderException.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_ALREADY_PAID);
			});
	}

	@DisplayName("주문이 CANCELED이면 결제 완료 처리 시 ORDER_CANCELED_FOR_PAYMENT를 던진다")
	@Test
	void completePayment_whenStatusCanceled_throwOrderCanceledForPayment() {
		// given
		Order order = order();
		setStatus(order, OrderStatus.CANCELED);

		// when & then
		assertThatThrownBy(order::completePayment)
			.isInstanceOf(OrderException.class)
			.satisfies(exception -> {
				OrderException orderException = (OrderException) exception;
				assertThat(orderException.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_CANCELED_FOR_PAYMENT);
			});
	}

	@DisplayName("주문이 그 외 비-INIT 상태이면 결제 완료 처리 시 ORDER_INVALID_STATE_FOR_PAYMENT를 던진다")
	@Test
	void completePayment_whenStatusOtherNonInit_throwOrderInvalidStateForPayment() {
		// given
		Order order = order();
		setStatus(order, OrderStatus.RECEIVED);

		// when & then
		assertThatThrownBy(order::completePayment)
			.isInstanceOf(OrderException.class)
			.satisfies(exception -> {
				OrderException orderException = (OrderException) exception;
				assertThat(orderException.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_INVALID_STATE_FOR_PAYMENT);
			});
	}

	@DisplayName("결제완료 주문은 취소 가능 판정을 통과한다")
	@Test
	void checkCancellable_whenPaidStatus_doNothing() {
		// given
		Order order = order();
		setStatus(order, OrderStatus.PAID);

		// when
		order.checkCancellable();

		// then
		assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
	}

	@DisplayName("결제 전 주문은 취소 가능 판정에서 거부된다")
	@Test
	void checkCancellable_whenInitStatus_throwException() {
		// given
		Order order = order();

		// when & then
		assertThatThrownBy(order::checkCancellable)
			.isInstanceOf(OrderException.class)
			.satisfies(exception -> {
				OrderException orderException = (OrderException) exception;
				assertThat(orderException.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_CANCELLABLE);
			});
	}

	@DisplayName("취소로 종착한 주문은 취소 가능 판정에서 거부된다")
	@Test
	void checkCancellable_whenCanceledStatus_throwException() {
		// given
		Order order = order();
		setStatus(order, OrderStatus.CANCELED);

		// when & then
		assertThatThrownBy(order::checkCancellable)
			.isInstanceOf(OrderException.class)
			.satisfies(exception -> {
				OrderException orderException = (OrderException) exception;
				assertThat(orderException.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_CANCELLABLE);
			});
	}

	@DisplayName("결제 전 주문은 만료 시점 1초 전까지 결제할 수 있다")
	@Test
	void isUnpayable_whenOneSecondBeforeExpiry_isFalse() {
		Order order = createdOrder();

		assertThat(order.isUnpayable(EXPIRES_AT.minusSeconds(1), DEADLINE, false)).isFalse();
	}

	@DisplayName("결제 전 주문은 만료 시점과 같은 시각에 이미 결제할 수 없다")
	@Test
	void isUnpayable_whenAtExpiry_isTrue() {
		Order order = createdOrder();

		assertThat(order.isUnpayable(EXPIRES_AT, DEADLINE, false)).isTrue();
	}

	@DisplayName("결제 전 주문은 만료 시점이 지나면 결제할 수 없다")
	@Test
	void isUnpayable_whenAfterExpiry_isTrue() {
		Order order = createdOrder();

		assertThat(order.isUnpayable(EXPIRES_AT.plusSeconds(1), DEADLINE, false)).isTrue();
	}

	@DisplayName("만료 시점이 지나도 결과를 확인 중인 시도가 있으면 결제할 수 없는 주문이 아니다")
	@Test
	void isUnpayable_whenAfterExpiryWithPendingPayment_isFalse() {
		Order order = createdOrder();

		assertThat(order.isUnpayable(EXPIRES_AT.plusSeconds(1), DEADLINE, true)).isFalse();
	}

	@DisplayName("취소된 주문은 만료 시점 전이어도 결제할 수 없다")
	@Test
	void isUnpayable_whenCanceled_isTrue() {
		Order order = createdOrder();
		setStatus(order, OrderStatus.CANCELED);

		assertThat(order.isUnpayable(CREATED_AT, DEADLINE, false)).isTrue();
	}

	@DisplayName("결제완료 주문은 만료 시점이 지나도 결제할 수 없는 주문이 아니다")
	@Test
	void isUnpayable_whenPaidAfterExpiry_isFalse() {
		Order order = createdOrder();
		setStatus(order, OrderStatus.PAID);

		assertThat(order.isUnpayable(EXPIRES_AT.plusSeconds(1), DEADLINE, false)).isFalse();
	}

	private Order order() {
		return directOrder(1L, line(10L, 2, 1500));
	}

	private Order createdOrder() {
		Order order = order();
		ReflectionTestUtils.setField(order, "createdAt", CREATED_AT);
		return order;
	}

	private void setStatus(Order order, OrderStatus status) {
		ReflectionTestUtils.setField(order, "status", status);
	}
}
