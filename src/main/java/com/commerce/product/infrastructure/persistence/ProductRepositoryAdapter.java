package com.commerce.product.infrastructure.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductSort;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.repository.ProductRepository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class ProductRepositoryAdapter implements ProductRepository {

	private final JpaProductRepository jpaProductRepository;

	@Override
	public Product save(Product product) {
		return jpaProductRepository.save(product);
	}

	@Override
	public List<Product> findAllById(Iterable<Long> productIds) {
		return jpaProductRepository.findAllById(productIds);
	}

	@Override
	public Optional<Product> findById(Long productId) {
		return jpaProductRepository.findById(productId);
	}

	@Override
	public long count(List<ProductStatus> statuses, String searchKeyword) {
		return jpaProductRepository.countListed(statuses, toPattern(searchKeyword));
	}

	@Override
	public List<Product> findPage(
		List<ProductStatus> statuses,
		String searchKeyword,
		ProductSort sort,
		long offset,
		int limit
	) {
		if (offset < 0 || limit < 1 || offset % limit != 0) {
			throw new IllegalArgumentException("Offset must be a non-negative multiple of limit.");
		}
		PageRequest pageRequest = PageRequest.of(Math.toIntExact(offset / limit), limit, toSort(sort));
		return jpaProductRepository.findListed(statuses, toPattern(searchKeyword), pageRequest);
	}

	@Override
	public Optional<Product> findVisibleProduct(Long productId, List<ProductStatus> statuses) {
		return jpaProductRepository.findVisibleProduct(productId, statuses);
	}

	@Override
	public Optional<Product> findNotDeletedProduct(Long productId) {
		return jpaProductRepository.findNotDeletedProduct(productId);
	}

	@Override
	public Optional<Product> findNotDeletedByIdForUpdate(Long productId) {
		return jpaProductRepository.findNotDeletedByIdForUpdate(productId);
	}

	/** 검색어의 기호를 그 글자로 찾도록 이스케이프 문자와 와일드카드 앞에 이스케이프 문자를 붙이고 앞뒤에 %를 둔다 */
	private static String toPattern(String searchKeyword) {
		if (searchKeyword == null) {
			return null;
		}
		StringBuilder pattern = new StringBuilder("%");
		for (int i = 0; i < searchKeyword.length(); i++) {
			char c = searchKeyword.charAt(i);
			if (c == '\\' || c == '%' || c == '_') {
				pattern.append('\\');
			}
			pattern.append(c);
		}
		return pattern.append('%').toString();
	}

	/** 마지막의 상품 번호 내림차순이 등록한 때가 같은 상품끼리의 순서를 고정한다 */
	private static Sort toSort(ProductSort sort) {
		Sort latest = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
		return switch (sort) {
			case LATEST -> latest;
			case PRICE_ASC -> Sort.by(Sort.Order.asc("price")).and(latest);
			case PRICE_DESC -> Sort.by(Sort.Order.desc("price")).and(latest);
		};
	}
}
