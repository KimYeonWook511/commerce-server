package com.commerce.cart.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.cart.domain.CartItem;
import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/** 요청을 읽는 것과 DB까지 이어 봐야 드러나는 장바구니 쓰기를 HTTP로 보낸다. 토큰 검증만 대역이다 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({PersistenceCleanupTestSupport.class, CartPersistenceTestSupport.class})
class CartApiIntegrationTest {

	private static final Long MEMBER_ID = 1L;
	private static final String BEYOND_64_BITS = "18446744073709551617";

	@Autowired
	private MockMvc mockMvc;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private CartPersistenceTestSupport cartPersistence;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@BeforeEach
	void setUp() {
		willReturn(new AuthenticationContext(MEMBER_ID, Role.ROLE_USER)).given(tokenValidator).validate("access-token");
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(cartPersistence);
	}

	@DisplayName("64비트를 넘는 상품 번호는 없는 상품으로 보아, 줄였을 때 같아지는 장바구니 상품을 건드리지 않고 함께 온 다른 번호만 지운다")
	@Test
	void write_whenProductIdBeyond64Bits_treatsAsUnknownProduct() throws Exception {
		put(1L, 5);
		put(2L, 5);

		perform(post("/cart/items").contentType(MediaType.APPLICATION_JSON)
			.content("{\"productId\": %s, \"quantity\": 1}".formatted(BEYOND_64_BITS)))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CART_PRODUCT_NOT_FOR_SALE"));
		perform(patch("/cart/items/" + BEYOND_64_BITS).contentType(MediaType.APPLICATION_JSON)
			.content("{\"quantity\": 1}"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CART_ITEM_NOT_FOUND"));
		assertThat(quantities()).containsExactlyInAnyOrder(5, 5);

		perform(delete("/cart/items").param("productIds", BEYOND_64_BITS))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.itemCount").value(2));
		perform(delete("/cart/items").param("productIds", BEYOND_64_BITS + ",2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.itemCount").value(1));
		assertThat(cartPersistence.findAllByMemberIdOrderByCreatedAtDesc(MEMBER_ID))
			.extracting(CartItem::getProductId).containsExactly(1L);
	}

	@DisplayName("여러 상품을 지우다 하나에서 DB 오류가 나면 INTERNAL_ERROR이고 하나도 지워지지 않는다")
	@Test
	void removeCartItems_whenDbFailsOnOneRow_removesNothing() throws Exception {
		put(1L, 1);
		put(2L, 1);
		CartItem last = put(3L, 1);

		withDeleteFailingOn(last, () -> perform(delete("/cart/items").param("productIds", "1,2,3"))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andExpect(jsonPath("$.data").value(nullValue())));

		assertThat(quantities()).hasSize(3);
	}

	/** 그 행을 가리키는 외래 키를 잠시 두어, 앞 행을 지운 뒤 그 행에서 실제 DB 오류가 나게 한다 */
	private void withDeleteFailingOn(CartItem cartItem, Request request) throws Exception {
		jdbcTemplate.execute("""
			CREATE TABLE test_cart_item_reference (
			  cart_item_id bigint NOT NULL,
			  CONSTRAINT fk_test_cart_item_reference FOREIGN KEY (cart_item_id) REFERENCES tbl_cart_item (id)
			)
			""");
		try {
			jdbcTemplate.update("INSERT INTO test_cart_item_reference (cart_item_id) VALUES (?)", cartItem.getId());
			request.send();
		} finally {
			jdbcTemplate.execute("DROP TABLE test_cart_item_reference");
		}
	}

	private interface Request {

		void send() throws Exception;
	}

	private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request.header("Authorization", "Bearer access-token"));
	}

	private CartItem put(Long productId, int quantity) {
		return cartPersistence.save(CartItem.create(MEMBER_ID, productId, quantity));
	}

	private List<Integer> quantities() {
		return cartPersistence.findAllByMemberIdOrderByCreatedAtDesc(MEMBER_ID).stream()
			.map(CartItem::getQuantity)
			.toList();
	}
}
