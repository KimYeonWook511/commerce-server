package com.commerce.stock.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.times;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigInteger;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.stream.Stream;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.common.security.Role;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.filter.TokenAuthenticationFilter;
import com.commerce.common.security.interceptor.AuthorizationInterceptor;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.resolver.AuthenticatedMemberIdArgumentResolver;
import com.commerce.stock.application.dto.StockChangeCommand;
import com.commerce.stock.application.dto.StockChangeResult;
import com.commerce.stock.application.dto.StockHistoryPageResult;
import com.commerce.stock.application.dto.StockHistoryResult;
import com.commerce.stock.application.dto.StockResult;
import com.commerce.stock.application.service.AdminStockService;
import com.commerce.stock.application.usecase.ChangeStockUseCase;
import com.commerce.stock.domain.StockChangeReason;
import com.commerce.stock.domain.exception.StockErrorCode;
import com.commerce.stock.domain.exception.StockException;

@WebMvcTest(AdminStockController.class)
@AutoConfigureMockMvc(addFilters = true)
@ActiveProfiles("test")
@Import({
	SecurityWebMvcConfig.class,
	AuthenticatedMemberIdArgumentResolver.class,
	AuthorizationInterceptor.class,
	TokenAuthenticationFilter.class
})
class AdminStockControllerTest {

	private static final String INCREASE = "/admin/products/1/stock/increase";
	private static final String DECREASE = "/admin/products/1/stock/decrease";
	private static final String KEY_HEADER = "Idempotency-Key";
	private static final String VALID_INCREASE = """
		{"reason": "INBOUND", "quantity": 10}
		""";

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private AdminStockService adminStockService;

	@MockitoBean
	private ChangeStockUseCase changeStockUseCase;

	@MockitoBean
	private TokenValidator tokenValidator;

	// ── 응답 모양 ─────────────────────────────────────────────

	@DisplayName("재고 조회는 상품 번호, 재고 수량, 품절로 보이는지를 준다")
	@Test
	void getStock_whenAdminRequest_returnsThreeValues() throws Exception {
		stubForToken(Role.ROLE_ADMIN);
		given(adminStockService.getStock(1L)).willReturn(new StockResult(1L, 7, false));

		perform(get("/admin/products/1/stock"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(3)))
			.andExpect(jsonPath("$.data.productId").value(1))
			.andExpect(jsonPath("$.data.stockQuantity").value(7))
			.andExpect(jsonPath("$.data.soldOut").value(false));
	}

