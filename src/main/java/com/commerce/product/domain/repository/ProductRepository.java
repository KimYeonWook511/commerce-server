package com.commerce.product.domain.repository;

import java.util.List;
import java.util.Optional;

import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;

public interface ProductRepository {

	Product save(Product product);

	List<Product> findAllById(Iterable<Long> productIds);

	Optional<Product> findById(Long productId);

	List<Product> findVisibleProducts(List<ProductStatus> statuses);

	Optional<Product> findVisibleProduct(Long productId, List<ProductStatus> statuses);

	Optional<Product> findNotDeletedProduct(Long productId);

	/** 삭제하지 않은 상품을 행 잠금으로 읽는다. 잠금은 트랜잭션이 끝날 때 풀린다 */
	Optional<Product> findNotDeletedByIdForUpdate(Long productId);
}
