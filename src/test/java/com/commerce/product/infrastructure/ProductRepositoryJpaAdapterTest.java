package com.commerce.product.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;

import com.commerce.product.infrastructure.persistence.JpaProductRepository;
import jakarta.persistence.EntityManager;

@DataJpaTest
@Import(JpaConfig.class)
@ActiveProfiles("test")
class ProductRepositoryJpaAdapterTest {

	@Autowired
	private JpaProductRepository productRepository;

	@Autowired
	private EntityManager entityManager;

	@DisplayName("목록은 판매 상태가 주어진 목록 안이고 삭제되지 않은 상품만 세고 읽는다")
	@Test
	void findListed_whenMixedProducts_returnOnlyGivenStatusesNotDeleted() {
		// given
		Product onSaleProduct = productRepository.save(createProduct("on-sale-product", ProductStatus.ON_SALE));
		Product soldOutProduct = productRepository.save(createProduct("sold-out-product", ProductStatus.SOLD_OUT));
		productRepository.save(createProduct("stopped-product", ProductStatus.STOPPED));
		Product deletedProduct = createProduct("deleted-product", ProductStatus.ON_SALE);
		deletedProduct.softDelete();
		productRepository.saveAndFlush(deletedProduct);
		entityManager.clear();

		// when
		long count = productRepository.countListed(ProductStatus.publicStatuses(), null);
		List<Product> results = productRepository.findListed(
			ProductStatus.publicStatuses(),
			null,
			PageRequest.of(0, 20)
		);

		// then
		assertThat(count).isEqualTo(2);
		assertThat(results)
			.extracting(Product::getId)
			.containsExactlyInAnyOrder(onSaleProduct.getId(), soldOutProduct.getId());
	}

	@DisplayName("공개 상품 상세 조회는 판매중지 또는 삭제 상품을 조회하지 않는다")
	@Test
	void findByIdPublicProduct_whenStoppedOrDeleted_returnEmpty() {
		// given
		Product stoppedProduct = productRepository.save(createProduct("stopped-product", ProductStatus.STOPPED));
		Product deletedProduct = createProduct("deleted-product", ProductStatus.ON_SALE);
		deletedProduct.softDelete();
		Product savedDeletedProduct = productRepository.saveAndFlush(deletedProduct);
		entityManager.clear();

		// when & then
		assertThat(productRepository.findVisibleProduct(
			stoppedProduct.getId(),
			ProductStatus.publicStatuses()
		)).isEmpty();
		assertThat(productRepository.findVisibleProduct(
			savedDeletedProduct.getId(),
			ProductStatus.publicStatuses()
		)).isEmpty();
	}

	@DisplayName("잠가 읽기는 판매 중지 상품도 읽고 삭제한 상품은 읽지 않는다")
	@Test
	void findNotDeletedByIdForUpdate_whenStoppedOrDeleted_returnOnlyNotDeleted() {
		// given
		Product stoppedProduct = productRepository.save(createProduct("stopped-product", ProductStatus.STOPPED));
		Product deletedProduct = createProduct("deleted-product", ProductStatus.ON_SALE);
		deletedProduct.softDelete();
		Product savedDeletedProduct = productRepository.saveAndFlush(deletedProduct);
		entityManager.clear();

		// when & then
		assertThat(productRepository.findNotDeletedByIdForUpdate(stoppedProduct.getId())).isPresent();
		assertThat(productRepository.findNotDeletedByIdForUpdate(savedDeletedProduct.getId())).isEmpty();
	}

	private Product createProduct(String name, ProductStatus status) {
		return Product.create(name, 1000, null, null, status);
	}
}
