package com.commerce.order.application.service;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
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
import com.commerce.order.application.dto.OrderHistoryDetailResult;
import com.commerce.order.application.dto.OrderHistoryResult;
import com.commerce.order.application.dto.OrderItemResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.dto.RefundSummaryResult;
import com.commerce.order.application.port.OrderHistoryPaymentReader;
import com.commerce.order.application.port.PendingPaymentReader;
import com.commerce.order.application.port.ProductNameReader;
import com.commerce.order.application.port.dto.OrderHistoryPaymentFacts;
import com.commerce.order.application.port.dto.OrderHistoryPaymentFacts.RefundFacts;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderHistoryStatus;
import com.commerce.order.domain.OrderLine;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderRefundSummary;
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
	private OrderHistoryPaymentReader orderHistoryPaymentReader;

	@Mock
	private PendingPaymentReader pendingPaymentReader;

	@Spy
	private OrderPaymentDeadline orderPaymentDeadline = new OrderPaymentDeadline(Duration.ofMinutes(60));

	@Spy
	private Clock clock = Clock.systemDefaultZone();

	@InjectMocks
	private OrderQueryService orderQueryService;

	@DisplayName("보일 만한 주문 번호가 요청한 수보다 한 건 더 읽히면 그 건을 빼고 마지막 주문 번호를 다음 커서로 준다")
	@Test
	void getMyOrders_whenMoreThanSize_returnsNextCursor() {
		given(orderHistoryPaymentReader.findVisibleOrderIds(MEMBER_ID, null, 3)).willReturn(List.of(30L, 20L, 10L));
		given(orderRepository.findAllByIdInAndMemberIdWithItems(List.of(30L, 20L), MEMBER_ID))
			.willReturn(List.of(paidOrder(30L), paidOrder(20L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderHistoryPaymentReader.findFactsByOrderIds(List.of(30L, 20L)))
			.willReturn(Map.of(30L, succeeded(), 20L, succeeded()));

		OrderListResult result = orderQueryService.getMyOrders(MEMBER_ID, null, 2);

		assertThat(result.orders()).extracting(OrderHistoryResult::orderId).containsExactly(30L, 20L);
		assertThat(result.nextCursor()).isEqualTo(20L);
	}

	@DisplayName("보일 만한 주문 번호가 요청한 수 이하로 읽히면 다음 커서가 없다")
	@Test
	void getMyOrders_whenNotMoreThanSize_returnsNoNextCursor() {
		given(orderHistoryPaymentReader.findVisibleOrderIds(MEMBER_ID, 30L, 3)).willReturn(List.of(20L, 10L));
		given(orderRepository.findAllByIdInAndMemberIdWithItems(List.of(20L, 10L), MEMBER_ID))
			.willReturn(List.of(paidOrder(20L), paidOrder(10L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderHistoryPaymentReader.findFactsByOrderIds(List.of(20L, 10L)))
			.willReturn(Map.of(20L, succeeded(), 10L, succeeded()));

		OrderListResult result = orderQueryService.getMyOrders(MEMBER_ID, 30L, 2);

		assertThat(result.orders()).hasSize(2);
		assertThat(result.nextCursor()).isNull();
	}

	@DisplayName("목록의 한 줄은 첫 품목의 상품 이름과 품목 수, 시간대가 붙은 주문한 때, 구분과 환불 요약을 담는다")
	@Test
	void getMyOrders_summarizesItemsAndPaymentFacts() {
		Order order = paidOrder(10L, line(100L, 2, 5_000), line(200L, 1, 3_000));
		ReflectionTestUtils.setField(order.getOrderItems().get(1), "id", 2L);
		given(orderHistoryPaymentReader.findVisibleOrderIds(MEMBER_ID, null, 21)).willReturn(List.of(10L));
		given(orderRepository.findAllByIdInAndMemberIdWithItems(List.of(10L), MEMBER_ID)).willReturn(List.of(order));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "첫 상품", 200L, "둘째 상품"));
		given(orderHistoryPaymentReader.findFactsByOrderIds(List.of(10L))).willReturn(Map.of(10L,
			new OrderHistoryPaymentFacts(false, true, true,
				new RefundFacts(3_000, 2, true), new RefundFacts(13_000, 1, false))));

		OrderHistoryResult entry = orderQueryService.getMyOrders(MEMBER_ID, null, 20).orders().getFirst();

		assertThat(entry.productName()).isEqualTo("첫 상품");
		assertThat(entry.itemCount()).isEqualTo(2);
		assertThat(entry.totalPrice()).isEqualTo(13_000);
		assertThat(entry.orderedAt().toLocalDateTime()).isEqualTo(order.getCreatedAt());
		assertThat(entry.orderedAt().getOffset())
			.isEqualTo(ZoneId.systemDefault().getRules().getOffset(order.getCreatedAt()));
		assertThat(entry.historyStatus()).isEqualTo(OrderHistoryStatus.PAID);
		assertThat(entry.cancelRefund()).isEqualTo(new RefundSummaryResult(3_000, OrderRefundSummary.Status.PENDING));
		assertThat(entry.rejectedRefund())
			.isEqualTo(new RefundSummaryResult(13_000, OrderRefundSummary.Status.SUCCEEDED));
	}

	@DisplayName("합칠 환불이 없으면 취소 환불과 불성립 환불이 비어 있다")
	@Test
	void getMyOrders_whenNoRefund_leavesRefundSummariesNull() {
		given(orderHistoryPaymentReader.findVisibleOrderIds(MEMBER_ID, null, 21)).willReturn(List.of(10L));
		given(orderRepository.findAllByIdInAndMemberIdWithItems(List.of(10L), MEMBER_ID))
			.willReturn(List.of(paidOrder(10L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderHistoryPaymentReader.findFactsByOrderIds(List.of(10L))).willReturn(Map.of(10L, succeeded()));

		OrderHistoryResult entry = orderQueryService.getMyOrders(MEMBER_ID, null, 20).orders().getFirst();

		assertThat(entry.cancelRefund()).isNull();
		assertThat(entry.rejectedRefund()).isNull();
	}

	@DisplayName("결제 사실로 구분이 정해지지 않는 주문은 목록에서 빠진다")
	@Test
	void getMyOrders_whenNoHistoryStatus_skipsOrder() {
		// 완료된 시도가 있는데 주문이 결제 전인 것은 결제 쪽 불변식이 깨졌을 때뿐이다.
		given(orderHistoryPaymentReader.findVisibleOrderIds(MEMBER_ID, null, 21)).willReturn(List.of(20L, 10L));
		given(orderRepository.findAllByIdInAndMemberIdWithItems(List.of(20L, 10L), MEMBER_ID))
			.willReturn(List.of(order(20L), paidOrder(10L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderHistoryPaymentReader.findFactsByOrderIds(List.of(20L, 10L)))
			.willReturn(Map.of(20L, succeeded(), 10L, succeeded()));

		OrderListResult result = orderQueryService.getMyOrders(MEMBER_ID, null, 20);

		assertThat(result.orders()).extracting(OrderHistoryResult::orderId).containsExactly(10L);
	}

	@DisplayName("주문 상세는 품목을 담은 순서대로 상품 이름과 함께 주고 목록의 한 줄과 같은 값을 담는다")
	@Test
	void getMyOrder_returnsItemsInOrder() {
		Order order = paidOrder(10L, line(100L, 2, 5_000), line(200L, 1, 3_000));
		ReflectionTestUtils.setField(order.getOrderItems().get(0), "id", 5L);
		ReflectionTestUtils.setField(order.getOrderItems().get(1), "id", 2L);
		given(orderRepository.findByIdAndMemberIdWithItems(10L, MEMBER_ID)).willReturn(Optional.of(order));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "첫 상품", 200L, "둘째 상품"));
		given(orderHistoryPaymentReader.findFactsByOrderIds(List.of(10L))).willReturn(Map.of(10L, succeeded()));

		OrderHistoryDetailResult result = orderQueryService.getMyOrder(MEMBER_ID, 10L);

		assertThat(result.items()).extracting(OrderItemResult::productName).containsExactly("둘째 상품", "첫 상품");
		assertThat(result.productName()).isEqualTo("둘째 상품");
		assertThat(result.itemCount()).isEqualTo(2);
		assertThat(result.historyStatus()).isEqualTo(OrderHistoryStatus.PAID);
		assertThat(result.cancelRefund()).isNull();
	}

	@DisplayName("보일 만한 결제 시도가 없는 주문의 상세는 주문을 찾을 수 없다고 답한다")
	@Test
	void getMyOrder_whenNoVisibleAttempt_throwsOrderNotFound() {
		given(orderRepository.findByIdAndMemberIdWithItems(10L, MEMBER_ID)).willReturn(Optional.of(order(10L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderHistoryPaymentReader.findFactsByOrderIds(List.of(10L))).willReturn(Map.of());

		assertThatThrownBy(() -> orderQueryService.getMyOrder(MEMBER_ID, 10L))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException) ex).getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
	}

	@DisplayName("결제 사실로 구분이 정해지지 않는 주문의 상세는 주문을 찾을 수 없다고 답한다")
	@Test
	void getMyOrder_whenNoHistoryStatus_throwsOrderNotFound() {
		given(orderRepository.findByIdAndMemberIdWithItems(10L, MEMBER_ID)).willReturn(Optional.of(order(10L)));
		given(productNameReader.findNamesByIds(anyCollection())).willReturn(Map.of(100L, "상품"));
		given(orderHistoryPaymentReader.findFactsByOrderIds(List.of(10L))).willReturn(Map.of(10L, succeeded()));

		assertThatThrownBy(() -> orderQueryService.getMyOrder(MEMBER_ID, 10L))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException) ex).getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
	}

	@DisplayName("회원의 주문이 아니면 결제 사실을 읽지 않고 주문을 찾을 수 없다고 답한다")
	@Test
	void getMyOrder_whenNotMemberOrder_throwsOrderNotFound() {
		given(orderRepository.findByIdAndMemberIdWithItems(10L, MEMBER_ID)).willReturn(Optional.empty());

		assertThatThrownBy(() -> orderQueryService.getMyOrder(MEMBER_ID, 10L))
			.isInstanceOf(OrderException.class)
			.satisfies(ex -> assertThat(((OrderException) ex).getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
		then(orderHistoryPaymentReader).shouldHaveNoInteractions();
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

	private static Order paidOrder(Long orderId, OrderLine... lines) {
		Order order = lines.length == 0 ? order(orderId) : order(orderId, lines);
		order.completePayment();
		return order;
	}

	/** 완료된 결제 시도 하나만 있고 환불이 없다 */
	private static OrderHistoryPaymentFacts succeeded() {
		return new OrderHistoryPaymentFacts(false, true, false, noRefund(), noRefund());
	}

	private static RefundFacts noRefund() {
		return new RefundFacts(0, 0, false);
	}

	private static Order order(Long orderId, OrderLine... lines) {
		Order order = directOrder(MEMBER_ID, lines);
		ReflectionTestUtils.setField(order, "id", orderId);
		ReflectionTestUtils.setField(order, "createdAt", LocalDateTime.now());
		ReflectionTestUtils.setField(order.getOrderItems().getFirst(), "id", 1L);
		return order;
	}
}
