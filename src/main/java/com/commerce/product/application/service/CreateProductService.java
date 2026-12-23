package com.commerce.product.application.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.product.application.dto.AdminProductResult;
import com.commerce.product.application.dto.ProductWriteCommand;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.repository.ProductRepository;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.repository.StockRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 상품과 수량 0인 재고 행을 한 트랜잭션에서 만들어, 재고 행이 없는 상품이 생기지 않게 한다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreateProductService {

	private final ProductRepository productRepository;
	private final StockRepository stockRepository;

	@Transactional
	public AdminProductResult createProduct(ProductWriteCommand command) {
		Product product = productRepository.save(Product.create(
			command.getName(),
			command.getPrice(),
			command.getDescription(),
			command.getImageUrl(),
			command.getStatus()
		));
		Stock stock = stockRepository.save(Stock.create(product.getId(), 0));

		log.info("상품 생성 productId={} name={}", product.getId(), product.getName());
		return AdminProductResult.from(product, stock.getQuantity());
	}
}
