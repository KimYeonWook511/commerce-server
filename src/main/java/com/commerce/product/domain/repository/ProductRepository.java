package com.commerce.product.domain.repository;

import java.util.List;
import java.util.Optional;

import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductSort;
import com.commerce.product.domain.ProductStatus;

public interface ProductRepository {

	Product save(Product product);

	List<Product> findAllById(Iterable<Long> productIds);

	Optional<Product> findById(Long productId);

	/** 삭제하지 않았고 판매 상태가 목록 안인 상품 수. 검색어는 검색용으로 바꾼 값이고 없으면 null이다 */
	long count(List<ProductStatus> statuses, String searchKeyword);

	/** {@link #count}와 같은 조건의 상품을 정렬해 offset만큼 건너뛰고 limit개까지 읽는다. offset은 limit의 배수다 */
	List<Product> findPage(List<ProductStatus> statuses, String searchKeyword, ProductSort sort, long offset, int limit);

	Optional<Product> findVisibleProduct(Long productId, List<ProductStatus> statuses);

	Optional<Product> findNotDeletedProduct(Long productId);

	/** 삭제하지 않은 상품을 행 잠금으로 읽는다. 잠금은 트랜잭션이 끝날 때 풀린다 */
	Optional<Product> findNotDeletedByIdForUpdate(Long productId);
}
