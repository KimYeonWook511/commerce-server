package com.commerce.order.presentation.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.application.usecase.CreateOrderUseCase;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCancelRefundStatus;
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.dto.OrderDetailResult;
import com.commerce.order.application.dto.OrderItemResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.dto.OrderPaymentResult;
import com.commerce.order.application.dto.OrderPaymentStatus;
import com.commerce.order.application.dto.OrderRefundStatus;
import com.commerce.order.application.dto.OrderSummaryResult;
import com.commerce.order.application.service.OrderQueryService;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.OrderStatus;
import com.commerce.common.security.filter.TokenAuthenticationFilter;
import com.commerce.common.security.interceptor.AuthorizationInterceptor;
import com.commerce.common.security.resolver.AuthenticatedMemberIdArgumentResolver;

@WebMvcTest(OrderController.class)
@AutoConfigureMockMvc(addFilters = true)
@ActiveProfiles("test")
@Import({
	SecurityWebMvcConfig.class,
	AuthenticatedMemberIdArgumentResolver.class,
	AuthorizationInterceptor.class,
	TokenAuthenticationFilter.class
})
class OrderControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private CreateOrderUseCase createOrderUseCase;

	@MockitoBean
	private CancelOrderUseCase cancelOrderUseCase;

	@MockitoBean
	private OrderQueryService orderQueryService;

	@MockitoBean
	private TokenValidator tokenValidator;

	@DisplayName("내 주문 목록은 커서와 크기를 받아 목록과 다음 커서를 준다")
	@Test
	void getMyOrders_whenValidRequest_returnsOrders() throws Exception {
		stubForToken();
		given(orderQueryService.getMyOrders(1L, 30L, 2)).willReturn(new OrderListResult(
			List.of(new OrderSummaryResult(20L, OrderStatus.PAID, 10_000, LocalDateTime.of(2026, 11, 23, 12, 0),
				"상품", 2, OrderPaymentStatus.SUCCEEDED)),
			20L));

		mockMvc.perform(get("/orders")
				.header("Authorization", "Bearer access-token")
				.param("cursor", "30")
				.param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.orders[0].orderId").value(20))
			.andExpect(jsonPath("$.data.orders[0].status").value("PAID"))
			.andExpect(jsonPath("$.data.orders[0].orderedAt").value("2026-11-23T12:00"))
			.andExpect(jsonPath("$.data.orders[0].productName").value("상품"))
			.andExpect(jsonPath("$.data.orders[0].itemCount").value(2))
			.andExpect(jsonPath("$.data.orders[0].paymentStatus").value("SUCCEEDED"))
			.andExpect(jsonPath("$.data.nextCursor").value(20));
	}

	@DisplayName("크기를 보내지 않으면 20건씩 읽는다")
	@Test
	void getMyOrders_whenSizeMissing_usesDefaultSize() throws Exception {
		stubForToken();
		given(orderQueryService.getMyOrders(1L, null, 20)).willReturn(new OrderListResult(List.of(), null));

		mockMvc.perform(get("/orders").header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk());

		then(orderQueryService).should().getMyOrders(1L, null, 20);
	}

	@DisplayName("크기가 1~50을 벗어나거나 커서가 양수가 아니면 400으로 거절한다")
	@ParameterizedTest(name = "cursor={0}, size={1}")
	@CsvSource({"'', 0", "'', 51", "0, 20", "-1, 20"})
	void getMyOrders_whenOutOfRange_returnsBadRequest(String cursor, String size) throws Exception {
		stubForToken();

		mockMvc.perform(get("/orders")
				.header("Authorization", "Bearer access-token")
				.param("cursor", cursor)
				.param("size", size))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(orderQueryService).should(never()).getMyOrders(anyLong(), any(), anyInt());
	}

	@DisplayName("주문 상세는 품목과 결제 정보를 준다")
	@Test
	void getMyOrder_whenFound_returnsDetail() throws Exception {
		stubForToken();
		given(orderQueryService.getMyOrder(1L, 10L)).willReturn(new OrderDetailResult(
			10L, OrderStatus.PAID, 10_000, LocalDateTime.of(2026, 11, 23, 12, 0),
			List.of(new OrderItemResult(11L, 100L, "상품", 5_000, 2, 1)),
			new OrderPaymentResult(OrderPaymentStatus.SUCCEEDED, 10_000, 5_000, OrderRefundStatus.SUCCEEDED)));

		mockMvc.perform(get("/orders/10").header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.orderId").value(10))
			.andExpect(jsonPath("$.data.items[0].orderItemId").value(11))
			.andExpect(jsonPath("$.data.items[0].productName").value("상품"))
			.andExpect(jsonPath("$.data.items[0].cancelledQuantity").value(1))
			.andExpect(jsonPath("$.data.orderedAt").value("2026-11-23T12:00"))
			.andExpect(jsonPath("$.data.payment.status").value("SUCCEEDED"))
			.andExpect(jsonPath("$.data.payment.approvedAmount").value(10000))
			.andExpect(jsonPath("$.data.payment.refundSucceededAmount").value(5000))
			.andExpect(jsonPath("$.data.payment.refundStatus").value("SUCCEEDED"));
	}

	@DisplayName("없거나 남의 주문이면 404로 답한다")
	@Test
	void getMyOrder_whenNotFound_returnsNotFound() throws Exception {
		stubForToken();
		given(orderQueryService.getMyOrder(1L, 10L)).willThrow(new OrderException(OrderErrorCode.ORDER_NOT_FOUND));

		mockMvc.perform(get("/orders/10").header("Authorization", "Bearer access-token"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
	}

	@DisplayName("유효한 주문 생성 요청이면 201을 반환한다")
	@Test
	void createOrder_whenValidRequest_returnCreated() throws Exception {
		stubForToken();
		given(createOrderUseCase.createOrder(any(OrderCreateCommand.class)))
			.willReturn(OrderCreateResult.builder()
				.orderId(1L)
				.totalPrice(10000)
				.status(OrderStatus.INIT)
				.build());

		mockMvc.perform(post("/orders")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "unique-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": [{"productId": 1, "quantity": 2}]}
					"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.orderId").value(1))
			.andExpect(jsonPath("$.data.totalPrice").value(10000))
			.andExpect(jsonPath("$.data.status").value("INIT"));
	}

	@DisplayName("Idempotency-Key 헤더가 없으면 400을 반환한다")
	@Test
	void createOrder_whenMissingIdempotencyKey_returnBadRequest() throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders")
				.header("Authorization", "Bearer access-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": [{"productId": 1, "quantity": 2}]}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@DisplayName("주문 상품 목록에 null 원소가 있으면 400으로 거절한다")
	@Test
	void createOrder_whenItemIsNull_returnBadRequest() throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "create-key-null")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": [null]}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(createOrderUseCase).should(never()).createOrder(any());
	}

	@DisplayName("items가 비어있으면 400을 반환한다")
	@Test
	void createOrder_whenEmptyItems_returnBadRequest() throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "unique-key-2")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": []}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@DisplayName("유효한 주문 취소 요청이면 200과 함께 이번 환불액·남은 취소 가능 금액을 돌려준다")
	@Test
	void cancelOrder_whenValidRequest_returnOk() throws Exception {
		stubForToken();
		given(cancelOrderUseCase.cancel(anyLong(), anyLong(), anyString(), any()))
			.willReturn(OrderCancelResult.builder()
				.orderId(1L)
				.status(OrderStatus.CANCELED)
				.refundStatus(OrderCancelRefundStatus.SUCCEEDED)
				.refundedAmount(10000)
				.remainingAmount(0)
				.build());

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "cancel-key-1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.orderId").value(1))
			.andExpect(jsonPath("$.data.status").value("CANCELED"))
			.andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"))
			.andExpect(jsonPath("$.data.refundedAmount").value(10000))
			.andExpect(jsonPath("$.data.remainingAmount").value(0));
	}

	@DisplayName("주문 취소에 Idempotency-Key 헤더가 없으면 400을 반환한다")
	@Test
	void cancelOrder_whenMissingIdempotencyKey_returnBadRequest() throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@DisplayName("길이 상한을 넘는 멱등키는 잘라 담지 않고 400으로 거절한다")
	@Test
	void cancelOrder_whenIdempotencyKeyTooLong_returnBadRequest() throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "k".repeat(65)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	@DisplayName("취소할 품목과 수량을 본문에 실으면 그대로 유스케이스에 전달된다")
	@Test
	void cancelOrder_whenItemsGiven_passesThemToUseCase() throws Exception {
		stubForToken();
		given(cancelOrderUseCase.cancel(anyLong(), anyLong(), anyString(), any()))
			.willReturn(OrderCancelResult.builder()
				.orderId(1L)
				.status(OrderStatus.PAID)
				.refundStatus(OrderCancelRefundStatus.SUCCEEDED)
				.refundedAmount(10000)
				.remainingAmount(40000)
				.build());

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "cancel-key-2")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": [{"orderItemId": 11, "quantity": 2}]}
					"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.status").value("PAID"))
			.andExpect(jsonPath("$.data.refundedAmount").value(10000));

		then(cancelOrderUseCase).should().cancel(1L, 1L, "cancel-key-2", List.of(new OrderCancelLine(11L, 2)));
	}

	@DisplayName("빈 품목 목록은 목록을 싣지 않은 것과 같게 전달된다")
	@Test
	void cancelOrder_whenItemsEmpty_passesEmptyLinesLikeOmittedBody() throws Exception {
		stubForToken();
		given(cancelOrderUseCase.cancel(anyLong(), anyLong(), anyString(), any()))
			.willReturn(OrderCancelResult.builder()
				.orderId(1L)
				.status(OrderStatus.CANCELED)
				.refundStatus(OrderCancelRefundStatus.SUCCEEDED)
				.refundedAmount(40000)
				.remainingAmount(0)
				.build());

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "cancel-key-5")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": []}
					"""))
			.andExpect(status().isOk());

		then(cancelOrderUseCase).should().cancel(1L, 1L, "cancel-key-5", List.of());
	}

	@DisplayName("같은 주문 상품 두 줄과 1보다 작은 수량은 주문을 확인한 뒤 판정하도록 그대로 유스케이스에 넘긴다")
	@Test
	void cancelOrder_whenLinesNeedOrderToJudge_passesThemToUseCase() throws Exception {
		stubForToken();
		given(cancelOrderUseCase.cancel(anyLong(), anyLong(), anyString(), any()))
			.willThrow(new OrderException(OrderErrorCode.CANCEL_ITEMS_INVALID));

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "cancel-key-3")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": [{"orderItemId": 11, "quantity": 1}, {"orderItemId": 11, "quantity": 0}]}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CANCEL_ITEMS_INVALID"));

		then(cancelOrderUseCase).should().cancel(1L, 1L, "cancel-key-3",
			List.of(new OrderCancelLine(11L, 1), new OrderCancelLine(11L, 0)));
	}

	@DisplayName("주문 번호가 양의 정수가 아니면 주문을 찾지 않고 INVALID_REQUEST로 답한다")
	@ParameterizedTest(name = "orderId={0}")
	@ValueSource(strings = {"0", "-1", "abc", "1.5", "99999999999999999999"})
	void cancelOrder_whenOrderIdNotPositiveInteger_returnInvalidRequest(String orderId) throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders/" + orderId + "/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "cancel-key-order-id"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(cancelOrderUseCase).should(never()).cancel(anyLong(), anyLong(), anyString(), any());
	}

	@DisplayName("품목 번호가 없거나 양의 정수가 아니거나, 수량이 없거나 정수가 아니면 INVALID_REQUEST로 답한다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {
		"{\"items\": [{\"quantity\": 1}]}",
		"{\"items\": [{\"orderItemId\": 0, \"quantity\": 1}]}",
		"{\"items\": [{\"orderItemId\": -1, \"quantity\": 1}]}",
		"{\"items\": [{\"orderItemId\": 1.5, \"quantity\": 1}]}",
		"{\"items\": [{\"orderItemId\": \"11\", \"quantity\": 1}]}",
		"{\"items\": [{\"orderItemId\": 11}]}",
		"{\"items\": [{\"orderItemId\": 11, \"quantity\": null}]}",
		"{\"items\": [{\"orderItemId\": 11, \"quantity\": 1.5}]}",
		"{\"items\": [{\"orderItemId\": 11, \"quantity\": \"1\"}]}",
		"{\"items\": [{\"orderItemId\": 11, \"quantity\": 2147483648}]}"
	})
	void cancelOrder_whenLineFieldBreaksInputConstraint_returnInvalidRequest(String body) throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "cancel-key-line")
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(cancelOrderUseCase).should(never()).cancel(anyLong(), anyLong(), anyString(), any());
	}

	@DisplayName("Idempotency-Key 헤더가 비어 있으면 INVALID_REQUEST로 답한다")
	@Test
	void cancelOrder_whenIdempotencyKeyEmpty_returnInvalidRequest() throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", ""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(cancelOrderUseCase).should(never()).cancel(anyLong(), anyLong(), anyString(), any());
	}

	@DisplayName("64자인 Idempotency-Key는 받아들인다")
	@Test
	void cancelOrder_whenIdempotencyKeyAtMaxLength_passesToUseCase() throws Exception {
		stubForToken();
		given(cancelOrderUseCase.cancel(anyLong(), anyLong(), anyString(), any()))
			.willReturn(OrderCancelResult.builder()
				.orderId(1L)
				.status(OrderStatus.CANCELED)
				.refundStatus(OrderCancelRefundStatus.PENDING)
				.refundedAmount(10000)
				.remainingAmount(0)
				.build());

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "k".repeat(64)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.refundStatus").value("PENDING"));
	}

	@DisplayName("로그인하지 않은 취소는 주문 없음이 아니라 UNAUTHORIZED를 받고 유스케이스에 닿지 않는다")
	@Test
	void cancelOrder_whenNotLoggedIn_returnsUnauthorized() throws Exception {
		mockMvc.perform(post("/orders/1/cancel")
				.header("Idempotency-Key", "cancel-key-anonymous"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(cancelOrderUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("취소의 거부는 계약의 오류 코드와 상태로 답한다")
	@ParameterizedTest(name = "{0}")
	@CsvSource({
		"ORDER_NOT_FOUND, 404, ORDER_NOT_FOUND",
		"CANCEL_IDEMPOTENCY_KEY_CONFLICT, 409, CANCEL_IDEMPOTENCY_KEY_CONFLICT",
		"ORDER_NOT_CANCELLABLE, 409, ORDER_NOT_CANCELLABLE",
		"CANCEL_ITEMS_INVALID, 400, CANCEL_ITEMS_INVALID",
		"CANCEL_QUANTITY_EXCEEDED, 409, CANCEL_QUANTITY_EXCEEDED",
		"ORDER_REFUND_NOT_AVAILABLE, 500, INTERNAL_ERROR",
		"ORDER_REFUND_TARGET_NOT_FOUND, 500, INTERNAL_ERROR"
	})
	void cancelOrder_whenRejected_answersContractCode(OrderErrorCode errorCode, int httpStatus, String code)
		throws Exception {
		stubForToken();
		given(cancelOrderUseCase.cancel(anyLong(), anyLong(), anyString(), any()))
			.willThrow(new OrderException(errorCode));

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "cancel-key-rejected"))
			.andExpect(status().is(httpStatus))
			.andExpect(jsonPath("$.code").value(code));
	}

	@DisplayName("취소 품목 목록에 null 원소가 있으면 400으로 거절한다")
	@Test
	void cancelOrder_whenItemIsNull_returnBadRequest() throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.header("Idempotency-Key", "cancel-key-null")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": [null]}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(cancelOrderUseCase).should(never()).cancel(anyLong(), anyLong(), anyString(), any());
	}

	@DisplayName("품목 목록을 실어도 Idempotency-Key 헤더가 없으면 400을 반환한다")
	@Test
	void cancelOrder_whenItemsGivenWithoutIdempotencyKey_returnBadRequest() throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders/1/cancel")
				.header("Authorization", "Bearer access-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"items": [{"orderItemId": 11, "quantity": 1}]}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}

	private void stubForToken() {
		given(tokenValidator.validate("access-token"))
			.willReturn(new AuthenticationContext(1L, Role.ROLE_USER));
	}
}
