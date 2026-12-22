package com.commerce.product.presentation.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.common.security.filter.TokenAuthenticationFilter;
import com.commerce.common.security.interceptor.AuthorizationInterceptor;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.resolver.AuthenticatedMemberIdArgumentResolver;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.product.application.service.ProductService;
import com.commerce.product.application.dto.ProductDetailResult;
import com.commerce.product.application.dto.ProductListQuery;
import com.commerce.product.application.dto.ProductPageResult;
import com.commerce.product.application.dto.ProductSummaryResult;
import com.commerce.product.domain.ProductSort;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;

@WebMvcTest(ProductController.class)
@AutoConfigureMockMvc(addFilters = true)
@ActiveProfiles("test")
@Import({
	SecurityWebMvcConfig.class,
	AuthenticatedMemberIdArgumentResolver.class,
	AuthorizationInterceptor.class,
	TokenAuthenticationFilter.class
})
class ProductControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private ProductService productService;

	@MockitoBean
	private TokenValidator tokenValidator;

	@DisplayName("상품 목록은 로그인 없이 200이고, 상품마다 다섯 값과 전체 상품 수·페이지 수를 준다")
	@Test
	void getProducts_whenAnonymousRequest_returnsPage() throws Exception {
		// given
		given(productService.getProducts(query(null, ProductSort.LATEST, 1))).willReturn(new ProductPageResult<>(
			21L,
			2L,
			List.of(
				ProductSummaryResult.builder()
					.productId(2L)
					.name("latest-product")
					.price(3000)
					.imageUrl(null)
					.soldOut(true)
					.build(),
				ProductSummaryResult.builder()
					.productId(1L)
					.name("old-product")
					.price(1000)
					.imageUrl("https://example.com/a.png")
					.soldOut(false)
					.build()
			)
		));

		// when & then
		mockMvc.perform(get("/products"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.totalCount").value(21))
			.andExpect(jsonPath("$.data.totalPages").value(2))
			.andExpect(jsonPath("$.data.products", Matchers.hasSize(2)))
			.andExpect(jsonPath("$.data.products[0]", Matchers.aMapWithSize(5)))
			.andExpect(jsonPath("$.data.products[0].productId").value(2L))
			.andExpect(jsonPath("$.data.products[0].name").value("latest-product"))
			.andExpect(jsonPath("$.data.products[0].price").value(3000))
			.andExpect(jsonPath("$.data.products[0].imageUrl").value(Matchers.nullValue()))
			.andExpect(jsonPath("$.data.products[0].soldOut").value(true))
			.andExpect(jsonPath("$.data.products[1].imageUrl").value("https://example.com/a.png"))
			.andExpect(jsonPath("$.data.products[1].soldOut").value(false));
	}

	@DisplayName("상품 목록은 검색어를 다듬고 정렬과 페이지 번호를 읽어 서비스에 넘긴다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("acceptedParameters")
	void getProducts_whenParametersValid_passesReadQuery(String description, Map<String, String> params,
		ProductListQuery expected) throws Exception {
		// given
		given(productService.getProducts(any())).willReturn(new ProductPageResult<>(0L, 0L, List.of()));

		// when
		mockMvc.perform(withParams(get("/products"), params))
			.andExpect(status().isOk());

		// then
		then(productService).should().getProducts(expected);
	}

	static Stream<Arguments> acceptedParameters() {
		String fifty = "가".repeat(50);
		return Stream.of(
			Arguments.of("매개변수 없음", Map.of(), query(null, ProductSort.LATEST, 1)),
			Arguments.of("빈 검색어", Map.of("keyword", ""), query(null, ProductSort.LATEST, 1)),
			Arguments.of("공백뿐인 검색어", Map.of("keyword", "   "), query(null, ProductSort.LATEST, 1)),
			Arguments.of("앞뒤 공백이 있는 검색어", Map.of("keyword", " 셔츠 "), query("셔츠", ProductSort.LATEST, 1)),
			Arguments.of("떼고 50자인 검색어", Map.of("keyword", "  " + fifty + "  "), query(fifty, ProductSort.LATEST, 1)),
			Arguments.of("가격 낮은 순", Map.of("sort", "PRICE_ASC"), query(null, ProductSort.PRICE_ASC, 1)),
			Arguments.of("가격 높은 순", Map.of("sort", "PRICE_DESC"), query(null, ProductSort.PRICE_DESC, 1)),
			Arguments.of("최신 등록순", Map.of("sort", "LATEST"), query(null, ProductSort.LATEST, 1)),
			Arguments.of("페이지 3", Map.of("page", "3"), query(null, ProductSort.LATEST, 3)),
			Arguments.of("한 페이지 개수 값은 읽지 않는다", Map.of("size", "5", "limit", "100"),
				query(null, ProductSort.LATEST, 1)),
			Arguments.of("64비트를 넘는 페이지 번호", Map.of("page", "99999999999999999999999999"),
				ProductListQuery.builder().sort(ProductSort.LATEST)
					.page(new BigInteger("99999999999999999999999999")).build())
		);
	}

	@DisplayName("상품 목록은 틀린 검색어·정렬·페이지 번호를 그 매개변수 이름의 data와 함께 INVALID_REQUEST로 거부한다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedParameters")
	void getProducts_whenParameterInvalid_returnsInvalidRequestWithField(String description, Map<String, String> params,
		String field) throws Exception {
		// when & then
		mockMvc.perform(withParams(get("/products"), params))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(1)))
			.andExpect(jsonPath("$.data." + field).isString());

		then(productService).shouldHaveNoInteractions();
	}

	static Stream<Arguments> rejectedParameters() {
		return Stream.of(
			Arguments.of("떼고 51자인 검색어", Map.of("keyword", " " + "가".repeat(51) + " "), "keyword"),
			Arguments.of("페이지 0", Map.of("page", "0"), "page"),
			Arguments.of("페이지 -1", Map.of("page", "-1"), "page"),
			Arguments.of("페이지 1.5", Map.of("page", "1.5"), "page"),
			Arguments.of("페이지 abc", Map.of("page", "abc"), "page"),
			Arguments.of("빈 페이지", Map.of("page", ""), "page"),
			Arguments.of("페이지 +1", Map.of("page", "+1"), "page"),
			Arguments.of("세 값 밖의 정렬", Map.of("sort", "NAME"), "sort"),
			Arguments.of("소문자 정렬", Map.of("sort", "price_asc"), "sort"),
			Arguments.of("빈 정렬", Map.of("sort", ""), "sort")
		);
	}

	@DisplayName("상품 목록은 틀린 매개변수가 여럿이면 모두 data에 담는다")
	@Test
	void getProducts_whenSeveralParametersInvalid_returnsAllFields() throws Exception {
		// when & then
		mockMvc.perform(get("/products")
				.param("keyword", "가".repeat(51))
				.param("sort", "latest")
				.param("page", "0"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(3)))
			.andExpect(jsonPath("$.data.keyword").isString())
			.andExpect(jsonPath("$.data.sort").isString())
			.andExpect(jsonPath("$.data.page").isString());
	}

	@DisplayName("상품 상세는 로그인 없이 200이고 일곱 값을 준다")
	@Test
	void getProduct_whenAnonymousRequest_returnsSevenValues() throws Exception {
		// given
		given(productService.getProduct(2L)).willReturn(ProductDetailResult.builder()
			.productId(2L)
			.name("latest-product")
			.price(3000)
			.description(null)
			.imageUrl("https://example.com/a.png")
			.soldOut(false)
			.stockQuantity(7)
			.build());

		// when & then
		mockMvc.perform(get("/products/2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.message").value("OK"))
			.andExpect(jsonPath("$.data", Matchers.aMapWithSize(7)))
			.andExpect(jsonPath("$.data.productId").value(2L))
			.andExpect(jsonPath("$.data.name").value("latest-product"))
			.andExpect(jsonPath("$.data.price").value(3000))
			.andExpect(jsonPath("$.data.description").value(Matchers.nullValue()))
			.andExpect(jsonPath("$.data.imageUrl").value("https://example.com/a.png"))
			.andExpect(jsonPath("$.data.soldOut").value(false))
			.andExpect(jsonPath("$.data.stockQuantity").value(7));
	}

	@DisplayName("구매자에게 보이지 않거나 없는 상품의 상세는 PRODUCT_NOT_FOUND다")
	@Test
	void getProduct_whenProductMissing_returnsProductNotFound() throws Exception {
		// given
		given(productService.getProduct(999L))
			.willThrow(new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND));

		// when & then
		mockMvc.perform(get("/products/999"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"))
			.andExpect(jsonPath("$.message").value("상품을 찾을 수 없습니다"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));
	}

	@DisplayName("경로의 상품 번호가 양의 정수가 아니거나 64비트를 넘으면 서비스를 부르지 않고 없는 상품과 같은 PRODUCT_NOT_FOUND로 답한다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"0", "-1", "abc", "1.5", "+1", "9223372036854775808", "99999999999999999999999999"})
	void getProduct_whenProductIdNotPositiveInteger_returnsProductNotFound(String productId) throws Exception {
		// when & then
		mockMvc.perform(get("/products/" + productId))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PRODUCT_NOT_FOUND"))
			.andExpect(jsonPath("$.message").value("상품을 찾을 수 없습니다"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));

		then(productService).shouldHaveNoInteractions();
	}

	private static ProductListQuery query(String keyword, ProductSort sort, long page) {
		return ProductListQuery.builder().keyword(keyword).sort(sort).page(BigInteger.valueOf(page)).build();
	}

	private static MockHttpServletRequestBuilder withParams(MockHttpServletRequestBuilder request,
		Map<String, String> params) {
		params.forEach(request::param);
		return request;
	}
}
