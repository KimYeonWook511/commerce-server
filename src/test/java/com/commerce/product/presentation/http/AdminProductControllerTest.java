package com.commerce.product.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.common.security.Role;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.filter.TokenAuthenticationFilter;
import com.commerce.common.security.interceptor.AuthorizationInterceptor;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.resolver.AuthenticatedMemberIdArgumentResolver;
import com.commerce.product.application.dto.AdminProductResult;
import com.commerce.product.application.dto.ProductListQuery;
import com.commerce.product.application.dto.ProductPageResult;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.application.service.CreateProductService;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.domain.ProductSort;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;

@WebMvcTest(AdminProductController.class)
@AutoConfigureMockMvc(addFilters = true)
@ActiveProfiles("test")
@Import({
	SecurityWebMvcConfig.class,
	AuthenticatedMemberIdArgumentResolver.class,
	AuthorizationInterceptor.class,
	TokenAuthenticationFilter.class
})
class AdminProductControllerTest {

	private static final String AUTHORIZATION = "Authorization";
	private static final String BEARER = "Bearer access-token";
	private static final String VALID_BODY = """
		{"name": "product", "price": 10000, "status": "ON_SALE"}
		""";

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private ProductService productService;

	@MockitoBean
	private CreateProductService createProductService;

	@MockitoBean
	private TokenValidator tokenValidator;

	// ── 관리자 목록 ─────────────────────────────────────────────

	@DisplayName("관리자 목록은 상품마다 일곱 값과 전체 상품 수·페이지 수를 주고, 매개변수를 구매자 목록과 같이 읽는다")
	@Test
	void getProducts_whenAdminRequest_returnsPageWithSevenValues() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		ProductListQuery expected = ProductListQuery.builder()
			.keyword("tee")
			.sort(ProductSort.PRICE_DESC)
			.page(BigInteger.TWO)
			.build();
		given(productService.getAdminProducts(expected)).willReturn(new ProductPageResult<>(
			21L, 2L, List.of(result(ProductStatus.STOPPED))
		));

		// when & then
		mockMvc.perform(get("/admin/products").header(AUTHORIZATION, BEARER)
				.param("keyword", " tee ")
				.param("sort", "PRICE_DESC")
				.param("page", "2")
				.param("size", "5"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.totalCount").value(21))
			.andExpect(jsonPath("$.data.totalPages").value(2))
			.andExpect(jsonPath("$.data.products", Matchers.hasSize(1)))
			.andExpect(jsonPath("$.data.products[0]", Matchers.aMapWithSize(7)))
			.andExpect(jsonPath("$.data.products[0].status").value("STOPPED"))
			.andExpect(jsonPath("$.data.products[0].soldOut").value(true));
	}

	@DisplayName("관리자 목록은 틀린 검색어·정렬·페이지 번호를 그 매개변수 이름의 data와 함께 INVALID_REQUEST로 거부한다")
	@Test
	void getProducts_whenParametersInvalid_returnsInvalidRequestWithFields() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(get("/admin/products").header(AUTHORIZATION, BEARER)
				.param("keyword", "a".repeat(51))
				.param("sort", "price_desc")
				.param("page", "1.5"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(3)))
			.andExpect(jsonPath("$.data.keyword").isString())
			.andExpect(jsonPath("$.data.sort").isString())
			.andExpect(jsonPath("$.data.page").isString());

		then(productService).shouldHaveNoInteractions();
	}

	// ── 관리자 상세 ─────────────────────────────────────────────

	@DisplayName("관리자 상세는 상품 번호, 등록할 때 넣는 값 전부, 품절로 보이는지를 준다")
	@Test
	void getProduct_whenAdminRequest_returnsAllValues() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		given(productService.getAdminProduct(1L)).willReturn(AdminProductResult.builder()
			.productId(1L)
			.name("product")
			.price(10000)
			.description(null)
			.imageUrl(null)
			.status(ProductStatus.STOPPED)
			.soldOut(true)
			.build());

