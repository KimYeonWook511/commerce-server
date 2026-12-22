package com.commerce.cart.presentation.http;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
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

import com.commerce.cart.application.dto.CartItemCountResult;
import com.commerce.cart.application.dto.CartItemResult;
import com.commerce.cart.application.dto.CartItemSummaryResult;
import com.commerce.cart.application.dto.CartResult;
import com.commerce.cart.application.service.CartService;
import com.commerce.cart.application.usecase.AddCartItemUseCase;
import com.commerce.cart.application.usecase.RemoveCartItemsUseCase;
import com.commerce.cart.application.usecase.UpdateCartItemQuantityUseCase;
import com.commerce.cart.domain.CartItemAvailability;
import com.commerce.cart.domain.exception.CartErrorCode;
import com.commerce.cart.domain.exception.CartException;
import com.commerce.common.security.Role;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.filter.TokenAuthenticationFilter;
import com.commerce.common.security.interceptor.AuthorizationInterceptor;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.resolver.AuthenticatedMemberIdArgumentResolver;

@WebMvcTest(CartController.class)
@AutoConfigureMockMvc(addFilters = true)
@ActiveProfiles("test")
@Import({
	SecurityWebMvcConfig.class,
	AuthenticatedMemberIdArgumentResolver.class,
	AuthorizationInterceptor.class,
	TokenAuthenticationFilter.class
})
class CartControllerTest {

	private static final Long MEMBER_ID = 1L;

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private AddCartItemUseCase addCartItemUseCase;

	@MockitoBean
	private CartService cartService;

	@MockitoBean
	private UpdateCartItemQuantityUseCase updateCartItemQuantityUseCase;

	@MockitoBean
	private RemoveCartItemsUseCase removeCartItemsUseCase;

	@MockitoBean
	private TokenValidator tokenValidator;

	// ── 담기 ──

	@DisplayName("담기는 201이고 상품 번호, 담은 뒤의 수량, 장바구니 상품 수를 준다")
	@Test
	void addCartItem_whenValid_returnsCreatedWithQuantityAndItemCount() throws Exception {
		given(addCartItemUseCase.add(any())).willReturn(
			CartItemSummaryResult.builder().productId(123L).quantity(5).itemCount(3).build());

		add("""
			{"productId": 123, "quantity": 2}
			""")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.length()").value(3))
			.andExpect(jsonPath("$.data.productId").value(123))
			.andExpect(jsonPath("$.data.quantity").value(5))
			.andExpect(jsonPath("$.data.itemCount").value(3));

		then(addCartItemUseCase).should().add(argThat(command -> command.getMemberId().equals(MEMBER_ID)
			&& command.getProductId().equals(123L) && command.getQuantity() == 2));
	}

	@DisplayName("담기의 상품 번호나 수량이 빠졌거나 정수로 적은 값이 아니면 INVALID_REQUEST이고, 틀린 필드마다 사유가 있다")
	@ParameterizedTest(name = "{0} → {1}")
	@MethodSource("malformedAddBodies")
	void addCartItem_whenMalformed_returnsInvalidRequestWithReasons(String body, List<String> invalidFields)
		throws Exception {
		assertInvalidFields(add(body), invalidFields);

		then(addCartItemUseCase).shouldHaveNoInteractions();
	}

	private static Stream<Arguments> malformedAddBodies() {
		List<String> notIntegers = List.of("null", "1.5", "1.0", "\"2\"", "true", "[1]");
		return Stream.of(
			Stream.of(
				arguments("{}", List.of("productId", "quantity")),
				arguments("{\"quantity\": 2}", List.of("productId")),
				arguments("{\"productId\": 1}", List.of("quantity")),
				arguments("{\"productId\": \"1\", \"quantity\": 1.5}", List.of("productId", "quantity"))
			),
			Stream.concat(notIntegers.stream(), Stream.of("0", "-1"))
				.map(value -> arguments("{\"productId\": %s, \"quantity\": 2}".formatted(value), List.of("productId"))),
			notIntegers.stream()
				.map(value -> arguments("{\"productId\": 1, \"quantity\": %s}".formatted(value), List.of("quantity")))
		).flatMap(arguments -> arguments);
	}

