package com.commerce.order.application.service;

import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.port.PendingPaymentReader;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderItem;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.application.service.CheckStockService;
import com.commerce.stock.application.service.DecreaseStockService;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;

@ExtendWith(MockitoExtension.class)
class CreateOrderServiceTest {

	private static final Long MEMBER_ID = 1L;
	private static final String KEY = "idem-key";
	private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 18, 12, 0);
	private static final Duration PAYMENT_WINDOW = Duration.ofMinutes(60);
	private static final long LARGE_TOTAL = 2_970_000_000L;

	@Mock
	private ProductRepository productRepository;

	@Mock
	private OrderRepository orderRepository;

	@Mock
	private CheckStockService checkStockService;

	@Mock
	private DecreaseStockService decreaseStockService;

	@Mock
	private PendingPaymentReader pendingPaymentReader;

	@Mock
	private ExpireOrderService expireOrderService;

	@Spy
	private OrderPaymentDeadline orderPaymentDeadline = new OrderPaymentDeadline(PAYMENT_WINDOW);

	@InjectMocks
	private CreateOrderService createOrderService;

	@DisplayName("실린 순서대로 품목을 둔 결제 전 주문을 저장하고, 그 뒤에 상품 번호 순으로 재고를 줄인다")
	@Test
	void execute_whenValid_savesOrderThenDecreasesStockInProductIdOrder() {
		// given
		givenProducts(product(11L, 2000, ProductStatus.ON_SALE), product(10L, 1000, ProductStatus.ON_SALE));
		givenSaveAssignsId(100L);
		OrderCreateCommand command = command(4000, OrderSource.CART, item(11L, 1), item(10L, 2));

		// when
		OrderCreateResult result = createOrderService.execute(command, NOW);

		// then
		assertThat(result.getOrderId()).isEqualTo(100L);
		assertThat(result.getTotalPrice()).isEqualTo(4000);
		assertThat(result.getStatus()).isEqualTo(OrderStatus.INIT);
		ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
		InOrder inOrder = inOrder(orderRepository, decreaseStockService);
		inOrder.verify(orderRepository).save(saved.capture());
		inOrder.verify(decreaseStockService).decrease(10L, 2, 100L);
		inOrder.verify(decreaseStockService).decrease(11L, 1, 100L);
		assertThat(saved.getValue().getOrderSource()).isEqualTo(OrderSource.CART);
		assertThat(saved.getValue().getIdempotencyKey()).isEqualTo(KEY);
		assertThat(saved.getValue().getOrderItems())
			.extracting(OrderItem::getProductId, OrderItem::getQuantity, OrderItem::getUnitPrice)
			.containsExactly(tuple(11L, 1, 2000), tuple(10L, 2, 1000));
	}

	@DisplayName("주문에 묶인 키로 같은 내용이 다시 오면 상품과 재고를 보지 않고 그 주문을 지금 상태로 돌려준다")
	@Test
	void execute_whenKeyBoundAndSameContent_returnsBoundOrder() {
		// given
		Order bound = boundOrder();
		bound.completePayment();
		given(orderRepository.findByMemberIdAndIdempotencyKey(MEMBER_ID, KEY)).willReturn(Optional.of(bound));

		// when
		OrderCreateResult result = createOrderService.execute(command(2000, OrderSource.DIRECT, item(10L, 2)), NOW);

		// then
		assertThat(result.getOrderId()).isEqualTo(77L);
		assertThat(result.getStatus()).isEqualTo(OrderStatus.PAID);
		then(productRepository).shouldHaveNoInteractions();
		then(checkStockService).shouldHaveNoInteractions();
		then(decreaseStockService).shouldHaveNoInteractions();
		then(orderRepository).should(never()).save(any());
	}

	@DisplayName("주문에 묶인 키로 다른 내용이 오면 멱등 키 충돌로 거부하고 아무것도 저장하지 않는다")
	@Test
	void execute_whenKeyBoundAndDifferentContent_throwsKeyConflict() {
		// given
		given(orderRepository.findByMemberIdAndIdempotencyKey(MEMBER_ID, KEY)).willReturn(Optional.of(boundOrder()));

		// when & then
		assertRejected(command(2000, OrderSource.CART, item(10L, 2)), OrderErrorCode.ORDER_IDEMPOTENCY_KEY_CONFLICT);
		then(productRepository).shouldHaveNoInteractions();
	}

	@DisplayName("합계가 int 상한을 넘어도 본 금액과 같으면 주문을 저장하고 그 합계를 주문 금액으로 돌려준다")
	@Test
	void execute_whenTotalExceedsIntAndMatchesExpected_createsLargeOrder() {
		// given
		givenLargeProducts();
		givenSaveAssignsId(100L);

		// when
		OrderCreateResult result = createOrderService.execute(largeCommand(LARGE_TOTAL), NOW);

		// then
		assertThat(result.getTotalPrice()).isEqualTo(2_970_000_000L);
		assertThat(result.getStatus()).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("합계가 int 상한을 넘는 주문에서 본 금액이 합계보다 정확히 2의 32제곱 크면 금액 변경으로 거부한다")
	@Test
	void execute_whenExpectedDiffersFromLargeTotalByTwoToThe32_throwsAmountChanged() {
		givenLargeProducts();

		assertRejected(largeCommand(LARGE_TOTAL + (1L << 32)), OrderErrorCode.ORDER_AMOUNT_CHANGED);
	}

	@DisplayName("합계가 int 상한을 넘는 주문에 묶인 키로 같은 내용이 다시 오면 같은 주문 금액으로 그 주문을 돌려준다")
	@Test
	void execute_whenKeyBoundToLargeOrderAndSameContent_returnsSameTotal() {
		// given
		given(orderRepository.findByMemberIdAndIdempotencyKey(MEMBER_ID, KEY)).willReturn(Optional.of(largeBoundOrder()));

		// when
		OrderCreateResult result = createOrderService.execute(largeCommand(LARGE_TOTAL), NOW);

		// then
		assertThat(result.getOrderId()).isEqualTo(78L);
		assertThat(result.getTotalPrice()).isEqualTo(2_970_000_000L);
		then(orderRepository).should(never()).save(any());
	}

	@DisplayName("합계가 int 상한을 넘는 주문에 묶인 키에 2의 32제곱만큼 다른 본 금액이 오면 멱등 키 충돌로 거부한다")
	@Test
	void execute_whenKeyBoundToLargeOrderAndExpectedDiffersByTwoToThe32_throwsKeyConflict() {
		given(orderRepository.findByMemberIdAndIdempotencyKey(MEMBER_ID, KEY)).willReturn(Optional.of(largeBoundOrder()));

		assertRejected(largeCommand(LARGE_TOTAL + (1L << 32)), OrderErrorCode.ORDER_IDEMPOTENCY_KEY_CONFLICT);
		assertRejected(largeCommand(LARGE_TOTAL - (1L << 32)), OrderErrorCode.ORDER_IDEMPOTENCY_KEY_CONFLICT);
	}

	@DisplayName("없는 상품이 있으면 살 수 없는 상품으로 거부한다")
	@Test
	void execute_whenProductMissing_throwsNotOrderable() {
		givenProducts(product(10L, 1000, ProductStatus.ON_SALE));

		assertRejected(command(2000, OrderSource.DIRECT, item(10L, 1), item(99L, 1)),
			OrderErrorCode.ORDER_PRODUCT_NOT_ORDERABLE);
	}

	@DisplayName("판매 중지이거나 삭제된 상품이 있으면, 다른 상품이 품절이어도 살 수 없는 상품으로 거부한다")
	@Test
	void execute_whenStoppedOrDeletedProduct_throwsNotOrderableBeforeStock() {
		Product deleted = product(12L, 1000, ProductStatus.ON_SALE);
		deleted.softDelete();
		givenProducts(product(10L, 1000, ProductStatus.SOLD_OUT), product(11L, 1000, ProductStatus.STOPPED), deleted);

		assertRejected(command(3000, OrderSource.DIRECT, item(10L, 1), item(11L, 1), item(12L, 1)),
			OrderErrorCode.ORDER_PRODUCT_NOT_ORDERABLE);
		then(checkStockService).shouldHaveNoInteractions();
	}

	@DisplayName("품절 상태 상품은 재고를 보지 않고 재고 부족으로 거부한다")
	@Test
	void execute_whenSoldOut_throwsOutOfStock() {
		givenProducts(product(10L, 1000, ProductStatus.SOLD_OUT));

		assertRejected(command(1000, OrderSource.DIRECT, item(10L, 1)), OrderErrorCode.ORDER_OUT_OF_STOCK);
		then(checkStockService).shouldHaveNoInteractions();
	}

	@DisplayName("잠금 없이 읽은 재고가 모자라거나 재고 행이 없으면, 본 금액이 달라도 재고 부족으로 먼저 거부한다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = StockErrorCode.class, names = {"STOCK_NOT_ENOUGH", "STOCK_NOT_FOUND"})
	void execute_whenPreCheckFails_throwsOutOfStockBeforeAmount(StockErrorCode stockError) {
		givenProducts(product(10L, 1000, ProductStatus.ON_SALE));
		willThrow(new StockException(stockError)).given(checkStockService).ensureAvailable(10L, 2);

		assertRejected(command(1, OrderSource.DIRECT, item(10L, 2)), OrderErrorCode.ORDER_OUT_OF_STOCK);
	}

	@DisplayName("본 금액이 지금 가격으로 계산한 합계와 다르면 금액 변경으로 거부한다")
	@Test
	void execute_whenExpectedAmountDiffers_throwsAmountChanged() {
		givenProducts(product(10L, 1000, ProductStatus.ON_SALE));

		assertRejected(command(1999, OrderSource.DIRECT, item(10L, 2)), OrderErrorCode.ORDER_AMOUNT_CHANGED);
	}

	@DisplayName("잠금을 쥔 재고 차감에서 모자라면 재고 부족으로 끝낸다")
	@Test
	void execute_whenDecreaseFindsShortage_throwsOutOfStock() {
		givenProducts(product(10L, 1000, ProductStatus.ON_SALE));
		givenSaveAssignsId(100L);
		willThrow(new StockException(StockErrorCode.STOCK_NOT_ENOUGH)).given(decreaseStockService).decrease(10L, 2, 100L);

		assertThatThrownBy(() -> createOrderService.execute(command(2000, OrderSource.DIRECT, item(10L, 2)), NOW))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException)ex).getErrorCode())
				.isEqualTo(OrderErrorCode.ORDER_OUT_OF_STOCK));
	}

	@DisplayName("자리를 쥔 옛 주문이 만료 시점 전이면 진행 중인 주문으로 거부하고 만료하지 않는다")
	@Test
	void execute_whenPreviousOrderBeforeDeadline_throwsInProgress() {
		Order previous = previousOrder(NOW.minus(PAYMENT_WINDOW).plusSeconds(1));
		given(orderRepository.findByInProgressMemberId(MEMBER_ID)).willReturn(Optional.of(previous));
		given(pendingPaymentReader.findPendingPaymentNumbers(List.of(88L))).willReturn(Map.of());

		assertRejected(command(2000, OrderSource.DIRECT, item(10L, 2)), OrderErrorCode.ORDER_IN_PROGRESS);
		then(expireOrderService).shouldHaveNoInteractions();
		then(productRepository).shouldHaveNoInteractions();
	}

	@DisplayName("자리를 쥔 옛 주문에 확인 중인 결제가 있으면 만료 시점이 지났어도 진행 중인 주문으로 거부한다")
	@Test
	void execute_whenPreviousOrderHasPendingPayment_throwsInProgress() {
		Order previous = previousOrder(NOW.minus(PAYMENT_WINDOW).minusMinutes(1));
		given(orderRepository.findByInProgressMemberId(MEMBER_ID)).willReturn(Optional.of(previous));
		given(pendingPaymentReader.findPendingPaymentNumbers(List.of(88L))).willReturn(Map.of(88L, "PAY-1"));

		assertRejected(command(2000, OrderSource.DIRECT, item(10L, 2)), OrderErrorCode.ORDER_IN_PROGRESS);
		then(expireOrderService).shouldHaveNoInteractions();
	}

	@DisplayName("자리를 쥔 옛 주문이 만료 시점을 지났고 확인 중인 결제가 없으면 만료해 자리를 비운 뒤 새 주문을 저장한다")
	@Test
	void execute_whenPreviousOrderExpired_expiresAndFlushesItBeforeSavingNewOrder() {
		Order previous = previousOrder(NOW.minus(PAYMENT_WINDOW));
		given(orderRepository.findByInProgressMemberId(MEMBER_ID)).willReturn(Optional.of(previous));
		given(pendingPaymentReader.findPendingPaymentNumbers(List.of(88L))).willReturn(Map.of());
		given(expireOrderService.expireOrder(88L, NOW)).willReturn(true);
		givenProducts(product(10L, 1000, ProductStatus.ON_SALE));
		givenSaveAssignsId(100L);

		OrderCreateResult result = createOrderService.execute(command(2000, OrderSource.DIRECT, item(10L, 2)), NOW);

		assertThat(result.getOrderId()).isEqualTo(100L);
		InOrder inOrder = inOrder(expireOrderService, orderRepository, decreaseStockService);
		inOrder.verify(expireOrderService).expireOrder(88L, NOW);
		inOrder.verify(orderRepository).saveChecked(previous);
		inOrder.verify(orderRepository).save(any(Order.class));
		inOrder.verify(decreaseStockService).decrease(10L, 2, 100L);
	}

	@DisplayName("만료 시점을 지난 옛 주문을 만료하지 못했으면 판정 뒤에 바뀐 것이라 경합에 진 것으로 끝낸다")
	@Test
	void execute_whenPreviousOrderNotExpired_throwsConcurrentlyModified() {
		Order previous = previousOrder(NOW.minus(PAYMENT_WINDOW));
		given(orderRepository.findByInProgressMemberId(MEMBER_ID)).willReturn(Optional.of(previous));
		given(pendingPaymentReader.findPendingPaymentNumbers(List.of(88L))).willReturn(Map.of());
		given(expireOrderService.expireOrder(88L, NOW)).willReturn(false);

		assertRejected(command(2000, OrderSource.DIRECT, item(10L, 2)), OrderErrorCode.ORDER_CONCURRENTLY_MODIFIED);
		then(orderRepository).should(never()).saveChecked(any());
	}

	private void assertRejected(OrderCreateCommand command, OrderErrorCode expected) {
		assertThatThrownBy(() -> createOrderService.execute(command, NOW))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException)ex).getErrorCode()).isEqualTo(expected));
		then(orderRepository).should(never()).save(any());
		then(decreaseStockService).should(never()).decrease(anyLong(), anyInt(), any());
	}

	/** 키 {@link #KEY}에 묶인 1천원 상품 10번 2개짜리 바로 주문 */
	private Order boundOrder() {
		Order order = Order.create(MEMBER_ID, KEY, OrderSource.DIRECT, List.of(line(10L, 2, 1000)), 2000);
		ReflectionTestUtils.setField(order, "id", 77L);
		return order;
	}

	/** 1,000만 원짜리 상품 10·11·12번 */
	private void givenLargeProducts() {
		givenProducts(product(10L, 10_000_000, ProductStatus.ON_SALE), product(11L, 10_000_000, ProductStatus.ON_SALE),
			product(12L, 10_000_000, ProductStatus.ON_SALE));
	}

	/** 1,000만 원짜리 상품 세 종류를 99개씩 담은 바로 주문 생성 */
	private static OrderCreateCommand largeCommand(long expectedAmount) {
		return command(expectedAmount, OrderSource.DIRECT, item(10L, 99), item(11L, 99), item(12L, 99));
	}

	/** 키 {@link #KEY}에 묶인, 1,000만 원짜리 상품 세 종류를 99개씩 담은 바로 주문 */
	private Order largeBoundOrder() {
		Order order = Order.create(MEMBER_ID, KEY, OrderSource.DIRECT,
			List.of(line(10L, 99, 10_000_000), line(11L, 99, 10_000_000), line(12L, 99, 10_000_000)), LARGE_TOTAL);
		ReflectionTestUtils.setField(order, "id", 78L);
		return order;
	}

	/** 진행 중 자리를 쥔 같은 회원의 옛 결제 전 주문 */
	private Order previousOrder(LocalDateTime createdAt) {
		Order order = Order.create(MEMBER_ID, "previous-key", OrderSource.DIRECT, List.of(line(10L, 1, 1000)), 1000);
		ReflectionTestUtils.setField(order, "id", 88L);
		ReflectionTestUtils.setField(order, "createdAt", createdAt);
		return order;
	}

	private void givenProducts(Product... products) {
		given(productRepository.findAllById(anyList())).willReturn(Arrays.asList(products));
	}

	private void givenSaveAssignsId(Long orderId) {
		given(orderRepository.save(any(Order.class))).willAnswer(invocation -> {
			Order order = invocation.getArgument(0);
			ReflectionTestUtils.setField(order, "id", orderId);
			return order;
		});
	}

	private static Product product(Long id, int price, ProductStatus status) {
		Product product = Product.create("product-" + id, price, null, null, status);
		ReflectionTestUtils.setField(product, "id", id);
		return product;
	}

	private static OrderCreateItem item(Long productId, int quantity) {
		return OrderCreateItem.builder().productId(productId).quantity(quantity).build();
	}

	private static OrderCreateCommand command(long expectedAmount, OrderSource orderSource, OrderCreateItem... items) {
		return OrderCreateCommand.builder()
			.memberId(MEMBER_ID)
			.idempotencyKey(KEY)
			.items(List.of(items))
			.expectedAmount(expectedAmount)
			.orderSource(orderSource)
			.build();
	}
}
