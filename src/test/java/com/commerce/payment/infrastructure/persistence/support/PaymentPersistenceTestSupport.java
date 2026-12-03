package com.commerce.payment.infrastructure.persistence.support;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.infrastructure.persistence.JpaPaymentRepository;
import com.commerce.support.CleanupOrder;
import com.commerce.support.PersistenceTestSupport;

import lombok.RequiredArgsConstructor;

@TestComponent
@RequiredArgsConstructor
public class PaymentPersistenceTestSupport implements PersistenceTestSupport {

	private final JpaPaymentRepository jpaPaymentRepository;
	private final JdbcTemplate jdbcTemplate;

	@Override
	public CleanupOrder cleanupOrder() {
		return CleanupOrder.PAYMENT;
	}

	@Override
	public void deleteAllInBatch() {
		jpaPaymentRepository.deleteAllInBatch();
	}

	public Payment save(Payment payment) {
		return jpaPaymentRepository.saveAndFlush(payment);
	}

	public Optional<Payment> findByPaymentNumber(String paymentNumber) {
		return jpaPaymentRepository.findByPaymentNumber(paymentNumber);
	}

	public Optional<Payment> findById(Long id) {
		return jpaPaymentRepository.findById(id);
	}

	public Optional<Payment> findActiveByOrderId(Long orderId) {
		return jpaPaymentRepository.findByActiveOrderKey(orderId);
	}

	public List<Payment> findAll() {
		return jpaPaymentRepository.findAll();
	}

	public long count() {
		return jpaPaymentRepository.count();
	}

	/** 시도를 만든 시각을 옮긴다. 감사 컬럼이라 엔티티로는 바꿀 수 없어 행을 직접 고친다 */
	public void moveCreatedAt(Long paymentId, LocalDateTime createdAt) {
		jdbcTemplate.update("UPDATE tbl_payment SET created_at = ? WHERE id = ?", createdAt, paymentId);
	}
}
