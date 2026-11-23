package com.commerce.product.infrastructure.persistence;

import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.commerce.order.application.port.ProductNameReader;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.repository.ProductRepository;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class ProductNameReaderAdapter implements ProductNameReader {

	private final ProductRepository productRepository;

	@Override
	public Map<Long, String> findNamesByIds(Collection<Long> productIds) {
		if (productIds.isEmpty()) {
			return Map.of();
		}
		return productRepository.findAllById(productIds).stream()
			.collect(Collectors.toMap(Product::getId, Product::getName));
	}
}
