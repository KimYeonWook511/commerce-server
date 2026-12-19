package com.commerce.payment.infrastructure.persistence;

import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import com.commerce.order.application.port.OrderHistoryPaymentReader;
import com.commerce.order.application.port.dto.OrderHistoryPaymentFacts;
import com.commerce.order.application.port.dto.OrderHistoryPaymentFacts.RefundFacts;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.RefundStatus;

import lombok.RequiredArgsConstructor;

/**
 * 주문 내역이 묻는 결제 사실을 결제·환불 테이블에서 읽는다.
 *
 * <p>확인 중·완료·받아들이지 않음과 보일 만한 상태 집합을 이 한 곳에서 {@link PaymentStatus}로 만들어 쿼리 인자로
 * 넘긴다. 쿼리마다 상태 이름을 적으면 확인 중의 뜻이 바뀔 때 목록이 고르는 주문과 구분이 어긋난다.
 */
@Component
@RequiredArgsConstructor
public class OrderHistoryPaymentReaderAdapter implements OrderHistoryPaymentReader {

	private static final Set<PaymentStatus> PENDING_STATUSES = statusesWhere(PaymentStatus::isPending);
	private static final Set<PaymentStatus> REFUNDING_STATUSES =
		EnumSet.of(PaymentStatus.SUCCEEDED, PaymentStatus.REJECTED);
	private static final Set<PaymentStatus> VISIBLE_STATUSES = statusesWhere(
		status -> PENDING_STATUSES.contains(status) || REFUNDING_STATUSES.contains(status));
	private static final Set<RefundStatus> INCOMPLETE_REFUND_STATUSES = Arrays.stream(RefundStatus.values())
		.filter(status -> !status.isCompleted())
		.collect(Collectors.toCollection(() -> EnumSet.noneOf(RefundStatus.class)));

	private final JpaPaymentRepository jpaPaymentRepository;
	private final JpaRefundRepository jpaRefundRepository;

	@Override
	public List<Long> findVisibleOrderIds(Long memberId, Long beforeOrderId, int limit) {
		return jpaPaymentRepository.findOrderIdsByMemberIdAndStatusIn(
			memberId,
			beforeOrderId == null ? Long.MAX_VALUE : beforeOrderId,
			VISIBLE_STATUSES,
			PageRequest.of(0, limit)
		);
	}

	@Override
	public Map<Long, OrderHistoryPaymentFacts> findFactsByOrderIds(Collection<Long> orderIds) {
		if (orderIds.isEmpty()) {
			return Map.of();
		}
		Map<Long, List<OrderAttemptRow>> attempts = jpaPaymentRepository
			.findAttemptRowsByOrderIdIn(orderIds, VISIBLE_STATUSES).stream()
			.collect(Collectors.groupingBy(OrderAttemptRow::orderId));
		Map<Long, List<OrderRefundRow>> refunds = jpaRefundRepository
			.findRefundRowsByOrderIdIn(orderIds, REFUNDING_STATUSES, INCOMPLETE_REFUND_STATUSES).stream()
			.collect(Collectors.groupingBy(OrderRefundRow::orderId));

		Map<Long, OrderHistoryPaymentFacts> facts = new HashMap<>();
		attempts.forEach((orderId, rows) -> {
			List<OrderRefundRow> refundRows = refunds.getOrDefault(orderId, List.of());
			facts.put(orderId, new OrderHistoryPaymentFacts(
				rows.stream().anyMatch(row -> PENDING_STATUSES.contains(row.status())),
				rows.stream().anyMatch(row -> row.status() == PaymentStatus.SUCCEEDED),
				rows.stream().anyMatch(row -> row.status() == PaymentStatus.REJECTED),
				refundFacts(rows, refundRows, PaymentStatus.SUCCEEDED),
				refundFacts(rows, refundRows, PaymentStatus.REJECTED)
			));
		});
		return facts;
	}

	private static RefundFacts refundFacts(
		List<OrderAttemptRow> attempts,
		List<OrderRefundRow> refunds,
		PaymentStatus paymentStatus
	) {
		long amount = attempts.stream()
			.filter(row -> row.status() == paymentStatus)
			.mapToLong(OrderAttemptRow::refundOpenedAmount)
			.sum();
		return refunds.stream()
			.filter(row -> row.paymentStatus() == paymentStatus)
			.findFirst()
			.map(row -> new RefundFacts(amount, row.refundCount(), row.incompleteCount() > 0))
			.orElse(new RefundFacts(amount, 0, false));
	}

	private static Set<PaymentStatus> statusesWhere(Predicate<PaymentStatus> condition) {
		return Arrays.stream(PaymentStatus.values())
			.filter(condition)
			.collect(Collectors.toCollection(() -> EnumSet.noneOf(PaymentStatus.class)));
	}
}
