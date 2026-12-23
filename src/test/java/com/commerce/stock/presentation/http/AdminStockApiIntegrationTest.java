package com.commerce.stock.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/** 운영자의 재고 요청을 실제 애플리케이션과 DB 위에서 HTTP로 보내, 거부된 뒤 재고와 이력이 그대로인지까지 본다. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class AdminStockApiIntegrationTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@Autowired
	private StockHistoryRepository stockHistoryRepository;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		willReturn(new AuthenticationContext(1L, Role.ROLE_ADMIN)).given(tokenValidator).validate("admin");
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(stockPersistence, productPersistence);
	}

	@DisplayName("초기 재고 만들기 요청은 성공 응답을 받지 않고 재고와 이력이 그대로다")
	@Test
	void createInitialStock_whenRequested_isNotAcceptedAndChangesNothing() throws Exception {
		// given
		Long productId = productPersistence.save(
			Product.create("product", 10_000, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, 5));

		// when
		int status = mockMvc.perform(post("/admin/products/" + productId + "/stock")
				.header("Authorization", "Bearer admin")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"quantity": 10, "reason": "INBOUND"}
					"""))
			.andReturn().getResponse().getStatus();

		// then
		assertThat(HttpStatus.valueOf(status).isError()).isTrue();
		assertThat(stockPersistence.count()).isEqualTo(1);
		Stock stock = stockPersistence.findByProductId(productId).orElseThrow();
		assertThat(stock.getQuantity()).isEqualTo(5);
		assertThat(stockHistoryRepository.findAllByStockIdOrderByCreatedAtDesc(stock.getId())).isEmpty();
	}
}
