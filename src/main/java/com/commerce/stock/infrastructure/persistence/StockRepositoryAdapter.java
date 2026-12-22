package com.commerce.stock.infrastructure.persistence;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.commerce.stock.domain.Stock;
import com.commerce.stock.domain.repository.StockRepository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class StockRepositoryAdapter implements StockRepository {

	private final JpaStockRepository jpaStockRepository;

	@Override
	public Optional<Stock> findByProductId(Long productId) {
		return jpaStockRepository.findByProductId(productId);
	}

	@Override
	public Optional<Integer> findQuantityByProductId(Long productId) {
		return jpaStockRepository.findQuantityByProductId(productId);
	}

	@Override
	public Map<Long, Integer> findQuantitiesByProductIds(Collection<Long> productIds) {
		Map<Long, Integer> quantities = new HashMap<>();
		if (productIds.isEmpty()) {
			return quantities;
		}
		productIds.forEach(productId -> quantities.put(productId, 0));
		jpaStockRepository.findAllByProductIdIn(productIds)
			.forEach(stock -> quantities.put(stock.getProductId(), stock.getQuantity()));
		return quantities;
	}

	@Override
	public Optional<Stock> findByProductIdWithPessimisticLock(Long productId) {
		return jpaStockRepository.findByProductIdWithPessimisticLock(productId);
	}

	@Override
	public List<Stock> findAllByProductIdInWithPessimisticLock(List<Long> productIds) {
		return jpaStockRepository.findAllByProductIdInWithPessimisticLock(productIds);
	}

	@Override
	public Stock save(Stock stock) {
		return jpaStockRepository.save(stock);
	}
}
