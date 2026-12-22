package com.commerce.product.application.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.product.application.dto.AdminProductDeleteResult;
import com.commerce.product.application.dto.AdminProductResult;
import com.commerce.product.application.dto.ProductDetailResult;
import com.commerce.product.application.dto.ProductSummaryResult;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.domain.Product;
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

	private final ProductRepository productRepository;
	private final StockRepository stockRepository;

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public List<ProductSummaryResult> getProducts() {
		return productRepository.findVisibleProducts(ProductStatus.publicStatuses())
			.stream()
			.map(ProductSummaryResult::from)
			.toList();
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ProductDetailResult getProduct(Long productId) {
		Product product = productRepository.findVisibleProduct(productId, ProductStatus.publicStatuses())
			.orElseThrow(ProductService::notFound);

		int stockQuantity = stockRepository.findByProductId(productId)
			.map(stock -> stock.getQuantity())
			.orElse(0);

		return ProductDetailResult.from(product, stockQuantity);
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

		log.info("상품 수정 productId={}", product.getId());
		return adminResult(product);
	}

	@Transactional
	public AdminProductDeleteResult deleteProduct(Long productId) {
		Product product = productRepository.findNotDeletedByIdForUpdate(productId)
			.orElseThrow(ProductService::notFound);
		product.softDelete();

		log.info("상품 삭제 productId={}", product.getId());
		return AdminProductDeleteResult.of(product.getId());
	}

	private AdminProductResult adminResult(Product product) {
		int stockQuantity = stockRepository.findQuantitiesByProductIds(List.of(product.getId()))
			.getOrDefault(product.getId(), 0);
		return AdminProductResult.from(product, stockQuantity);
	}

	private static ProductException notFound() {
		return new ProductException(ProductErrorCode.PRODUCT_NOT_FOUND);
	}
}