	@DisplayName("담기의 본문이 JSON 객체가 아니면 INVALID_REQUEST이고 data는 null이다")
	@ParameterizedTest
	@ValueSource(strings = {"[]", "1", "null", "\"text\"", "{", ""})
	void addCartItem_whenBodyNotObject_returnsInvalidRequestWithoutData(String body) throws Exception {
		assertInvalidWithoutData(add(body));

		then(addCartItemUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("담기의 수량이 1~99 밖이면 int나 64비트를 넘는 수도 CART_QUANTITY_OUT_OF_RANGE다")
	@ParameterizedTest
	@ValueSource(strings = {"0", "100", "-1", "2147483648", "4294967298", "18446744073709551618"})
	void addCartItem_whenQuantityOutOfRange_returnsQuantityOutOfRange(String quantity) throws Exception {
		assertError(add("{\"productId\": 1, \"quantity\": %s}".formatted(quantity)), 400, "CART_QUANTITY_OUT_OF_RANGE");

		then(addCartItemUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("담기에서 틀린 것이 겹치면 형식, 수량 범위, 상품 번호 순으로 먼저 걸린 것으로 답한다")
	@Test
	void addCartItem_whenSeveralViolations_answersFirstInOrder() throws Exception {
		assertInvalidFields(add("{\"quantity\": 0}"), List.of("productId"));
		assertError(add("{\"productId\": 9223372036854775808, \"quantity\": 0}"), 400, "CART_QUANTITY_OUT_OF_RANGE");
		assertError(add("{\"productId\": 9223372036854775808, \"quantity\": 1}"), 409, "CART_PRODUCT_NOT_FOR_SALE");

		then(addCartItemUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("담기의 거부는 계약의 오류 코드와 상태로 답하고, 경합에 모두 진 것은 INTERNAL_ERROR다")
	@ParameterizedTest
	@CsvSource({
		"CART_QUANTITY_OUT_OF_RANGE, 400, CART_QUANTITY_OUT_OF_RANGE",
		"CART_PRODUCT_NOT_FOR_SALE, 409, CART_PRODUCT_NOT_FOR_SALE",
		"CART_PRODUCT_SOLD_OUT, 409, CART_PRODUCT_SOLD_OUT",
		"CART_FULL, 409, CART_FULL",
		"CART_CONTENTION_EXHAUSTED, 500, INTERNAL_ERROR"
	})
	void addCartItem_whenRejected_returnsContractError(CartErrorCode errorCode, int status, String code)
		throws Exception {
		given(addCartItemUseCase.add(any())).willThrow(new CartException(errorCode));

		assertError(add("{\"productId\": 1, \"quantity\": 2}"), status, code);
	}

	// ── 조회 ──

	@DisplayName("내 장바구니 조회는 상품마다 여덟 필드와 장바구니 상품 수를 주고 합계는 주지 않는다")
	@Test
	void getMyCart_whenAuthenticated_returnsEightFieldsAndItemCountWithoutTotal() throws Exception {
		stubForToken();
		given(cartService.getMyCart(MEMBER_ID)).willReturn(new CartResult(List.of(CartItemResult.builder()
			.productId(10L)
			.name("shirt")
			.imageUrl("https://example.com/shirt.png")
			.price(1000)
			.quantity(5)
			.lineAmount(5000L)
			.availability(CartItemAvailability.INSUFFICIENT_STOCK)
			.stockQuantity(3)
			.build())));

		mockMvc.perform(get("/cart")
				.header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.length()").value(2))
			.andExpect(jsonPath("$.data.itemCount").value(1))
			.andExpect(jsonPath("$.data.totalAmount").doesNotHaveJsonPath())
			.andExpect(jsonPath("$.data.items.length()").value(1))
			.andExpect(jsonPath("$.data.items[0].length()").value(8))
			.andExpect(jsonPath("$.data.items[0].productId").value(10))
			.andExpect(jsonPath("$.data.items[0].name").value("shirt"))
			.andExpect(jsonPath("$.data.items[0].imageUrl").value("https://example.com/shirt.png"))
			.andExpect(jsonPath("$.data.items[0].price").value(1000))
			.andExpect(jsonPath("$.data.items[0].quantity").value(5))
			.andExpect(jsonPath("$.data.items[0].lineAmount").value(5000))
			.andExpect(jsonPath("$.data.items[0].availability").value("INSUFFICIENT_STOCK"))
			.andExpect(jsonPath("$.data.items[0].stockQuantity").value(3));
	}

	@DisplayName("값이 없는 필드도 빠지지 않고 null로 온다")
	@Test
	void getMyCart_whenItemDiscontinued_returnsAbsentValuesAsNull() throws Exception {
		stubForToken();
		given(cartService.getMyCart(MEMBER_ID)).willReturn(new CartResult(List.of(CartItemResult.builder()
			.productId(10L)
			.name("shirt")
			.quantity(2)
			.availability(CartItemAvailability.DISCONTINUED)
			.build())));

		mockMvc.perform(get("/cart")
				.header("Authorization", "Bearer access-token"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.items[0].length()").value(8))
			.andExpect(jsonPath("$.data.items[0].availability").value("DISCONTINUED"))
			.andExpect(jsonPath("$.data.items[0].imageUrl").value(nullValue()))
			.andExpect(jsonPath("$.data.items[0].price").value(nullValue()))
			.andExpect(jsonPath("$.data.items[0].lineAmount").value(nullValue()))
			.andExpect(jsonPath("$.data.items[0].stockQuantity").value(nullValue()));
	}

	@DisplayName("로그인하지 않은 장바구니 조회는 UNAUTHORIZED를 받고 조회하지 않는다")
	@Test
	void getMyCart_whenNotLoggedIn_returnsUnauthorized() throws Exception {
		mockMvc.perform(get("/cart"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(cartService).shouldHaveNoInteractions();
	}

	// ── 수량 변경 ──

	@DisplayName("수량 변경은 200이고 상품 번호, 바뀐 수량, 장바구니 상품 수를 준다")
	@Test
	void updateCartItemQuantity_whenValid_returnsQuantityAndItemCount() throws Exception {
		given(updateCartItemQuantityUseCase.update(MEMBER_ID, 123L, 5)).willReturn(
			CartItemSummaryResult.builder().productId(123L).quantity(5).itemCount(3).build());

		update("123", "{\"quantity\": 5}")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.length()").value(3))
			.andExpect(jsonPath("$.data.productId").value(123))
			.andExpect(jsonPath("$.data.quantity").value(5))
			.andExpect(jsonPath("$.data.itemCount").value(3));
	}

	@DisplayName("바꿀 수량이 빠졌거나 정수로 적은 값이 아니면 INVALID_REQUEST이고 수량의 사유가 있다")
	@ParameterizedTest
	@ValueSource(strings = {
		"{}", "{\"quantity\": null}", "{\"quantity\": 1.5}", "{\"quantity\": 1.0}", "{\"quantity\": \"2\"}"
	})
	void updateCartItemQuantity_whenMalformed_returnsInvalidRequestWithReason(String body) throws Exception {
		assertInvalidFields(update("123", body), List.of("quantity"));

		then(updateCartItemQuantityUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("수량 변경의 본문이 JSON 객체가 아니면 INVALID_REQUEST이고 data는 null이다")
	@ParameterizedTest
	@ValueSource(strings = {"[]", "1", "null", ""})
	void updateCartItemQuantity_whenBodyNotObject_returnsInvalidRequestWithoutData(String body) throws Exception {
		assertInvalidWithoutData(update("123", body));

		then(updateCartItemQuantityUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("바꿀 수량이 1~99 밖이면 int나 64비트를 넘는 수도 CART_QUANTITY_OUT_OF_RANGE다")
	@ParameterizedTest
	@ValueSource(strings = {"0", "100", "-1", "2147483648", "4294967298", "18446744073709551618"})
	void updateCartItemQuantity_whenOutOfRange_returnsQuantityOutOfRange(String quantity) throws Exception {
		assertError(update("123", "{\"quantity\": %s}".formatted(quantity)), 400, "CART_QUANTITY_OUT_OF_RANGE");

		then(updateCartItemQuantityUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("경로의 상품 번호가 64비트 안의 양의 정수가 아니면 장바구니에 없는 상품으로 답하되, 수량이 틀렸으면 수량으로 답한다")
	@ParameterizedTest
	@ValueSource(strings = {"abc", "0", "-1", "1.5", "+1", "１", "9223372036854775808"})
	void updateCartItemQuantity_whenPathNotProductId_returnsItemNotFoundAfterQuantityChecks(String productId)
		throws Exception {
		assertInvalidFields(update(productId, "{}"), List.of("quantity"));
		assertError(update(productId, "{\"quantity\": 0}"), 400, "CART_QUANTITY_OUT_OF_RANGE");
		assertError(update(productId, "{\"quantity\": 3}"), 404, "CART_ITEM_NOT_FOUND");

		then(updateCartItemQuantityUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("장바구니에 없는 상품의 수량 변경은 CART_ITEM_NOT_FOUND다")
	@Test
	void updateCartItemQuantity_whenNotInCart_returnsItemNotFound() throws Exception {
		given(updateCartItemQuantityUseCase.update(MEMBER_ID, 999L, 3))
			.willThrow(new CartException(CartErrorCode.CART_ITEM_NOT_FOUND));

		assertError(update("999", "{\"quantity\": 3}"), 404, "CART_ITEM_NOT_FOUND");
	}

	// ── 삭제 ──

	@DisplayName("삭제는 200이고 지운 뒤의 장바구니 상품 수만 준다. 같은 번호는 하나로 합치고 64비트를 넘는 번호는 뺀다")
	@Test
	void removeCartItems_whenValid_returnsItemCount() throws Exception {
		given(removeCartItemsUseCase.remove(MEMBER_ID, List.of(3L, 1L))).willReturn(new CartItemCountResult(2));

		remove("3,1,3,9223372036854775808")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.length()").value(1))
			.andExpect(jsonPath("$.data.itemCount").value(2));
	}

	@DisplayName("상품 번호 목록이 비었거나 양의 정수가 아닌 값이 하나라도 있으면 INVALID_REQUEST이고 지우지 않는다")
	@ParameterizedTest
	@ValueSource(strings = {"", ",", ",1", "1,,2", "1,2,", "1,abc", "0", "1,0", "-1", "1.5", "1, 2", "１"})
	void removeCartItems_whenMalformed_returnsInvalidRequestWithoutRemoving(String productIds) throws Exception {
		assertInvalidFields(remove(productIds), List.of("productIds"));

		then(removeCartItemsUseCase).shouldHaveNoInteractions();
	}

	@DisplayName("상품 번호 목록이 없으면 INVALID_REQUEST이고 지우지 않는다")
	@Test
	void removeCartItems_whenProductIdsMissing_returnsInvalidRequest() throws Exception {
		assertInvalidFields(perform(delete("/cart/items")), List.of("productIds"));

		then(removeCartItemsUseCase).shouldHaveNoInteractions();
	}

	// ── 로그인 ──

	@DisplayName("로그인하지 않은 담기·수량 변경·삭제는 값이 틀렸어도 UNAUTHORIZED이고 장바구니를 바꾸지 않는다")
	@Test
	void write_whenNotLoggedIn_returnsUnauthorizedBeforeCheckingValues() throws Exception {
		for (String body : List.of("{\"productId\": 1, \"quantity\": 1}", "{\"quantity\": 0}", "[]")) {
			assertError(mockMvc.perform(json(post("/cart/items"), body)), 401, "UNAUTHORIZED");
			assertError(mockMvc.perform(json(patch("/cart/items/{productId}", "1"), body)), 401, "UNAUTHORIZED");
		}
		assertError(mockMvc.perform(delete("/cart/items").param("productIds", "1")), 401, "UNAUTHORIZED");
		assertError(mockMvc.perform(delete("/cart/items").param("productIds", "abc")), 401, "UNAUTHORIZED");

		then(addCartItemUseCase).shouldHaveNoInteractions();
		then(updateCartItemQuantityUseCase).shouldHaveNoInteractions();
		then(removeCartItemsUseCase).shouldHaveNoInteractions();
	}

	// ── 헬퍼 ──

	private ResultActions add(String body) throws Exception {
		return perform(json(post("/cart/items"), body));
	}

	private ResultActions update(String productId, String body) throws Exception {
		return perform(json(patch("/cart/items/{productId}", productId), body));
	}

	private ResultActions remove(String productIds) throws Exception {
		return perform(delete("/cart/items").param("productIds", productIds));
	}

	private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
		return request.contentType(MediaType.APPLICATION_JSON).content(body);
	}

	private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
		stubForToken();
		return mockMvc.perform(request.header("Authorization", "Bearer access-token"));
	}

	private static void assertError(ResultActions result, int status, String code) throws Exception {
		result.andExpect(status().is(status))
			.andExpect(jsonPath("$.code").value(code))
			.andExpect(jsonPath("$.data").value(nullValue()));
	}

	private static void assertInvalidWithoutData(ResultActions result) throws Exception {
		assertError(result, 400, "INVALID_REQUEST");
	}

	/** 틀린 필드에만 사유가 있다 */
	private static void assertInvalidFields(ResultActions result, List<String> invalidFields) throws Exception {
		result.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data.length()").value(invalidFields.size()));
		for (String field : invalidFields) {
			result.andExpect(jsonPath("$.data." + field).isNotEmpty());
		}
	}

	private void stubForToken() {
		given(tokenValidator.validate("access-token"))
			.willReturn(new AuthenticationContext(MEMBER_ID, Role.ROLE_USER));
	}
}