	@DisplayName("늘리기는 양수, 줄이기는 음수의 바뀐 수량과 다듬은 메모로 넘기고 바뀐 뒤 재고 수량만 준다")
	@Test
	void changeStock_whenAdminRequest_passesSignedQuantityAndReturnsStockQuantity() throws Exception {
		stubForToken(Role.ROLE_ADMIN);
		given(changeStockUseCase.change(any())).willReturn(new StockChangeResult(15));

		change(INCREASE, "key-1", """
			{"reason": "INBOUND", "quantity": 10, "memo": "  restock  "}
			""")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(1)))
			.andExpect(jsonPath("$.data.stockQuantity").value(15));
		change(DECREASE, "key-2", """
			{"reason": "DISPOSAL", "quantity": 4}
			""")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(1)))
			.andExpect(jsonPath("$.data.stockQuantity").value(15));

		assertThat(changeCommands(2)).containsExactly(
			new StockChangeCommand(1L, "key-1", 1L, 10, StockChangeReason.INBOUND, "restock"),
			new StockChangeCommand(1L, "key-2", 1L, -4, StockChangeReason.DISPOSAL, null));
	}

	@DisplayName("이력 조회는 줄마다 일곱 값을 주고, 운영자 줄은 주문 번호가, 주문 줄은 메모와 운영자가 null이다")
	@Test
	void getStockHistories_whenAdminRequest_returnsPageWithNulls() throws Exception {
		stubForToken(Role.ROLE_ADMIN);
		given(adminStockService.getHistories(1L, BigInteger.TWO)).willReturn(new StockHistoryPageResult(22, 2, List.of(
			new StockHistoryResult(OffsetDateTime.parse("2026-12-23T10:00:01.123456+09:00"), -2, 8,
				StockChangeReason.ORDER_CREATED, null, null, 100L),
			new StockHistoryResult(OffsetDateTime.parse("2026-12-23T10:00:00+09:00"), 10, 10,
				StockChangeReason.INBOUND, "restock", new StockHistoryResult.Operator(5L, "admin"), null))));

		perform(get("/admin/products/1/stock/histories").param("page", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(3)))
			.andExpect(jsonPath("$.data.totalCount").value(22))
			.andExpect(jsonPath("$.data.totalPages").value(2))
			.andExpect(jsonPath("$.data.histories", Matchers.hasSize(2)))
			.andExpect(jsonPath("$.data.histories[0]", Matchers.aMapWithSize(7)))
			.andExpect(jsonPath("$.data.histories[0].changedAt").value("2026-12-23T10:00:01+09:00"))
			.andExpect(jsonPath("$.data.histories[0].changeQuantity").value(-2))
			.andExpect(jsonPath("$.data.histories[0].stockQuantity").value(8))
			.andExpect(jsonPath("$.data.histories[0].reason").value("ORDER_CREATED"))
			.andExpect(jsonPath("$.data.histories[0].memo").value(Matchers.nullValue()))
			.andExpect(jsonPath("$.data.histories[0].operator").value(Matchers.nullValue()))
			.andExpect(jsonPath("$.data.histories[0].orderId").value(100))
			.andExpect(jsonPath("$.data.histories[1]", Matchers.aMapWithSize(7)))
			.andExpect(jsonPath("$.data.histories[1].memo").value("restock"))
			.andExpect(jsonPath("$.data.histories[1].operator", Matchers.aMapWithSize(2)))
			.andExpect(jsonPath("$.data.histories[1].operator.memberId").value(5))
			.andExpect(jsonPath("$.data.histories[1].operator.username").value("admin"))
			.andExpect(jsonPath("$.data.histories[1].orderId").value(Matchers.nullValue()));
	}

	@DisplayName("늘리기·줄이기의 거부는 계약의 상태 코드와 오류 코드로 답하고 data는 null이다")
	@ParameterizedTest(name = "{0}")
	@CsvSource({
		"STOCK_NOT_ENOUGH, 409, STOCK_NOT_ENOUGH",
		"STOCK_LIMIT_EXCEEDED, 409, STOCK_LIMIT_EXCEEDED",
		"STOCK_IDEMPOTENCY_KEY_CONFLICT, 409, STOCK_IDEMPOTENCY_KEY_CONFLICT",
		"STOCK_CONTENTION_EXHAUSTED, 500, INTERNAL_ERROR",
		"STOCK_NOT_FOUND, 500, INTERNAL_ERROR"
	})
	void changeStock_whenRejected_returnsContractCode(StockErrorCode errorCode, int expectedStatus, String expectedCode)
		throws Exception {
		stubForToken(Role.ROLE_ADMIN);
		given(changeStockUseCase.change(any())).willThrow(new StockException(errorCode));

		change(INCREASE, "key", VALID_INCREASE)
			.andExpect(status().is(expectedStatus))
			.andExpect(jsonPath("$.code").value(expectedCode))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));
	}

	// ── 입력 제약 ─────────────────────────────────────────────

	@DisplayName("변경 수량이 1~10,000인 JSON 정수가 아니거나 빠지면 data.quantity와 함께 거부한다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {
		"{\"reason\": \"ADJUSTMENT\"}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": null}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 0}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": -1}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 10001}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 1.5}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 1.0}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": \"2\"}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 3000000000}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 4294967297}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 18446744073709551617}"
	})
	void changeStock_whenQuantityInvalid_returnsInvalidRequest(String body) throws Exception {
		assertInvalidOnBothChanges(body, "quantity");
	}

	@DisplayName("메모가 앞뒤 공백을 떼고 101자이거나 문자열도 null도 아니면 data.memo와 함께 거부한다")
	@ParameterizedTest(name = "[{index}]")
	@MethodSource("invalidMemos")
	void changeStock_whenMemoInvalid_returnsInvalidRequest(String memo) throws Exception {
		assertInvalidOnBothChanges("{\"reason\": \"ADJUSTMENT\", \"quantity\": 1, \"memo\": " + memo + "}", "memo");
	}

	static Stream<String> invalidMemos() {
		return Stream.of("\"" + "m".repeat(101) + "\"", "1", "true", "[]", "{}");
	}

	@DisplayName("그 동작에 쓸 수 없는 사유, 주문 사유, 모르는 사유, 빠진 사유는 data.reason과 함께 거부한다")
	@ParameterizedTest(name = "{0} {1}")
	@CsvSource(delimiter = '|', value = {
		"increase|\"DISPOSAL\"", "decrease|\"INBOUND\"",
		"increase|\"ORDER_CREATED\"", "increase|\"ORDER_EXPIRED\"",
		"increase|\"ORDER_ABANDONED\"", "increase|\"ORDER_CANCELED\"",
		"decrease|\"ORDER_CREATED\"", "decrease|\"ORDER_EXPIRED\"",
		"decrease|\"ORDER_ABANDONED\"", "decrease|\"ORDER_CANCELED\"",
		"increase|\"UNKNOWN\"", "increase|\"inbound\"", "increase|\" INBOUND\"", "increase|\"\"",
		"increase|0", "increase|null", "decrease|null"
	})
	void changeStock_whenReasonInvalid_returnsInvalidRequest(String action, String reason) throws Exception {
		stubForToken(Role.ROLE_ADMIN);

		assertInvalid(change("/admin/products/1/stock/" + action, "key",
			"{\"reason\": " + reason + ", \"quantity\": 1}"), "reason");
		assertInvalid(change("/admin/products/1/stock/" + action, "key", "{\"quantity\": 1}"), "reason");
	}

	@DisplayName("재고 멱등 키가 없거나 비었거나 65자면 data의 Idempotency-Key와 함께 거부한다")
	@Test
	void changeStock_whenIdempotencyKeyInvalid_returnsInvalidRequest() throws Exception {
		stubForToken(Role.ROLE_ADMIN);

		for (String path : List.of(INCREASE, DECREASE)) {
			for (String key : new String[] {null, "", "k".repeat(65)}) {
				assertInvalid(change(path, key, """
					{"reason": "ADJUSTMENT", "quantity": 1}
					"""), KEY_HEADER);
			}
		}
	}

	@DisplayName("사유·변경 수량·메모가 틀리고 재고 멱등 키가 없으면 data에 넷이 모두 있다")
	@Test
	void changeStock_whenEverythingInvalid_returnsAllFields() throws Exception {
		stubForToken(Role.ROLE_ADMIN);

		change(INCREASE, null, """
			{"reason": "DISPOSAL", "quantity": 0, "memo": 1}
			""")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(4)))
			.andExpect(jsonPath("$.data.reason").isString())
			.andExpect(jsonPath("$.data.quantity").isString())
			.andExpect(jsonPath("$.data.memo").isString())
			.andExpect(jsonPath("$.data['Idempotency-Key']").isString());

		then(changeStockUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("본문이 JSON 객체가 아니면 재고 멱등 키가 없어도 data가 null인 INVALID_REQUEST다")
	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = {"", "[]", "null", "1", "\"INBOUND\"", "{"})
	void changeStock_whenBodyIsNotObject_returnsInvalidRequestWithoutData(String body) throws Exception {
		stubForToken(Role.ROLE_ADMIN);

		change(INCREASE, null, body)
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));

		then(changeStockUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("경계의 변경 수량·메모·재고 멱등 키와 두 동작의 조정을 받아들이고, 공백뿐이거나 null인 메모는 없는 메모로 넘긴다")
	@Test
	void changeStock_whenValuesAtBoundary_accepts() throws Exception {
		stubForToken(Role.ROLE_ADMIN);
		given(changeStockUseCase.change(any())).willReturn(new StockChangeResult(1));
		String longestKey = "k".repeat(64);
		String longestMemo = "m".repeat(100);

		change(INCREASE, longestKey, "{\"reason\": \"ADJUSTMENT\", \"quantity\": 1, \"memo\": \"  %s  \"}"
			.formatted(longestMemo)).andExpect(status().isOk());
		change(DECREASE, "k", """
			{"reason": "ADJUSTMENT", "quantity": 10000, "memo": "   "}
			""").andExpect(status().isOk());
		change(INCREASE, "k", """
			{"reason": "INBOUND", "quantity": 1, "memo": null}
			""").andExpect(status().isOk());

		assertThat(changeCommands(3)).containsExactly(
			new StockChangeCommand(1L, longestKey, 1L, 1, StockChangeReason.ADJUSTMENT, longestMemo),
			new StockChangeCommand(1L, "k", 1L, -10_000, StockChangeReason.ADJUSTMENT, null),
			new StockChangeCommand(1L, "k", 1L, 1, StockChangeReason.INBOUND, null));
	}

	// ── 경로와 페이지 번호 ─────────────────────────────────────────────

	@DisplayName("틀린 상품 번호는 조회에서는 PRODUCT_NOT_FOUND이고, 늘리기에서는 재고 멱등 키를 먼저 보도록 null로 넘긴다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"abc", "0", "-1", "1.5", "+1", "9223372036854775808"})
	void anyRequest_whenPathIsNotProductId_handlesAsMissingProduct(String productId) throws Exception {
		stubForToken(Role.ROLE_ADMIN);
		given(changeStockUseCase.change(any())).willReturn(new StockChangeResult(1));
		String path = "/admin/products/" + productId + "/stock";

		for (String read : List.of(path, path + "/histories", path + "/histories?page=0")) {
			perform(get(read))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"));
		}
		then(adminStockService).shouldHaveNoInteractions();

		change(path + "/increase", "key", VALID_INCREASE);
		assertThat(changeCommands(1).get(0).productId()).isNull();
	}

	@DisplayName("페이지 번호가 없으면 1, 64비트를 넘으면 그 값, 틀렸으면 상품을 먼저 보도록 null로 넘긴다")
	@Test
	void getStockHistories_whenPageGiven_passesReadPage() throws Exception {
		stubForToken(Role.ROLE_ADMIN);

		perform(get("/admin/products/1/stock/histories"));
		perform(get("/admin/products/1/stock/histories").param("page", "18446744073709551617"));
		for (String page : List.of("0", "-1", "1.5", "abc", "")) {
			perform(get("/admin/products/1/stock/histories").param("page", page));
		}

		ArgumentCaptor<BigInteger> pages = ArgumentCaptor.forClass(BigInteger.class);
		then(adminStockService).should(times(7)).getHistories(any(), pages.capture());
		assertThat(pages.getAllValues()).containsExactly(
			BigInteger.ONE, new BigInteger("18446744073709551617"), null, null, null, null, null);
	}

	// ── 로그인과 권한 ─────────────────────────────────────────────

	@DisplayName("로그인하지 않으면 네 요청 모두 틀린 값을 보내도 UNAUTHORIZED이고 서비스를 부르지 않는다")
	@Test
	void anyRequest_whenNotLoggedIn_returnsUnauthorized() throws Exception {
		for (MockHttpServletRequestBuilder request : allRequests()) {
			mockMvc.perform(request)
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
		}
		assertNoServiceCalled();
	}

	@DisplayName("운영자가 아닌 회원이면 상품 번호나 값이 틀렸어도 네 요청 모두 FORBIDDEN이고 서비스를 부르지 않는다")
	@Test
	void anyRequest_whenNotOperator_returnsForbidden() throws Exception {
		stubForToken(Role.ROLE_USER);

		for (MockHttpServletRequestBuilder request : allRequests()) {
			perform(request)
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"))
				.andExpect(jsonPath("$.data").value(Matchers.nullValue()));
		}
		assertNoServiceCalled();
	}

	/** 맞는 값과 틀린 값(경로, 본문, 재고 멱등 키, 페이지 번호)의 네 요청 */
	private static List<MockHttpServletRequestBuilder> allRequests() {
		return List.of(
			get("/admin/products/1/stock"),
			get("/admin/products/abc/stock"),
			get("/admin/products/1/stock/histories"),
			get("/admin/products/abc/stock/histories").param("page", "0"),
			changeRequest(INCREASE, "key", VALID_INCREASE),
			changeRequest("/admin/products/abc/stock/increase", null, "{}"),
			changeRequest(DECREASE, "key", "{\"reason\": \"DISPOSAL\", \"quantity\": 1}"),
			changeRequest("/admin/products/abc/stock/decrease", null, "[]"));
	}

	private void assertNoServiceCalled() {
		then(adminStockService).shouldHaveNoInteractions();
		then(changeStockUseCase).shouldHaveNoInteractions();
	}

	// ── 헬퍼 ─────────────────────────────────────────────

	private void assertInvalidOnBothChanges(String body, String field) throws Exception {
		stubForToken(Role.ROLE_ADMIN);
		assertInvalid(change(INCREASE, "key", body), field);
		assertInvalid(change(DECREASE, "key", body), field);
	}

	private void assertInvalid(ResultActions result, String field) throws Exception {
		result.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(1)))
			.andExpect(jsonPath("$.data['" + field + "']").isString());
		then(changeStockUseCase).shouldHaveNoInteractions();
	}

	private List<StockChangeCommand> changeCommands(int count) {
		ArgumentCaptor<StockChangeCommand> commands = ArgumentCaptor.forClass(StockChangeCommand.class);
		then(changeStockUseCase).should(times(count)).change(commands.capture());
		return commands.getAllValues();
	}

	private ResultActions change(String path, String idempotencyKey, String body) throws Exception {
		return perform(changeRequest(path, idempotencyKey, body));
	}

	private static MockHttpServletRequestBuilder changeRequest(String path, String idempotencyKey, String body) {
		MockHttpServletRequestBuilder request = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
		return idempotencyKey == null ? request : request.header(KEY_HEADER, idempotencyKey);
	}

	private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request.header("Authorization", "Bearer access-token"));
	}

	private void stubForToken(Role role) {
		given(tokenValidator.validate("access-token")).willReturn(new AuthenticationContext(1L, role));
	}
}
