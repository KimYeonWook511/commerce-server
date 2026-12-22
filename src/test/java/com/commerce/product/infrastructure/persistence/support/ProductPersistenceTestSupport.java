package com.commerce.product.infrastructure.persistence.support;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import com.commerce.product.domain.Product;
import com.commerce.product.infrastructure.persistence.JpaProductRepository;

import lombok.RequiredArgsConstructor;
import com.commerce.support.CleanupOrder;
import com.commerce.support.PersistenceTestSupport;

@TestComponent
@RequiredArgsConstructor
public class ProductPersistenceTestSupport implements PersistenceTestSupport {

	private final JpaProductRepository productRepository;
	private final JdbcTemplate jdbcTemplate;

	@Override
	public CleanupOrder cleanupOrder() {
		return CleanupOrder.PRODUCT;
	}

	@Override
	public void deleteAllInBatch() {
		productRepository.deleteAllInBatch();
	}

	public Product save(Product product) {
		return productRepository.save(product);
	}

	public Optional<Product> findById(Long productId) {
		return productRepository.findById(productId);
	}

	public long count() {
		return productRepository.count();
	}

	/** 등록한 때를 옮긴다. 감사 컬럼이라 엔티티로는 바꿀 수 없어 행을 직접 고친다 */
	public void moveCreatedAt(Long productId, LocalDateTime createdAt) {
		jdbcTemplate.update("UPDATE tbl_product SET created_at = ? WHERE id = ?", createdAt, productId);
	}
}
