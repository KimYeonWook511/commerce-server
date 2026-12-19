package com.commerce.order.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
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

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.mockito.ArgumentCaptor;

import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.order.application.usecase.AbandonOrderUseCase;
import com.commerce.order.application.usecase.CancelOrderUseCase;
import com.commerce.order.application.usecase.CreateOrderUseCase;
import com.commerce.order.application.dto.InProgressOrderDetailResult;
import com.commerce.order.application.dto.InProgressOrderResult;
import com.commerce.order.application.dto.OrderAbandonResult;
import com.commerce.order.application.dto.OrderCreateCommand;
import com.commerce.order.application.dto.OrderCreateItem;
import com.commerce.order.application.dto.OrderCancelRefundStatus;
import com.commerce.order.application.dto.OrderCancelResult;
import com.commerce.order.application.dto.OrderCreateResult;
import com.commerce.order.application.dto.OrderHistoryDetailResult;
import com.commerce.order.application.dto.OrderHistoryResult;
import com.commerce.order.application.dto.OrderItemResult;
import com.commerce.order.application.dto.OrderListResult;
import com.commerce.order.application.dto.RefundSummaryResult;
import com.commerce.order.application.service.OrderQueryService;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.order.domain.OrderCancelLine;
import com.commerce.order.domain.OrderHistoryStatus;
import com.commerce.order.domain.OrderRefundSummary;
import com.commerce.order.domain.OrderSource;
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

	private static final OffsetDateTime ORDERED_AT = OffsetDateTime.of(2026, 11, 23, 12, 0, 0, 0, ZoneOffset.ofHours(9));

	private static final String VALID_CREATE_BODY = """
		{"items": [{"productId": 1, "quantity": 1}], "expectedAmount": 1000, "orderSource": "DIRECT"}
		""";

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private CreateOrderUseCase createOrderUseCase;

	@MockitoBean
	private CancelOrderUseCase cancelOrderUseCase;

	@MockitoBean
	private AbandonOrderUseCase abandonOrderUseCase;

	@MockitoBean
	private OrderQueryService orderQueryService;

	@MockitoBean
	private TokenValidator tokenValidator;

	@DisplayName("내 주문 목록은 커서와 크기를 받아 계약의 필드로 목록과 다음 커서를 준다")
	@Test
	void getMyOrders_whenValidRequest_returnsOrders() throws Exception {
		stubForToken();
		given(orderQueryService.getMyOrders(1L, 30L, 2)).willReturn(new OrderListResult(
			List.of(new OrderHistoryResult(20L, ORDERED_AT, 10_000, "상품", 2, OrderHistoryStatus.CANCELED,
				new RefundSummaryResult(10_000, OrderRefundSummary.Status.PENDING), null)),
			20L));

		mockMvc.perform(get("/orders")
				.header("Authorization", "Bearer access-token")
				.param("cursor", "30")
				.param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.orders[0].orderId").value(20))
			.andExpect(jsonPath("$.data.orders[0].orderedAt").value("2026-11-23T12:00:00+09:00"))
			.andExpect(jsonPath("$.data.orders[0].totalPrice").value(10000))
			.andExpect(jsonPath("$.data.orders[0].productName").value("상품"))
			.andExpect(jsonPath("$.data.orders[0].itemCount").value(2))
			.andExpect(jsonPath("$.data.orders[0].historyStatus").value("CANCELED"))
			.andExpect(jsonPath("$.data.orders[0].cancelRefund.amount").value(10000))
			.andExpect(jsonPath("$.data.orders[0].cancelRefund.status").value("PENDING"))
			.andExpect(jsonPath("$.data.orders[0]", hasKey("rejectedRefund")))
			.andExpect(jsonPath("$.data.orders[0].rejectedRefund").value(nullValue()))
			.andExpect(jsonPath("$.data.nextCursor").value(20));
	}

	@DisplayName("더 볼 주문이 없으면 다음 커서를 null로 싣는다")
	@Test
	void getMyOrders_whenNoMore_returnsNullNextCursor() throws Exception {
		stubForToken();
		given(orderQueryService.getMyOrders(1L, null, 20)).willReturn(new OrderListResult(List.of(), null));

		mockMvc.perform(get("/orders").header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.orders").isEmpty())
			.andExpect(jsonPath("$.data", hasKey("nextCursor")))
			.andExpect(jsonPath("$.data.nextCursor").value(nullValue()));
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

	@DisplayName("크기가 1~50의 정수가 아니거나 커서가 양의 정수가 아니면 INVALID_REQUEST로 거절하고 조회하지 않는다")
	@ParameterizedTest(name = "{0}={1}")
	@CsvSource({
		"size, 0", "size, 51", "size, abc", "size, ''", "size, 1.5",
		"cursor, 0", "cursor, -1", "cursor, abc", "cursor, ''", "cursor, 99999999999999999999"
	})
	void getMyOrders_whenInputViolatesConstraint_returnsInvalidRequest(String name, String value) throws Exception {
		stubForToken();

		mockMvc.perform(get("/orders")
				.header("Authorization", "Bearer access-token")
				.param(name, value))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(orderQueryService).should(never()).getMyOrders(anyLong(), any(), anyInt());
	}

	@DisplayName("크기 1과 50은 받는다")
	@ParameterizedTest(name = "size={0}")
	@ValueSource(ints = {1, 50})
	void getMyOrders_whenSizeOnBoundary_accepts(int size) throws Exception {
		stubForToken();
		given(orderQueryService.getMyOrders(1L, null, size)).willReturn(new OrderListResult(List.of(), null));

		mockMvc.perform(get("/orders")
				.header("Authorization", "Bearer access-token")
				.param("size", String.valueOf(size)))
			.andExpect(status().isOk());
	}

	@DisplayName("로그인하지 않은 목록·주문 상세 조회는 입력 제약을 어겨도 UNAUTHORIZED를 받고 조회하지 않는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {
		"/orders", "/orders?size=0", "/orders?size=abc", "/orders?cursor=-1", "/orders?cursor=abc",
		"/orders/10", "/orders/0", "/orders/-1", "/orders/abc"
	})
	void getOrderHistory_whenNotLoggedIn_returnsUnauthorized(String uri) throws Exception {
		mockMvc.perform(get(uri))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(orderQueryService).shouldHaveNoInteractions();
	}

	@DisplayName("주문 상세는 목록의 필드에 품목을 더해 준다")
	@Test
	void getMyOrder_whenFound_returnsDetail() throws Exception {
		stubForToken();
		given(orderQueryService.getMyOrder(1L, 10L)).willReturn(new OrderHistoryDetailResult(
			10L, ORDERED_AT, 10_000, "상품", 1, OrderHistoryStatus.PAID,
			new RefundSummaryResult(5_000, OrderRefundSummary.Status.SUCCEEDED),
			new RefundSummaryResult(10_000, OrderRefundSummary.Status.PENDING),
			List.of(new OrderItemResult(11L, 100L, "상품", 5_000, 2, 1))));

		mockMvc.perform(get("/orders/10").header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.orderId").value(10))
			.andExpect(jsonPath("$.data.orderedAt").value("2026-11-23T12:00:00+09:00"))
			.andExpect(jsonPath("$.data.totalPrice").value(10000))
			.andExpect(jsonPath("$.data.productName").value("상품"))
			.andExpect(jsonPath("$.data.itemCount").value(1))
			.andExpect(jsonPath("$.data.historyStatus").value("PAID"))
			.andExpect(jsonPath("$.data.cancelRefund.amount").value(5000))
			.andExpect(jsonPath("$.data.cancelRefund.status").value("SUCCEEDED"))
			.andExpect(jsonPath("$.data.rejectedRefund.amount").value(10000))
			.andExpect(jsonPath("$.data.rejectedRefund.status").value("PENDING"))
			.andExpect(jsonPath("$.data.items[0].orderItemId").value(11))
			.andExpect(jsonPath("$.data.items[0].productId").value(100))
			.andExpect(jsonPath("$.data.items[0].productName").value("상품"))
			.andExpect(jsonPath("$.data.items[0].unitPrice").value(5000))
			.andExpect(jsonPath("$.data.items[0].quantity").value(2))
			.andExpect(jsonPath("$.data.items[0].cancelledQuantity").value(1));
	}

	@DisplayName("주문 상세의 주문 번호가 양의 정수가 아니면 INVALID_REQUEST로 거절하고 조회하지 않는다")
	@ParameterizedTest(name = "orderId={0}")
	@ValueSource(strings = {"0", "-1", "abc", "1.5", "99999999999999999999"})
	void getMyOrder_whenOrderIdNotPositiveInteger_returnsInvalidRequest(String orderId) throws Exception {
		stubForToken();

		mockMvc.perform(get("/orders/" + orderId).header("Authorization", "Bearer access-token"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(orderQueryService).shouldHaveNoInteractions();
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

	@DisplayName("진행 중인 주문 조회는 주문 번호·주문 금액·주문 경로·품목과, 결제를 확인 중이면 그 결제 번호를 준다")
	@Test
	void getInProgressOrder_whenPendingPayment_returnsOrderWithPaymentNumber() throws Exception {
		stubForToken();
		given(orderQueryService.getInProgressOrder(1L)).willReturn(new InProgressOrderResult(
			new InProgressOrderDetailResult(10L, 10_000, OrderSource.CART, "pay-1",
				List.of(new InProgressOrderDetailResult.Item(100L, "상품", 5_000, 2)))));

		mockMvc.perform(get("/orders/in-progress").header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.order.orderId").value(10))
			.andExpect(jsonPath("$.data.order.totalPrice").value(10000))
			.andExpect(jsonPath("$.data.order.orderSource").value("CART"))
			.andExpect(jsonPath("$.data.order.pendingPaymentNumber").value("pay-1"))
			.andExpect(jsonPath("$.data.order.items[0].productId").value(100))
			.andExpect(jsonPath("$.data.order.items[0].productName").value("상품"))
			.andExpect(jsonPath("$.data.order.items[0].unitPrice").value(5000))
			.andExpect(jsonPath("$.data.order.items[0].quantity").value(2));
	}

	@DisplayName("결제를 확인 중이 아니면 진행 중인 주문 조회에 결제 번호 필드가 없다")
	@Test
	void getInProgressOrder_whenNoPendingPayment_omitsPaymentNumber() throws Exception {
		stubForToken();
		given(orderQueryService.getInProgressOrder(1L)).willReturn(new InProgressOrderResult(
			new InProgressOrderDetailResult(10L, 5_000, OrderSource.DIRECT, null,
				List.of(new InProgressOrderDetailResult.Item(100L, "상품", 5_000, 1)))));

		mockMvc.perform(get("/orders/in-progress").header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.order.orderId").value(10))
			.andExpect(jsonPath("$.data.order.pendingPaymentNumber").doesNotExist());
	}

	@DisplayName("진행 중인 주문이 없으면 200과 함께 order가 null이다")
	@Test
	void getInProgressOrder_whenNone_returnsNullOrder() throws Exception {
		stubForToken();
		given(orderQueryService.getInProgressOrder(1L)).willReturn(InProgressOrderResult.none());

		mockMvc.perform(get("/orders/in-progress").header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data", hasKey("order")))
			.andExpect(jsonPath("$.data.order", nullValue()));
	}

	@DisplayName("진행 중인 주문 조회가 처리하지 못하면 계약의 INTERNAL_ERROR로 답한다")
	@Test
	void getInProgressOrder_whenFailed_answersInternalError() throws Exception {
		stubForToken();
		given(orderQueryService.getInProgressOrder(1L)).willThrow(new IllegalStateException("조회 실패"));

		mockMvc.perform(get("/orders/in-progress").header("Authorization", "Bearer access-token"))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
	}

	@DisplayName("로그인하지 않은 진행 중인 주문 조회는 UNAUTHORIZED를 받고 조회하지 않는다")
	@Test
	void getInProgressOrder_whenNotLoggedIn_returnsUnauthorized() throws Exception {
		mockMvc.perform(get("/orders/in-progress"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(orderQueryService).shouldHaveNoInteractions();
	}

	@DisplayName("유효한 주문 생성 요청이면 본 금액·주문 경로·실린 순서의 품목을 유스케이스에 넘기고 201을 반환한다")
	@Test
	void createOrder_whenValidRequest_returnCreated() throws Exception {
		stubForToken();
		given(createOrderUseCase.createOrder(any(OrderCreateCommand.class)))
			.willReturn(OrderCreateResult.builder()
				.orderId(1L)
				.totalPrice(10000)
				.status(OrderStatus.INIT)
				.build());

		mockMvc.perform(createRequest("unique-key-1", """
				{"items": [{"productId": 2, "quantity": 1}, {"productId": 1, "quantity": 99}],
				 "expectedAmount": 3000000000, "orderSource": "CART"}
				"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.orderId").value(1))
			.andExpect(jsonPath("$.data.totalPrice").value(10000))
			.andExpect(jsonPath("$.data.status").value("INIT"));

		ArgumentCaptor<OrderCreateCommand> captor = ArgumentCaptor.forClass(OrderCreateCommand.class);
		then(createOrderUseCase).should().createOrder(captor.capture());
		OrderCreateCommand command = captor.getValue();
		assertThat(command.getMemberId()).isEqualTo(1L);
		assertThat(command.getIdempotencyKey()).isEqualTo("unique-key-1");
		assertThat(command.getExpectedAmount()).isEqualTo(3_000_000_000L);
		assertThat(command.getOrderSource()).isEqualTo(OrderSource.CART);
		assertThat(command.getItems())
			.extracting(OrderCreateItem::getProductId, OrderCreateItem::getQuantity)
			.containsExactly(tuple(2L, 1), tuple(1L, 99));
	}

	@DisplayName("주문 생성 본문이 입력 제약을 어기면 유스케이스에 닿지 않고 INVALID_REQUEST로 답한다")
	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', value = {
		"상품 목록 없음|{\"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"상품 목록 빈 배열|{\"items\": [], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"상품 null 원소|{\"items\": [null], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"같은 상품 두 줄|{\"items\": [{\"productId\": 1, \"quantity\": 1}, {\"productId\": 1, \"quantity\": 2}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"상품 번호 없음|{\"items\": [{\"quantity\": 1}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"상품 번호 0|{\"items\": [{\"productId\": 0, \"quantity\": 1}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"상품 번호 음수|{\"items\": [{\"productId\": -1, \"quantity\": 1}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"상품 번호 소수|{\"items\": [{\"productId\": 1.5, \"quantity\": 1}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"상품 번호 문자열|{\"items\": [{\"productId\": \"1\", \"quantity\": 1}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"수량 없음|{\"items\": [{\"productId\": 1}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"수량 0|{\"items\": [{\"productId\": 1, \"quantity\": 0}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"수량 100|{\"items\": [{\"productId\": 1, \"quantity\": 100}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"수량 소수|{\"items\": [{\"productId\": 1, \"quantity\": 1.5}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"수량 문자열|{\"items\": [{\"productId\": 1, \"quantity\": \"1\"}], \"expectedAmount\": 1000, \"orderSource\": \"DIRECT\"}",
		"본 금액 없음|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"orderSource\": \"DIRECT\"}",
		"본 금액 0|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": 0, \"orderSource\": \"DIRECT\"}",
		"본 금액 음수|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": -1, \"orderSource\": \"DIRECT\"}",
		"본 금액 소수|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": 1000.5, \"orderSource\": \"DIRECT\"}",
		"본 금액 문자열|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": \"1000\", \"orderSource\": \"DIRECT\"}",
		"본 금액 64비트 초과|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": 9223372036854775808, \"orderSource\": \"DIRECT\"}",
		"주문 경로 없음|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": 1000}",
		"주문 경로 모르는 값|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": 1000, \"orderSource\": \"SHOP\"}",
		"주문 경로 소문자|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": 1000, \"orderSource\": \"cart\"}",
		"주문 경로 순번|{\"items\": [{\"productId\": 1, \"quantity\": 1}], \"expectedAmount\": 1000, \"orderSource\": 0}"
	})
	void createOrder_whenBodyBreaksInputConstraint_returnInvalidRequest(String description, String body)
		throws Exception {
		stubForToken();

		mockMvc.perform(createRequest("create-key-input", body))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(createOrderUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("Idempotency-Key가 없거나 1~64자가 아니면 유스케이스에 닿지 않고 INVALID_REQUEST로 답한다")
	@ParameterizedTest(name = "[{index}] 길이 {0}")
	@NullSource
	@ValueSource(ints = {0, 65})
	void createOrder_whenIdempotencyKeyBreaksInputConstraint_returnInvalidRequest(Integer keyLength)
		throws Exception {
		stubForToken();
		MockHttpServletRequestBuilder request = post("/orders")
			.header("Authorization", "Bearer access-token")
			.contentType(MediaType.APPLICATION_JSON)
			.content(VALID_CREATE_BODY);
		if (keyLength != null) {
			request.header("Idempotency-Key", "k".repeat(keyLength));
		}

		mockMvc.perform(request)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(createOrderUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("1자와 64자인 Idempotency-Key는 받아들인다")
	@ParameterizedTest(name = "길이 {0}")
	@ValueSource(ints = {1, 64})
	void createOrder_whenIdempotencyKeyAtBounds_passesToUseCase(int keyLength) throws Exception {
		stubForToken();
		given(createOrderUseCase.createOrder(any(OrderCreateCommand.class)))
			.willReturn(OrderCreateResult.builder().orderId(1L).totalPrice(1000).status(OrderStatus.INIT).build());

		mockMvc.perform(createRequest("k".repeat(keyLength), VALID_CREATE_BODY))
			.andExpect(status().isCreated());
	}

	@DisplayName("로그인하지 않은 주문 생성은 본문이 잘못돼도 UNAUTHORIZED를 받고 유스케이스에 닿지 않는다")
	@Test
	void createOrder_whenNotLoggedIn_returnsUnauthorized() throws Exception {
		mockMvc.perform(post("/orders")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"items\": []}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(createOrderUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("주문 생성의 거부는 계약의 오류 코드와 상태로 답한다")
	@ParameterizedTest(name = "{0}")
	@CsvSource({
		"ORDER_IDEMPOTENCY_KEY_CONFLICT, 409, ORDER_IDEMPOTENCY_KEY_CONFLICT",
		"ORDER_PRODUCT_NOT_ORDERABLE, 409, ORDER_PRODUCT_NOT_ORDERABLE",
		"ORDER_OUT_OF_STOCK, 409, ORDER_OUT_OF_STOCK",
		"ORDER_AMOUNT_CHANGED, 409, ORDER_AMOUNT_CHANGED",
		"ORDER_AMOUNT_OVERFLOW, 500, INTERNAL_ERROR"
	})
	void createOrder_whenRejected_answersContractCode(OrderErrorCode errorCode, int httpStatus, String code)
		throws Exception {
		stubForToken();
		given(createOrderUseCase.createOrder(any(OrderCreateCommand.class))).willThrow(new OrderException(errorCode));

		mockMvc.perform(createRequest("create-key-rejected", VALID_CREATE_BODY))
			.andExpect(status().is(httpStatus))
			.andExpect(jsonPath("$.code").value(code));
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

	@DisplayName("기존 주문 포기는 로그인한 회원과 주문 번호로 유스케이스를 불러 주문 번호와 취소 상태를 돌려준다")
	@Test
	void abandonOrder_whenValidRequest_returnsCanceledOrder() throws Exception {
		stubForToken();
		given(abandonOrderUseCase.abandon(1L, 7L)).willReturn(new OrderAbandonResult(7L, OrderStatus.CANCELED));

		mockMvc.perform(post("/orders/7/abandon").header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.orderId").value(7))
			.andExpect(jsonPath("$.data.status").value("CANCELED"));
	}

	@DisplayName("포기 경로의 주문 번호가 양의 정수가 아니면 주문을 찾지 않고 INVALID_REQUEST로 답한다")
	@ParameterizedTest(name = "orderId={0}")
	@ValueSource(strings = {"0", "-1", "abc", "1.5", "99999999999999999999"})
	void abandonOrder_whenOrderIdNotPositiveInteger_returnsInvalidRequest(String orderId) throws Exception {
		stubForToken();

		mockMvc.perform(post("/orders/" + orderId + "/abandon").header("Authorization", "Bearer access-token"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(abandonOrderUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("로그인하지 않은 포기는 주문 번호가 잘못돼도 UNAUTHORIZED를 받고 유스케이스에 닿지 않는다")
	@ParameterizedTest(name = "orderId={0}")
	@ValueSource(strings = {"1", "0"})
	void abandonOrder_whenNotLoggedIn_returnsUnauthorized(String orderId) throws Exception {
		mockMvc.perform(post("/orders/" + orderId + "/abandon"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(abandonOrderUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("포기의 거부는 계약의 오류 코드와 상태로 답한다")
	@ParameterizedTest(name = "{0}")
	@CsvSource({
		"ORDER_NOT_FOUND, 404, ORDER_NOT_FOUND",
		"ABANDON_ORDER_ALREADY_PAID, 409, ORDER_ALREADY_PAID",
		"ABANDON_PAYMENT_RESULT_PENDING, 409, PAYMENT_RESULT_PENDING",
		"ABANDON_CONTENTION_EXHAUSTED, 500, INTERNAL_ERROR"
	})
	void abandonOrder_whenRejected_answersContractCode(OrderErrorCode errorCode, int httpStatus, String code)
		throws Exception {
		stubForToken();
		given(abandonOrderUseCase.abandon(anyLong(), anyLong())).willThrow(new OrderException(errorCode));

		mockMvc.perform(post("/orders/1/abandon").header("Authorization", "Bearer access-token"))
			.andExpect(status().is(httpStatus))
			.andExpect(jsonPath("$.code").value(code));
	}

	private static MockHttpServletRequestBuilder createRequest(String idempotencyKey, String body) {
		return post("/orders")
			.header("Authorization", "Bearer access-token")
			.header("Idempotency-Key", idempotencyKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body);
	}

	private void stubForToken() {
		given(tokenValidator.validate("access-token"))
			.willReturn(new AuthenticationContext(1L, Role.ROLE_USER));
	}
}
