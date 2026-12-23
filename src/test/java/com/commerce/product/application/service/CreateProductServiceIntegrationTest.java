package com.commerce.product.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.domain.repository.StockRepository;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/** 상품과 재고 행이 함께 커밋되고 함께 롤백되는지는 실제 트랜잭션에서만 드러나므로 DB 위에서 본다. */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class CreateProductServiceIntegrationTest {

	@Autowired
	private CreateProductService createProductService;

	@MockitoSpyBean
	private StockRepository stockRepository;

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

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(stockPersistence, productPersistence);
	}

	@DisplayName("상품을 등록하면 수량 0인 재고 행이 하나 생기고 재고 변경 이력은 없다")
	@Test
	void createProduct_whenCommitted_createsSingleZeroStockWithoutHistory() {
		// when
		Long productId = createProductService.createProduct(command()).getProductId();

		// then
		assertThat(stockPersistence.count()).isEqualTo(1);
		Stock stock = stockPersistence.findByProductId(productId).orElseThrow();
		assertThat(stock.getQuantity()).isZero();
		assertThat(stockHistoryRepository.findAllByStockIdOrderByCreatedAtDesc(stock.getId())).isEmpty();
	}

	@DisplayName("재고 행 저장이 실패하면 상품도 남지 않는다")
	@Test
	void createProduct_whenStockSaveFails_rollsBackProduct() {
		// given
		willThrow(new DataAccessResourceFailureException("stock save failed"))
			.given(stockRepository).save(any(Stock.class));

		// when & then
		assertThatThrownBy(() -> createProductService.createProduct(command()))
			.isInstanceOf(DataAccessResourceFailureException.class);
		assertThat(productPersistence.count()).isZero();
		assertThat(stockPersistence.count()).isZero();
	}

	private static ProductWriteCommand command() {
		return ProductWriteCommand.builder().name("product").price(10_000).status(ProductStatus.ON_SALE).build();
	}
}
