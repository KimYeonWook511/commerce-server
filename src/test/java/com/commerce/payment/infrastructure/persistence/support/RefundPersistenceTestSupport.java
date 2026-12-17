package com.commerce.payment.infrastructure.persistence.support;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReviewCode;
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

	/** 상태를 바꾼다. 전이 메서드는 근거 값을 요구해 원하는 상태를 바로 만들 때 행을 직접 고친다 */
	public void overrideStatus(Long refundId, RefundStatus status) {
		jdbcTemplate.update("UPDATE tbl_refund SET status = ? WHERE id = ?", status.name(), refundId);
	}

	/** 사람이 처리하는 상태와 그 까닭을 담는다 */
	public void overrideManualReview(Long refundId, RefundReviewCode reviewCode) {
		jdbcTemplate.update("UPDATE tbl_refund SET status = 'MANUAL_REVIEW', review_code = ? WHERE id = ?",
			reviewCode.name(), refundId);
	}

	/** 운영자 환불 대상인 상태와 그 까닭, 환불 거절 사유를 담는다 */
	public void overrideManualReview(Long refundId, RefundReviewCode reviewCode, String rejectReason) {
		jdbcTemplate.update(
			"UPDATE tbl_refund SET status = 'MANUAL_REVIEW', review_code = ?, reject_reason = ? WHERE id = ?",
			reviewCode.name(), rejectReason, refundId);
	}

	/** 결제사 취소가 둘 이상이었다고 담는다 */
	public void overridePgDuplicateCancel(Long refundId) {
		jdbcTemplate.update("UPDATE tbl_refund SET pg_duplicate_cancel = true WHERE id = ?", refundId);
	}

	/** 결제사 취소로 완료된 상태를 담는다. 사람이 처리를 거쳤으면 그 까닭이 남는다 */
	public void overrideCompletedByPg(Long refundId, String pgTransactionId, RefundReviewCode reviewCode) {
		jdbcTemplate.update(
			"UPDATE tbl_refund SET status = 'SUCCEEDED', pg_transaction_id = ?, review_code = ? WHERE id = ?",
			pgTransactionId, reviewCode == null ? null : reviewCode.name(), refundId);
	}

	/** 마지막으로 보낸 시각을 옮긴다 */
	public void moveLastRequestedAt(Long refundId, LocalDateTime lastRequestedAt) {
		jdbcTemplate.update("UPDATE tbl_refund SET last_requested_at = ? WHERE id = ?", lastRequestedAt, refundId);
	}

	/** 마지막으로 보낸 결제사 취소의 답의 뜻을 담는다. 비우려면 null을 준다 */
	public void overridePendingAnswer(Long refundId, RefundPendingAnswer pendingAnswer) {
		jdbcTemplate.update("UPDATE tbl_refund SET pending_answer = ? WHERE id = ?",
			pendingAnswer == null ? null : pendingAnswer.name(), refundId);
	}

	/** 운영자 환불이 집거나 보내기 직전 확인을 커밋한 시각을 담는다. 운영자 환불이 도중에 멈춘 행을 만든다 */
	public void overrideRetryStartedAt(Long refundId, LocalDateTime retryStartedAt) {
		jdbcTemplate.update("UPDATE tbl_refund SET retry_started_at = ? WHERE id = ?", retryStartedAt, refundId);
	}

	/** 마지막으로 알린 시각을 옮긴다 */
	public void moveLastNotifyAt(Long refundId, LocalDateTime lastNotifyAt) {
		jdbcTemplate.update("UPDATE tbl_refund SET last_notify_at = ? WHERE id = ?", lastNotifyAt, refundId);
	}
}