		// when & then
		mockMvc.perform(get("/admin/products/1").header(AUTHORIZATION, BEARER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.productId").value(1L))
			.andExpect(jsonPath("$.data.name").value("product"))
			.andExpect(jsonPath("$.data.price").value(10000))
			.andExpect(jsonPath("$.data.description").value(Matchers.nullValue()))
			.andExpect(jsonPath("$.data.imageUrl").value(Matchers.nullValue()))
			.andExpect(jsonPath("$.data.status").value("STOPPED"))
			.andExpect(jsonPath("$.data.soldOut").value(true))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(7)));
	}

	@DisplayName("관리자 상세는 삭제했거나 없는 상품이면 PRODUCT_NOT_FOUND를 받는다")
	@Test
	void getProduct_whenProductMissing_returnsProductNotFound() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		given(productService.getAdminProduct(999L)).willThrow(new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND));

		// when & then
		mockMvc.perform(get("/admin/products/999").header(AUTHORIZATION, BEARER))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));
	}

	@DisplayName("관리자 상세는 경로의 상품 번호가 양의 정수가 아니거나 64비트를 넘으면 PRODUCT_NOT_FOUND를 받는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"0", "-1", "abc", "1.5", "+1", "9223372036854775808", "99999999999999999999"})
	void getProduct_whenPathIsNotProductId_returnsProductNotFound(String productId) throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(get("/admin/products/" + productId).header(AUTHORIZATION, BEARER))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"));

		then(productService).shouldHaveNoInteractions();
	}

	// ── 등록 ─────────────────────────────────────────────

	@DisplayName("세 값만 넣은 등록은 201이고, 앞뒤 공백을 뗀 이름과 비어 있는 설명·대표 사진 주소로 서비스를 부른다")
	@Test
	void createProduct_whenRequiredValuesOnly_returnsCreatedWithTrimmedName() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		given(createProductService.createProduct(any(ProductWriteCommand.class))).willReturn(result(ProductStatus.ON_SALE));

		// when & then
		mockMvc.perform(post("/admin/products")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"name": "  product  ", "price": 10000, "status": "ON_SALE"}
					"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.productId").value(1L))
			.andExpect(jsonPath("$.data.soldOut").value(true));

		ProductWriteCommand command = capturedCreateCommand();
		assertThat(command.getName()).isEqualTo("product");
		assertThat(command.getPrice()).isEqualTo(10000);
		assertThat(command.getStatus()).isEqualTo(ProductStatus.ON_SALE);
		assertThat(command.getDescription()).isNull();
		assertThat(command.getImageUrl()).isNull();
	}

	@DisplayName("다섯 값을 넣은 등록은 이름과 대표 사진 주소의 앞뒤 공백만 떼고 설명은 그대로 서비스에 넘긴다")
	@Test
	void createProduct_whenAllValues_trimsNameAndImageUrlOnly() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		given(createProductService.createProduct(any(ProductWriteCommand.class))).willReturn(result(ProductStatus.STOPPED));

		// when & then
		mockMvc.perform(post("/admin/products")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{
					  "name": " product ",
					  "price": 10000,
					  "status": "STOPPED",
					  "description": "  first line\\n<script>  ",
					  "imageUrl": "  https://example.com/a.png  "
					}
					"""))
			.andExpect(status().isCreated());

		ProductWriteCommand command = capturedCreateCommand();
		assertThat(command.getName()).isEqualTo("product");
		assertThat(command.getStatus()).isEqualTo(ProductStatus.STOPPED);
		assertThat(command.getDescription()).isEqualTo("  first line\n<script>  ");
		assertThat(command.getImageUrl()).isEqualTo("https://example.com/a.png");
	}

	@DisplayName("경계 안의 값은 받아들인다: 앞뒤 공백을 떼면 50자인 이름, 1원, 1,000만 원, 2,000자 설명, 500자 대표 사진 주소")
	@ParameterizedTest(name = "{0}")
	@MethodSource("acceptedBoundaries")
	void createProduct_whenValuesAtBoundaries_accepts(String description, String field, String rawJson)
		throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		given(createProductService.createProduct(any(ProductWriteCommand.class))).willReturn(result(ProductStatus.ON_SALE));

		// when & then
		mockMvc.perform(post("/admin/products")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content(bodyWith(field, rawJson)))
			.andExpect(status().isCreated());
	}

	static Stream<Arguments> acceptedBoundaries() {
		return Stream.of(
			Arguments.of("앞뒤 공백을 떼면 50자인 이름", "name", quoted("  " + "a".repeat(50) + "  ")),
			Arguments.of("가격 1원", "price", "1"),
			Arguments.of("가격 1,000만 원", "price", "10000000"),
			Arguments.of("2,000자 설명", "description", quoted("a".repeat(2000))),
			Arguments.of("500자 대표 사진 주소", "imageUrl", quoted("https://" + "a".repeat(492)))
		);
	}

	@DisplayName("비었거나 공백뿐인 설명·대표 사진 주소는 길이와 형식을 보지 않고 값이 없는 것으로 받는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("absentOptionalValues")
	void createProduct_whenOptionalValueIsBlank_passesNull(String description, String field, String rawJson)
		throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		given(createProductService.createProduct(any(ProductWriteCommand.class))).willReturn(result(ProductStatus.ON_SALE));

		// when
		mockMvc.perform(post("/admin/products")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content(bodyWith(field, rawJson)))
			.andExpect(status().isCreated());

		// then
		ProductWriteCommand command = capturedCreateCommand();
		assertThat(command.getDescription()).isNull();
		assertThat(command.getImageUrl()).isNull();
	}

	static Stream<Arguments> absentOptionalValues() {
		return Stream.of(
			Arguments.of("빈 설명", "description", quoted("")),
			Arguments.of("U+0020만 2,500자인 설명", "description", quoted(" ".repeat(2500))),
			Arguments.of("null 설명", "description", "null"),
			Arguments.of("빈 대표 사진 주소", "imageUrl", quoted("")),
			Arguments.of("U+0020만 600자인 대표 사진 주소", "imageUrl", quoted(" ".repeat(600))),
			Arguments.of("null 대표 사진 주소", "imageUrl", "null")
		);
	}

	@DisplayName("입력 제약을 어긴 등록은 INVALID_REQUEST와 그 필드 키 하나로 거부되고 서비스를 부르지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedValues")
	void createProduct_whenValueBreaksRule_returnsInvalidRequestWithField(String description, String field,
		String rawJson) throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(post("/admin/products")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content(bodyWith(field, rawJson)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(1)))
			.andExpect(jsonPath("$.data." + field).isString());

		then(createProductService).shouldHaveNoInteractions();
	}

	@DisplayName("입력 제약을 어긴 수정은 INVALID_REQUEST와 그 필드 키 하나로 거부되고 서비스를 부르지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedValues")
	void updateProduct_whenValueBreaksRule_returnsInvalidRequestWithField(String description, String field,
		String rawJson) throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(put("/admin/products/1")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content(bodyWith(field, rawJson)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(1)))
			.andExpect(jsonPath("$.data." + field).isString());

		then(productService).shouldHaveNoInteractions();
	}

	/** 필드의 값을 JSON 그대로 바꾼다. null이면 그 필드를 뺀다 */
	static Stream<Arguments> rejectedValues() {
		return Stream.of(
			Arguments.of("이름 없음", "name", null),
			Arguments.of("이름 null", "name", "null"),
			Arguments.of("빈 이름", "name", quoted("")),
			Arguments.of("공백뿐인 이름", "name", quoted("   ")),
			Arguments.of("앞뒤 공백을 떼도 51자인 이름", "name", quoted(" " + "a".repeat(51) + " ")),
			Arguments.of("숫자 이름", "name", "123"),
			Arguments.of("배열 이름", "name", "[\"product\"]"),
			Arguments.of("가격 없음", "price", null),
			Arguments.of("가격 null", "price", "null"),
			Arguments.of("가격 0원", "price", "0"),
			Arguments.of("음수 가격", "price", "-1"),
			Arguments.of("1,000만 원을 넘는 가격", "price", "10000001"),
			Arguments.of("int를 넘는 가격", "price", "3000000000"),
			Arguments.of("int로 좁히면 1이 되는 가격", "price", "4294967297"),
			Arguments.of("64비트 정수를 넘는 가격", "price", "9223372036854775808"),
			Arguments.of("정수가 아닌 가격", "price", "1.5"),
			Arguments.of("지수 표기 가격", "price", "1e3"),
			Arguments.of("소수점이 붙은 가격", "price", "1000.0"),
			Arguments.of("문자열 가격", "price", quoted("1000")),
			Arguments.of("판매 상태 없음", "status", null),
			Arguments.of("판매 상태 null", "status", "null"),
			Arguments.of("목록 밖 판매 상태", "status", quoted("INVALID")),
			Arguments.of("소문자 판매 상태", "status", quoted("on_sale")),
			Arguments.of("숫자 판매 상태", "status", "1"),
			Arguments.of("2,000자를 넘는 설명", "description", quoted("a".repeat(2001))),
			Arguments.of("숫자 설명", "description", "123"),
			Arguments.of("객체 설명", "description", "{}"),
			Arguments.of("https://로 시작하지 않는 대표 사진 주소", "imageUrl", quoted("http://example.com/a.png")),
			Arguments.of("500자를 넘는 대표 사진 주소", "imageUrl", quoted("https://" + "a".repeat(493))),
			Arguments.of("숫자 대표 사진 주소", "imageUrl", "123")
		);
	}

	@DisplayName("틀린 필드가 여럿이면 모두 data에 담아 한 번에 거부한다")
	@Test
	void createProduct_whenSeveralFieldsBreakRules_returnsAllFields() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(post("/admin/products")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"name": " ", "price": 1.5, "status": "on_sale", "description": 1, "imageUrl": "ftp://a"}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(5)))
			.andExpect(jsonPath("$.data.name").isString())
			.andExpect(jsonPath("$.data.price").isString())
			.andExpect(jsonPath("$.data.status").isString())
			.andExpect(jsonPath("$.data.description").isString())
			.andExpect(jsonPath("$.data.imageUrl").isString());

		then(createProductService).shouldHaveNoInteractions();
	}

	@DisplayName("본문이 JSON 객체가 아니면 data 없이 INVALID_REQUEST를 받는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"[]", "\"product\"", "1", "{", "not json"})
	void createProduct_whenBodyIsNotJsonObject_returnsInvalidRequestWithoutData(String body) throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(post("/admin/products")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));

		then(createProductService).shouldHaveNoInteractions();
	}

	// ── 수정 ─────────────────────────────────────────────

	@DisplayName("수정은 PUT으로 받고, 싣지 않은 설명·대표 사진 주소는 비워 서비스를 부른다")
	@Test
	void updateProduct_whenOptionalValuesOmitted_returnsOkWithNulls() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		given(productService.updateProduct(eq(1L), any(ProductWriteCommand.class)))
			.willReturn(result(ProductStatus.SOLD_OUT));

		// when & then
		mockMvc.perform(put("/admin/products/1")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"name": " updated ", "price": 12000, "status": "SOLD_OUT"}
					"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.status").value("SOLD_OUT"));

		ArgumentCaptor<ProductWriteCommand> captor = ArgumentCaptor.forClass(ProductWriteCommand.class);
		then(productService).should().updateProduct(eq(1L), captor.capture());
		assertThat(captor.getValue().getName()).isEqualTo("updated");
		assertThat(captor.getValue().getPrice()).isEqualTo(12000);
		assertThat(captor.getValue().getDescription()).isNull();
		assertThat(captor.getValue().getImageUrl()).isNull();
	}

	@DisplayName("수정은 삭제했거나 없는 상품이면 PRODUCT_NOT_FOUND를 받는다")
	@Test
	void updateProduct_whenProductMissing_returnsProductNotFound() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		given(productService.updateProduct(eq(999L), any(ProductWriteCommand.class)))
			.willThrow(new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND));

		// when & then
		mockMvc.perform(put("/admin/products/999")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content(VALID_BODY))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"));
	}

	@DisplayName("수정은 경로의 상품 번호가 양의 정수가 아니거나 64비트를 넘으면 PRODUCT_NOT_FOUND를 받는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"0", "-1", "abc", "9223372036854775808"})
	void updateProduct_whenPathIsNotProductId_returnsProductNotFound(String productId) throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(put("/admin/products/" + productId)
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content(VALID_BODY))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"));

		then(productService).shouldHaveNoInteractions();
	}

	@DisplayName("수정은 입력 제약을 상품 번호보다 먼저 보아, 둘 다 틀리면 INVALID_REQUEST를 받는다")
	@Test
	void updateProduct_whenBodyAndPathAreBothWrong_returnsInvalidRequest() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(put("/admin/products/abc")
				.header(AUTHORIZATION, BEARER)
				.contentType(MediaType.APPLICATION_JSON)
				.content(bodyWith("price", "0")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data.price").isString());

		then(productService).shouldHaveNoInteractions();
	}

	// ── 삭제 ─────────────────────────────────────────────

	@DisplayName("삭제는 200이고 data가 null이다")
	@Test
	void deleteProduct_whenAdminRequest_returnsOkWithNullData() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(delete("/admin/products/1").header(AUTHORIZATION, BEARER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));

		then(productService).should().deleteProduct(1L);
	}

	@DisplayName("삭제는 삭제했거나 없는 상품이면 PRODUCT_NOT_FOUND를 받는다")
	@Test
	void deleteProduct_whenProductMissing_returnsProductNotFound() throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);
		willThrow(new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND)).given(productService).deleteProduct(999L);

		// when & then
		mockMvc.perform(delete("/admin/products/999").header(AUTHORIZATION, BEARER))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"));
	}

	@DisplayName("삭제는 경로의 상품 번호가 양의 정수가 아니거나 64비트를 넘으면 PRODUCT_NOT_FOUND를 받는다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"0", "-1", "abc", "9223372036854775808", "99999999999999999999"})
	void deleteProduct_whenPathIsNotProductId_returnsProductNotFound(String productId) throws Exception {
		// given
		stubForToken(Role.ROLE_ADMIN);

		// when & then
		mockMvc.perform(delete("/admin/products/" + productId).header(AUTHORIZATION, BEARER))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"));

		then(productService).shouldHaveNoInteractions();
	}

	// ── 로그인과 권한 ─────────────────────────────────────────────

	@DisplayName("로그인하지 않은 관리자 목록·상세·등록·수정·삭제는 값이 틀렸거나 없는 상품 번호여도 UNAUTHORIZED를 받는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("adminRequests")
	void adminRequest_whenNotLoggedIn_returnsUnauthorized(String description, MockHttpServletRequestBuilder request)
		throws Exception {
		mockMvc.perform(request)
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(productService).shouldHaveNoInteractions();
		then(createProductService).shouldHaveNoInteractions();
	}

	@DisplayName("운영자가 아닌 회원의 관리자 목록·상세·등록·수정·삭제는 값이 틀렸거나 없는 상품 번호여도 FORBIDDEN을 받는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("adminRequests")
	void adminRequest_whenNotAdmin_returnsForbidden(String description, MockHttpServletRequestBuilder request)
		throws Exception {
		stubForToken(Role.ROLE_USER);

		mockMvc.perform(request.header(AUTHORIZATION, BEARER))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));

		then(productService).shouldHaveNoInteractions();
		then(createProductService).shouldHaveNoInteractions();
	}

	static Stream<Arguments> adminRequests() {
		String invalidBody = """
			{"name": "", "price": 4294967297, "status": "on_sale"}
			""";
		return Stream.of(
			Arguments.of("목록", get("/admin/products")),
			Arguments.of("틀린 매개변수의 목록",
				get("/admin/products").param("keyword", "a".repeat(51)).param("sort", "x").param("page", "0")),
			Arguments.of("상세", get("/admin/products/1")),
			Arguments.of("없는 번호의 상세", get("/admin/products/999")),
			Arguments.of("양의 정수가 아닌 번호의 상세", get("/admin/products/abc")),
			Arguments.of("등록", post("/admin/products").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY)),
			Arguments.of("틀린 값의 등록",
				post("/admin/products").contentType(MediaType.APPLICATION_JSON).content(invalidBody)),
			Arguments.of("수정", put("/admin/products/1").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY)),
			Arguments.of("없는 번호의 수정",
				put("/admin/products/999").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY)),
			Arguments.of("틀린 값과 번호의 수정",
				put("/admin/products/0").contentType(MediaType.APPLICATION_JSON).content(invalidBody)),
			Arguments.of("삭제", delete("/admin/products/1")),
			Arguments.of("없는 번호의 삭제", delete("/admin/products/999")),
			Arguments.of("양의 정수가 아닌 번호의 삭제", delete("/admin/products/abc"))
		);
	}

	private ProductWriteCommand capturedCreateCommand() {
		ArgumentCaptor<ProductWriteCommand> captor = ArgumentCaptor.forClass(ProductWriteCommand.class);
		then(createProductService).should().createProduct(captor.capture());
		return captor.getValue();
	}

	private AdminProductResult result(ProductStatus status) {
		return AdminProductResult.builder()
			.productId(1L)
			.name("product")
			.price(10000)
			.status(status)
			.soldOut(true)
			.build();
	}

	/** 유효한 세 값에서 한 필드의 값을 JSON 그대로 바꾼다. rawJson이 null이면 그 필드를 뺀다 */
	private static String bodyWith(String field, String rawJson) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("name", quoted("product"));
		fields.put("price", "10000");
		fields.put("status", quoted("ON_SALE"));
		if (rawJson == null) {
			fields.remove(field);
		} else {
			fields.put(field, rawJson);
		}
		return fields.entrySet().stream()
			.map(entry -> quoted(entry.getKey()) + ": " + entry.getValue())
			.collect(Collectors.joining(", ", "{", "}"));
	}

	private static String quoted(String value) {
		return "\"" + value + "\"";
	}

	private void stubForToken(Role role) {
		given(tokenValidator.validate("access-token")).willReturn(new AuthenticationContext(1L, role));
	}
}
