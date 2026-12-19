package com.commerce.payment.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.repository.RefundTarget;
import com.commerce.payment.domain.repository.ReviewRefundRow;

public interface JpaRefundRepository extends JpaRepository<Refund, Long> {

	Optional<Refund> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey);

	Optional<Refund> findByPaymentIdAndRequester(Long paymentId, RefundRequester requester);

	// 완료 알림 조건은 Refund.needsCompletionNotice와 같다. 완료 알림은 보내는 데 성공할 때까지 차례마다 다시 보내므로
	// 마지막으로 알린 시각을 보지 않는다.
	@Query("""
		SELECT r FROM Refund r
		WHERE (r.status = 'SUCCEEDED'
		    AND r.pgTransactionId IS NOT NULL
		    AND r.completionNotifyAt IS NULL
		    AND r.pgDuplicateCancel = true)
		  OR (r.status = 'MANUAL_REVIEW'
		    AND (r.lastNotifyAt IS NULL OR r.lastNotifyAt < :notifiedBefore))
		ORDER BY
		  CASE WHEN r.status = 'SUCCEEDED' THEN 0 WHEN r.lastNotifyAt IS NULL THEN 1 ELSE 2 END,
		  r.lastNotifyAt ASC,
		  r.id ASC
		""")
	List<Refund> findNotifyTargets(@Param("notifiedBefore") LocalDateTime notifiedBefore, Pageable pageable);

	// 한 차례 대상 수를 자르지 않아 정렬은 처리 순서만 정한다.
	@Query("""
		SELECT new com.commerce.payment.domain.repository.RefundTarget(
		    r.id, r.status, r.attemptSeq, r.reconcileCount, r.lastRequestedAt)
		FROM Refund r
		WHERE r.status = 'READY'
		  AND r.createdAt < :openedBefore
		  AND r.createdAt > :sendStopOpenedAtOrBefore
		ORDER BY r.id ASC
		""")
	List<RefundTarget> findDispatchTargets(
		@Param("openedBefore") LocalDateTime openedBefore,
		@Param("sendStopOpenedAtOrBefore") LocalDateTime sendStopOpenedAtOrBefore
	);

	@Query("""
		SELECT new com.commerce.payment.domain.repository.RefundTarget(
		    r.id, r.status, r.attemptSeq, r.reconcileCount, r.lastRequestedAt)
		FROM Refund r
		WHERE r.status = 'UNKNOWN'
		  AND r.reconcileCount >= :minReconcileCount
		  AND r.reconcileCount <= :maxReconcileCount
		  AND (r.lastReconcileAt < :reconciledBefore
		    OR (r.lastReconcileAt IS NULL
		      AND (r.lastRequestedAt IS NULL OR r.lastRequestedAt < :reconciledBefore)))
		  AND r.createdAt > :handOverOpenedAtOrBefore
		ORDER BY r.id ASC
		""")
	List<RefundTarget> findUnknownReconcileTargets(
		@Param("minReconcileCount") int minReconcileCount,
		@Param("maxReconcileCount") int maxReconcileCount,
		@Param("reconciledBefore") LocalDateTime reconciledBefore,
		@Param("handOverOpenedAtOrBefore") LocalDateTime handOverOpenedAtOrBefore
	);

	@Query("""
		SELECT new com.commerce.payment.domain.repository.RefundTarget(
		    r.id, r.status, r.attemptSeq, r.reconcileCount, r.lastRequestedAt)
		FROM Refund r
		WHERE r.status = 'IN_PROGRESS'
		  AND (r.lastRequestedAt IS NULL OR r.lastRequestedAt < :requestedBefore)
		  AND r.createdAt > :handOverOpenedAtOrBefore
		ORDER BY r.id ASC
		""")
	List<RefundTarget> findInProgressReconcileTargets(
		@Param("requestedBefore") LocalDateTime requestedBefore,
		@Param("handOverOpenedAtOrBefore") LocalDateTime handOverOpenedAtOrBefore
	);

	@Query("""
		SELECT new com.commerce.payment.domain.repository.RefundTarget(
		    r.id, r.status, r.attemptSeq, r.reconcileCount, r.lastRequestedAt)
		FROM Refund r
		WHERE r.status IN ('READY', 'IN_PROGRESS', 'UNKNOWN')
		  AND r.createdAt <= :handOverOpenedAtOrBefore
		ORDER BY r.id ASC
		""")
	List<RefundTarget> findHandOverTargets(
		@Param("handOverOpenedAtOrBefore") LocalDateTime handOverOpenedAtOrBefore
	);

	@Query("""
		SELECT new com.commerce.payment.domain.repository.ReviewRefundRow(
		    r.id, p.orderId, p.paymentNumber, r.amount, r.createdAt, r.reviewCode, r.rejectReason)
		FROM Refund r
		JOIN Payment p ON p.id = r.paymentId
		WHERE r.status = 'MANUAL_REVIEW'
		ORDER BY r.createdAt ASC, r.id ASC
		""")
	List<ReviewRefundRow> findReviewRefunds(Pageable pageable);

	@Query("SELECT COUNT(r) FROM Refund r WHERE r.status = 'MANUAL_REVIEW'")
	long countReviewRefunds();

	@Query("""
		SELECT new com.commerce.payment.infrastructure.persistence.OrderRefundRow(
		  p.orderId, p.status, COUNT(r), SUM(CASE WHEN r.status IN :incompleteStatuses THEN 1 ELSE 0 END))
		FROM Refund r
		JOIN Payment p ON p.id = r.paymentId
		WHERE p.orderId IN :orderIds
		  AND p.status IN :paymentStatuses
		GROUP BY p.orderId, p.status
		""")
	List<OrderRefundRow> findRefundRowsByOrderIdIn(
		@Param("orderIds") Collection<Long> orderIds,
		@Param("paymentStatuses") Collection<PaymentStatus> paymentStatuses,
		@Param("incompleteStatuses") Collection<RefundStatus> incompleteStatuses
	);
}
