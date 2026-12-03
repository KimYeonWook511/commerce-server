package com.commerce.payment.infrastructure.persistence.support;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.JpaRefundRepository;
import com.commerce.support.CleanupOrder;
import com.commerce.support.PersistenceTestSupport;

import lombok.RequiredArgsConstructor;

@TestComponent
@RequiredArgsConstructor
public class RefundPersistenceTestSupport implements PersistenceTestSupport {

	private final JpaRefundRepository jpaRefundRepository;
	private final JdbcTemplate jdbcTemplate;

	@Override
	public CleanupOrder cleanupOrder() {
		return CleanupOrder.REFUND;
	}

	@Override
	public void deleteAllInBatch() {
		jpaRefundRepository.deleteAllInBatch();
	}

	public Refund save(Refund refund) {
		return jpaRefundRepository.saveAndFlush(refund);
	}

	public List<Refund> findAll() {
		return jpaRefundRepository.findAll();
	}

	/** 접수 시각을 옮긴다. 감사 컬럼이라 엔티티로는 바꿀 수 없어 행을 직접 고친다 */
	public void moveCreatedAt(Long refundId, LocalDateTime createdAt) {
		jdbcTemplate.update("UPDATE tbl_refund SET created_at = ? WHERE id = ?", createdAt, refundId);
	}

	/** 상태를 바꾼다. 접수 뒤로 옮기는 전이가 없어 사람이 처리한 상태는 행을 직접 고쳐 만든다 */
	public void overrideStatus(Long refundId, RefundStatus status) {
		jdbcTemplate.update("UPDATE tbl_refund SET status = ? WHERE id = ?", status.name(), refundId);
	}
}
