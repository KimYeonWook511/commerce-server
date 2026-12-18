package com.commerce.order.application.service;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.order.application.dto.InProgressOrderDetailResult;
import com.commerce.order.application.dto.InProgressOrderResult;
import com.commerce.order.application.dto.OrderDetailResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.dto.OrderPaymentStatus;
import com.commerce.order.application.dto.OrderSummaryResult;
import com.commerce.order.application.port.OrderPaymentReader;
import com.commerce.order.application.port.PendingPaymentReader;
import com.commerce.order.application.port.ProductNameReader;
import com.commerce.order.application.port.dto.OrderPaymentSummary;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderLine;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderSource;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.repository.OrderRepository;

@ExtendWith(MockitoExtension.class)
class OrderQueryServiceTest {

	private static final Long MEMBER_ID = 1L;

	@Mock
	private OrderRepository orderRepository;

	@Mock
	private ProductNameReader productNameReader;

	@Mock
	private OrderPaymentReader orderPaymentReader;

	@Mock
	private PendingPaymentReader pendingPaymentReader;

	@Spy
	private OrderPaymentDeadline orderPaymentDeadline = new OrderPaymentDeadline(Duration.ofMinutes(60));

	@InjectMocks
	private OrderQueryService orderQueryService;

	@DisplayName("요청한 수보다 한 건 더 읽히면 그 건을 빼고 마지막 주문 ID를 다음 커서로 준다")
	@Test
	void getMyOrders_whenMoreThanSize_returnsNextCursor() {
		given(orderRepository.findPageByMemberIdWithItems(MEMBER_ID, null, 3))
			.willReturn(List.of(order(30L), order(20L), order(10L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderPaymentReader.findLatestByOrderIds(anyMap())).willReturn(Map.of());

		OrderListResult result = orderQueryService.getMyOrders(MEMBER_ID, null, 2);

		assertThat(result.orders()).extracting(OrderSummaryResult::orderId).containsExactly(30L, 20L);
		assertThat(result.nextCursor()).isEqualTo(20L);
	}

	@DisplayName("요청한 수 이하로 읽히면 다음 커서가 없다")
	@Test
	void getMyOrders_whenNotMoreThanSize_returnsNoNextCursor() {
		given(orderRepository.findPageByMemberIdWithItems(MEMBER_ID, 30L, 3))
			.willReturn(List.of(order(20L), order(10L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderPaymentReader.findLatestByOrderIds(anyMap())).willReturn(Map.of());

		OrderListResult result = orderQueryService.getMyOrders(MEMBER_ID, 30L, 2);

		assertThat(result.orders()).hasSize(2);
		assertThat(result.nextCursor()).isNull();
	}

	@DisplayName("목록의 한 줄은 첫 품목의 상품 이름과 품목 수, 마지막 결제 상태를 담는다")
	@Test
	void getMyOrders_summarizesItemsAndPayment() {
		Order order = order(10L, line(100L, 2, 5_000), line(200L, 1, 3_000));
		ReflectionTestUtils.setField(order.getOrderItems().get(1), "id", 2L);
		given(orderRepository.findPageByMemberIdWithItems(MEMBER_ID, null, 21)).willReturn(List.of(order));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "첫 상품", 200L, "둘째 상품"));
		given(orderPaymentReader.findLatestByOrderIds(anyMap()))
			.willReturn(Map.of(10L, new OrderPaymentSummary(10L, OrderPaymentStatus.PENDING, 0, 0, 0)));

		OrderSummaryResult summary = orderQueryService.getMyOrders(MEMBER_ID, null, 20).orders().getFirst();

		assertThat(summary.productName()).isEqualTo("첫 상품");
		assertThat(summary.itemCount()).isEqualTo(2);
		assertThat(summary.paymentStatus()).isEqualTo(OrderPaymentStatus.PENDING);
	}

	@DisplayName("결제를 시작하지 않은 주문은 목록에서 결제 상태가 비어 있다")
	@Test
	void getMyOrders_whenNoPayment_leavesPaymentStatusNull() {
		given(orderRepository.findPageByMemberIdWithItems(MEMBER_ID, null, 21)).willReturn(List.of(order(10L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderPaymentReader.findLatestByOrderIds(anyMap())).willReturn(Map.of());

		OrderSummaryResult summary = orderQueryService.getMyOrders(MEMBER_ID, null, 20).orders().getFirst();

		assertThat(summary.paymentStatus()).isNull();
	}

	@DisplayName("주문 상세는 품목을 담은 순서대로 상품 이름과 함께 준다")
	@Test
	void getMyOrder_returnsItemsInOrder() {
		Order order = order(10L, line(100L, 2, 5_000), line(200L, 1, 3_000));
		ReflectionTestUtils.setField(order.getOrderItems().get(0), "id", 5L);
		ReflectionTestUtils.setField(order.getOrderItems().get(1), "id", 2L);
		given(orderRepository.findByIdAndMemberIdWithItems(10L, MEMBER_ID)).willReturn(Optional.of(order));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "첫 상품", 200L, "둘째 상품"));
		given(orderPaymentReader.findLatestByOrderIds(anyMap())).willReturn(Map.of());

		OrderDetailResult result = orderQueryService.getMyOrder(MEMBER_ID, 10L);

		assertThat(result.items()).extracting(item -> item.productName()).containsExactly("둘째 상품", "첫 상품");
		assertThat(result.payment()).isNull();
	}

	@DisplayName("목록은 주문마다 결제할 수 없는지를 구해 결제 상태를 읽는 쪽에 넘긴다")
	@Test
	void getMyOrders_passesWhetherEachOrderIsUnpayable() {
		Order cancelled = order(30L);
		cancelled.cancelBeforePayment();
		Order expired = order(20L);
		ReflectionTestUtils.setField(expired, "createdAt", LocalDateTime.now().minusHours(2));
		Order payable = order(10L);
		given(orderRepository.findPageByMemberIdWithItems(MEMBER_ID, null, 21))
			.willReturn(List.of(cancelled, expired, payable));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderPaymentReader.findLatestByOrderIds(anyMap())).willReturn(Map.of());

		orderQueryService.getMyOrders(MEMBER_ID, null, 20);

		then(orderPaymentReader).should().findLatestByOrderIds(Map.of(30L, true, 20L, true, 10L, false));
	}

	@DisplayName("상세도 그 주문을 결제할 수 없는지를 구해 결제 상태를 읽는 쪽에 넘긴다")
	@Test
	void getMyOrder_passesWhetherOrderIsUnpayable() {
		Order cancelled = order(10L);
		cancelled.cancelBeforePayment();
		given(orderRepository.findByIdAndMemberIdWithItems(10L, MEMBER_ID)).willReturn(Optional.of(cancelled));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderPaymentReader.findLatestByOrderIds(anyMap()))
			.willReturn(Map.of(10L, new OrderPaymentSummary(10L, OrderPaymentStatus.EXPIRED, 0, 0, 0)));

		OrderDetailResult result = orderQueryService.getMyOrder(MEMBER_ID, 10L);

		then(orderPaymentReader).should().findLatestByOrderIds(Map.of(10L, true));
		assertThat(result.payment().status()).isEqualTo(OrderPaymentStatus.EXPIRED);
	}

