package com.commerce.stock.infrastructure.persistence;

import java.util.List;
import java.util.Optional;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import com.commerce.stock.domain.StockHistory;
import com.commerce.stock.domain.exception.DuplicateStockIdempotencyKeyException;
import com.commerce.stock.domain.repository.StockHistoryRepository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class StockHistoryRepositoryAdapter implements StockHistoryRepository {

	/** MySQL은 앞에 테이블 이름을 붙여 알린다 */
	private static final String UK_OPERATOR_IDEMPOTENCY = "uk_stock_history_operator_idempotency";

	private final JpaStockHistoryRepository jpaStockHistoryRepository;

	/**
	 * 재고 멱등 키의 유일 제약 위반만 도메인 예외로 옮긴다. 나머지 무결성 위반은 결함이라 그대로 올려 안전망이 받게
	 * 한다.
	 */
	@Override
	public StockHistory save(StockHistory stockHistory) {
		try {
			return jpaStockHistoryRepository.saveAndFlush(stockHistory);
		} catch (DataIntegrityViolationException ex) {
			if (violatesOperatorIdempotencyUnique(ex)) {
				throw new DuplicateStockIdempotencyKeyException();
			}
			throw ex;
		}
	}

	private static boolean violatesOperatorIdempotencyUnique(DataIntegrityViolationException ex) {
		return ex.getCause() instanceof ConstraintViolationException cause
			&& cause.getConstraintName() != null
			&& cause.getConstraintName().toLowerCase().contains(UK_OPERATOR_IDEMPOTENCY);
	}

	@Override
	public Optional<StockHistory> findByOperatorMemberIdAndIdempotencyKey(Long operatorMemberId, String idempotencyKey) {
		return jpaStockHistoryRepository.findByOperatorMemberIdAndIdempotencyKey(operatorMemberId, idempotencyKey);
	}

	@Override
	public long countByProductId(Long productId) {
		return jpaStockHistoryRepository.countByProductId(productId);
	}

	@Override
	public List<StockHistory> findPageByProductId(Long productId, long offset, int limit) {
		if (offset < 0 || limit < 1 || offset % limit != 0) {
			throw new IllegalArgumentException("Offset must be a non-negative multiple of limit.");
		}
		return jpaStockHistoryRepository.findAllByProductIdOrderByIdDesc(
			productId, PageRequest.of(Math.toIntExact(offset / limit), limit));
	}
}
