package com.commerce.payment.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.repository.PendingPaymentRow;
import com.commerce.payment.domain.repository.ReconcileTarget;

public interface JpaPaymentRepository extends JpaRepository<Payment, Long> {

	Optional<Payment> findByActiveOrderKey(Long activeOrderKey);

	Optional<Payment> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey);

	Optional<Payment> findByPaymentNumberAndMemberId(String paymentNumber, Long memberId);

	Optional<Payment> findByPaymentNumber(String paymentNumber);

	@Query("""
		SELECT CASE WHEN COUNT(p) > 0 THEN TRUE ELSE FALSE END FROM Payment p
		WHERE p.orderId = :orderId
		  AND p.status = 'UNKNOWN'
		""")
	boolean existsUnknownByOrderId(@Param("orderId") Long orderId);

	@Query("""
		SELECT p FROM Payment p
		WHERE p.memberId = :memberId
		  AND p.orderId = :orderId
		  AND p.status = 'SUCCEEDED'
		""")
	Optional<Payment> findSucceededByMemberIdAndOrderId(
		@Param("memberId") Long memberId,
		@Param("orderId") Long orderId
	);

	// 활성 슬롯에는 살아 있는 결제만 주문 식별자를 담고 그 값이 유일하므로, 슬롯 값을 그대로 읽으면
	// 막힌 주문 목록이 된다. 중복 제거도 필요 없다.
	// 승인 전 결제는 상태 조건으로만 뺀다. 고르는 조건이 슬롯 열에서 시작해야 그 유일 인덱스를 그대로 탄다.
	@Query("""
		SELECT p.activeOrderKey FROM Payment p
		WHERE p.activeOrderKey IN :orderIds
		  AND p.status <> 'READY'
		""")
	List<Long> findActiveOrderKeysPastApprovalCallIn(@Param("orderIds") Collection<Long> orderIds);

	// 확인 중인 시도는 활성 슬롯을 쥐므로 슬롯 열에서 시작해 그 유일 인덱스를 탄다.
	@Query("""
		SELECT new com.commerce.payment.domain.repository.PendingPaymentRow(p.activeOrderKey, p.paymentNumber)
		FROM Payment p
		WHERE p.activeOrderKey IN :orderIds
		  AND p.status IN ('IN_PROGRESS', 'UNKNOWN')
		""")
	List<PendingPaymentRow> findPendingByActiveOrderKeyIn(@Param("orderIds") Collection<Long> orderIds);

	// (member_id, order_id, status) 인덱스만으로 답하고, 이어 볼 위치부터 주문 번호를 거꾸로 훑는다.
	@Query("""
		SELECT p.orderId FROM Payment p
		WHERE p.memberId = :memberId
		  AND p.orderId < :beforeOrderId
		  AND p.status IN :statuses
		GROUP BY p.orderId
		ORDER BY p.orderId DESC
		""")
	List<Long> findOrderIdsByMemberIdAndStatusIn(
		@Param("memberId") Long memberId,
		@Param("beforeOrderId") Long beforeOrderId,
		@Param("statuses") Collection<PaymentStatus> statuses,
		Pageable pageable
	);

	@Query("""
		SELECT new com.commerce.payment.infrastructure.persistence.OrderAttemptRow(
		  p.orderId, p.status, SUM(p.refundOpenedAmount))
		FROM Payment p
		WHERE p.orderId IN :orderIds
		  AND p.status IN :statuses
		GROUP BY p.orderId, p.status
		""")
	List<OrderAttemptRow> findAttemptRowsByOrderIdIn(
		@Param("orderIds") Collection<Long> orderIds,
		@Param("statuses") Collection<PaymentStatus> statuses
	);

	// 임계 시각과 회차 범위는 코드가 간격표에서 계산해 넘긴다. 그래야 조회에 등호와 부등호만 남아
	// (status, reconcile_count, last_reconcile_at) 인덱스가 그대로 먹는다.
	// 부른 지 대사 유예가 지난 건만 고른다 — 요청 흐름이 아직 응답을 기다리는 중일 수 있다.
	//
	// 대사 대상 조회 둘에는 정렬이 없다. 대상을 개수로 자르지 않아 어차피 다 처리하므로 정렬이 고르는
	// 것을 바꾸지 않고, 인덱스가 주는 순서(회차가 낮은 것 먼저, 같은 회차 안에서는 오래 안 본 것 먼저)가
	// 그대로 처리 순서로 쓸 만하다. 상한이 있는 통지·만료 조회에는 정렬이 남는다 — 그쪽은 정렬이
	// 어느 건을 자를지 정한다.
	//
	// 집은 시각 조건은 회차 간격만 재는 것이 아니다. 같은 주기에 조금 먼저 시작한 다른 서버가 집은 행은 오른
	// 횟수의 창에 다시 걸릴 수 있는데, 간격표의 둘째 값부터의 간격이 그것을 막는다. 걸리면 오른 횟수를 보고 고른
	// 것이라 집을 때의 횟수 재확인과 낙관 락은 그 중복을 막지 못한다.
	@Query("""
		SELECT new com.commerce.payment.domain.repository.ReconcileTarget(p.id, p.reconcileCount)
		FROM Payment p
		WHERE p.status = 'IN_PROGRESS'
		  AND p.reconcileCount >= :minReconcileCount
		  AND p.reconcileCount <= :maxReconcileCount
		  AND p.approvalRequestedAt < :requestedBefore
		  AND (p.lastReconcileAt IS NULL OR p.lastReconcileAt < :reconciledBefore)
		""")
	List<ReconcileTarget> findInProgressReconcileTargets(
		@Param("requestedBefore") LocalDateTime requestedBefore,
		@Param("minReconcileCount") int minReconcileCount,
		@Param("maxReconcileCount") int maxReconcileCount,
		@Param("reconciledBefore") LocalDateTime reconciledBefore
	);

	// 결과를 모르는 건은 빨리 읽어 확정해야 하므로 대사 유예 없이 "아직 안 읽었다"가 곧 대상이다.
	@Query("""
		SELECT new com.commerce.payment.domain.repository.ReconcileTarget(p.id, p.reconcileCount)
		FROM Payment p
		WHERE p.status = 'UNKNOWN'
		  AND p.reconcileCount >= :minReconcileCount
		  AND p.reconcileCount <= :maxReconcileCount
		  AND (p.lastReconcileAt IS NULL OR p.lastReconcileAt < :reconciledBefore)
		""")
	List<ReconcileTarget> findUnknownReconcileTargets(
		@Param("minReconcileCount") int minReconcileCount,
		@Param("maxReconcileCount") int maxReconcileCount,
		@Param("reconciledBefore") LocalDateTime reconciledBefore
	);

	@Query("""
		SELECT p FROM Payment p
		WHERE p.status IN ('IN_PROGRESS', 'UNKNOWN')
		  AND p.approvalRequestedAt < :requestedBefore
		  AND (p.lastNotifyAt IS NULL OR p.lastNotifyAt < :notifiedBefore)
		ORDER BY p.lastNotifyAt ASC NULLS FIRST, p.id ASC
		""")
	List<Payment> findNotifyTargets(
		@Param("requestedBefore") LocalDateTime requestedBefore,
		@Param("notifiedBefore") LocalDateTime notifiedBefore,
		Pageable pageable
	);
}