	@DisplayName("회원의 주문이 아니면 주문을 찾을 수 없다고 답한다")
	@Test
	void getMyOrder_whenNotMemberOrder_throwsOrderNotFound() {
		given(orderRepository.findByIdAndMemberIdWithItems(10L, MEMBER_ID)).willReturn(Optional.empty());

		assertThatThrownBy(() -> orderQueryService.getMyOrder(MEMBER_ID, 10L))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException) ex).getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
	}

	@DisplayName("진행 중 자리를 쥔 주문이 만료 시점 전이면 주문 번호·주문 금액·주문 경로와 담은 순서의 품목을 준다")
	@Test
	void getInProgressOrder_whenBeforeDeadline_returnsOrder() {
		Order order = order(10L, line(100L, 2, 5_000), line(200L, 1, 3_000));
		ReflectionTestUtils.setField(order.getOrderItems().get(0), "id", 5L);
		ReflectionTestUtils.setField(order.getOrderItems().get(1), "id", 2L);
		given(orderRepository.findByInProgressMemberId(MEMBER_ID)).willReturn(Optional.of(order));
		given(pendingPaymentReader.findPendingPaymentNumbers(List.of(10L))).willReturn(Map.of());
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "첫 상품", 200L, "둘째 상품"));

		InProgressOrderDetailResult result = orderQueryService.getInProgressOrder(MEMBER_ID).order();

		assertThat(result.orderId()).isEqualTo(10L);
		assertThat(result.totalPrice()).isEqualTo(13_000);
		assertThat(result.orderSource()).isEqualTo(OrderSource.DIRECT);
		assertThat(result.pendingPaymentNumber()).isNull();
		assertThat(result.items()).containsExactly(
			new InProgressOrderDetailResult.Item(200L, "둘째 상품", 3_000, 1),
			new InProgressOrderDetailResult.Item(100L, "첫 상품", 5_000, 2));
	}

	@DisplayName("만료 시점이 지났어도 확인 중인 결제가 있으면 진행 중이라 그 결제 번호와 함께 준다")
	@Test
	void getInProgressOrder_whenPendingPaymentPastDeadline_returnsOrderWithPaymentNumber() {
		Order order = order(10L);
		ReflectionTestUtils.setField(order, "createdAt", LocalDateTime.now().minusHours(2));
		given(orderRepository.findByInProgressMemberId(MEMBER_ID)).willReturn(Optional.of(order));
		given(pendingPaymentReader.findPendingPaymentNumbers(List.of(10L))).willReturn(Map.of(10L, "pay-1"));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));

		InProgressOrderDetailResult result = orderQueryService.getInProgressOrder(MEMBER_ID).order();

		assertThat(result.orderId()).isEqualTo(10L);
		assertThat(result.pendingPaymentNumber()).isEqualTo("pay-1");
	}

	@DisplayName("만료 시점이 지났고 확인 중인 결제가 없으면 자리를 쥐고 있어도 진행 중인 주문이 없다고 답한다")
	@Test
	void getInProgressOrder_whenPastDeadlineWithoutPendingPayment_returnsNone() {
		Order order = order(10L);
		ReflectionTestUtils.setField(order, "createdAt", LocalDateTime.now().minusHours(2));
		given(orderRepository.findByInProgressMemberId(MEMBER_ID)).willReturn(Optional.of(order));
		given(pendingPaymentReader.findPendingPaymentNumbers(List.of(10L))).willReturn(Map.of());

		InProgressOrderResult result = orderQueryService.getInProgressOrder(MEMBER_ID);

		assertThat(result.order()).isNull();
		then(productNameReader).shouldHaveNoInteractions();
	}

	@DisplayName("진행 중 자리를 쥔 주문이 없으면 진행 중인 주문이 없다고 답한다")
	@Test
	void getInProgressOrder_whenNoSlotHolder_returnsNone() {
		given(orderRepository.findByInProgressMemberId(MEMBER_ID)).willReturn(Optional.empty());

		InProgressOrderResult result = orderQueryService.getInProgressOrder(MEMBER_ID);

		assertThat(result.order()).isNull();
		then(pendingPaymentReader).shouldHaveNoInteractions();
	}

	private static Order order(Long orderId) {
		return order(orderId, line(100L, 2, 5_000));
	}

	private static Order order(Long orderId, OrderLine... lines) {
		Order order = directOrder(MEMBER_ID, lines);
		ReflectionTestUtils.setField(order, "id", orderId);
		ReflectionTestUtils.setField(order, "createdAt", LocalDateTime.now());
		ReflectionTestUtils.setField(order.getOrderItems().getFirst(), "id", 1L);
		return order;
	}
}
