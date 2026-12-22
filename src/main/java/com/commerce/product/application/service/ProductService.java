package com.commerce.product.application.service;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.product.application.dto.AdminProductResult;
import com.commerce.product.application.dto.ProductDetailResult;
import com.commerce.product.application.dto.ProductListQuery;
import com.commerce.product.application.dto.ProductPageResult;
import com.commerce.product.application.dto.ProductSummaryResult;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductRules;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.domain.exception.ProductErrorCode;
import com.commerce.product.domain.exception.ProductException;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.domain.repository.StockRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 상품 도메인 안에서 끝나는 조회와 등록·수정·삭제. 수정과 삭제는 상품 행을 잠가 읽어, 먼저 커밋된 삭제를 보고
 * 없는 상품으로 답하고 겹친 수정끼리 값이 섞이지 않게 한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProductService {

	/** 목록 한 페이지의 상품 수. 요청으로 바꿀 수 없다 */
	public static final int PAGE_SIZE = 20;

	private static final List<ProductStatus> ADMIN_LIST_STATUSES = List.of(ProductStatus.values());

	private final ProductRepository productRepository;
	private final StockRepository stockRepository;

	/** 반복 읽기 트랜잭션이라 한 응답의 상품 수·상품·재고가 같은 때의 것이다 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ProductPageResult<ProductSummaryResult> getProducts(ProductListQuery query) {
		return page(query, ProductStatus.publicStatuses(), ProductSummaryResult::from);
	}

	/** 구매자 목록과 같고, 판매 중지 상품도 싣는다 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ProductPageResult<AdminProductResult> getAdminProducts(ProductListQuery query) {
		return page(query, ADMIN_LIST_STATUSES, AdminProductResult::from);
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ProductDetailResult getProduct(Long productId) {
		Product product = productRepository.findVisibleProduct(productId, ProductStatus.publicStatuses())
			.orElseThrow(ProductService::notFound);
		return ProductDetailResult.from(product, stockQuantity(product));
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public AdminProductResult getAdminProduct(Long productId) {
		Product product = productRepository.findNotDeletedProduct(productId)
			.orElseThrow(ProductService::notFound);
		return adminResult(product);
	}

	@Transactional
	public AdminProductResult createProduct(ProductWriteCommand command) {
		Product product = productRepository.save(Product.create(
			command.getName(),
			command.getPrice(),
			command.getDescription(),
			command.getImageUrl(),
			command.getStatus()
		));

		log.info("상품 생성 productId={} name={}", product.getId(), product.getName());
		return adminResult(product);
	}

	@Transactional
	public AdminProductResult updateProduct(Long productId, ProductWriteCommand command) {
		Product product = productRepository.findNotDeletedByIdForUpdate(productId)
			.orElseThrow(ProductService::notFound);

		product.update(
			command.getName(),
			command.getPrice(),
			command.getDescription(),
			command.getImageUrl(),
			command.getStatus()
		);
		productRepository.save(product);

		log.info("상품 수정 productId={}", product.getId());
		return adminResult(product);
	}

	@Transactional
	public void deleteProduct(Long productId) {
		Product product = productRepository.findNotDeletedByIdForUpdate(productId)
			.orElseThrow(ProductService::notFound);
		product.softDelete();
		productRepository.save(product);

		log.info("상품 삭제 productId={}", product.getId());
	}

	/**
	 * 건너뛸 수는 상품 수와 견준 뒤에야 long으로 바꾼다. 페이지 번호가 64비트를 넘어도 건너뛸 수가 상품 수 이상이면
	 * 상품을 읽지 않고 빈 목록을 답하고, 그 밖에는 상품 수보다 작아 long에 들어간다.
	 */
	private <T> ProductPageResult<T> page(
		ProductListQuery query,
		List<ProductStatus> statuses,
		BiFunction<Product, Integer, T> toResult
	) {
		String searchKeyword = query.getKeyword() == null ? null : ProductRules.toSearchName(query.getKeyword());
		long totalCount = productRepository.count(statuses, searchKeyword);
		long totalPages = (totalCount + PAGE_SIZE - 1) / PAGE_SIZE;

		BigInteger offset = query.getPage().subtract(BigInteger.ONE).multiply(BigInteger.valueOf(PAGE_SIZE));
		if (offset.compareTo(BigInteger.valueOf(totalCount)) >= 0) {
			return new ProductPageResult<>(totalCount, totalPages, List.of());
		}

		List<Product> products = productRepository.findPage(
			statuses, searchKeyword, query.getSort(), offset.longValueExact(), PAGE_SIZE
		);
		Map<Long, Integer> quantities = stockRepository.findQuantitiesByProductIds(
			products.stream().map(Product::getId).toList()
		);
		List<T> results = products.stream()
			.map(product -> toResult.apply(product, quantities.getOrDefault(product.getId(), 0)))
			.toList();
		return new ProductPageResult<>(totalCount, totalPages, results);
	}

	private AdminProductResult adminResult(Product product) {
		return AdminProductResult.from(product, stockQuantity(product));
	}

	private int stockQuantity(Product product) {
		return stockRepository.findQuantitiesByProductIds(List.of(product.getId()))
			.getOrDefault(product.getId(), 0);
	}

	private static ProductException notFound() {
		return new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
	}
}
