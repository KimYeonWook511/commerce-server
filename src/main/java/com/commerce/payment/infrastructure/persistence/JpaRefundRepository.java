package com.commerce.payment.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.repository.RefundTarget;

public interface JpaRefundRepository extends JpaRepository<Refund, Long> {

	Optional<Refund> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey);

	Optional<Refund> findByPaymentIdAndRequester(Long paymentId, RefundRequester requester);

	// 접수 상태도 승급 시간을 넘기면 대상이다. 결제사로 보내는 코드가 없거나 멈춘 동안 돌려줄 돈이
	// 쌓이는 것을 알리려는 것이다. 사람이 처리해야 하는 건은 승급을 기다리지 않는다. 그 상태 자체가 이미
	// 조치할 것이 남았다는 뜻이고, 사람이 돈을 돌려주면 상태가 바뀌어 저절로 빠진다.
	@Query("""
		SELECT r FROM Refund r
		WHERE (
		    (r.status IN ('READY', 'IN_PROGRESS', 'UNKNOWN') AND r.createdAt < :createdBefore)
		    OR r.status = 'MANUAL_REVIEW'
		  )
		  AND (r.lastNotifyAt IS NULL OR r.lastNotifyAt < :notifiedBefore)
		ORDER BY r.id ASC
		""")
	List<Refund> findNotifyTargets(
		@Param("createdBefore") LocalDateTime createdBefore,
		@Param("notifiedBefore") LocalDateTime notifiedBefore,
		Pageable pageable
	);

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
}
