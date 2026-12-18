package com.commerce.payment.domain.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.domain.Pageable;

import com.commerce.payment.domain.Payment;

/**
 * 저장 메서드가 둘인 것은 부르는 쪽이 무엇에 기대는지가 다르기 때문이다. 구현은 같지만 이름 말고는
 * 그 자리가 무엇에 기대는지 드러나지 않아, 평범한 저장으로 바꾸는 순간 조용히 깨진다.
 */
public interface PaymentRepository {

	/**
	 * 낙관 락 충돌을 그대로 전파하는 저장. 결제 테이블의 유일 제약에 부딪히면
	 * {@link com.commerce.payment.domain.exception.DuplicatePaymentAttemptException}을 던진다
	 */
	Payment save(Payment payment);

	/** 낙관 락 충돌을 이 호출 안에서 확정한다. 충돌을 잡아 물러나야 하는 경로가 쓴다 */
	Payment saveChecked(Payment payment);

	Optional<Payment> findById(Long id);

	/** 그 주문의 활성 슬롯을 쥐고 있는 결제 */
	Optional<Payment> findActiveByOrderId(Long orderId);

	/**
	 * 결제 시작 멱등키로 앞서 만든 결제를 찾는다. 유일 제약과 같은 범위로 좁혀야 하므로 회원이 이름에
	 * 든다 — 키만으로 찾으면 같은 문자열을 보낸 다른 회원에게 남의 결제 키와 금액이 그대로 나간다.
	 */
	Optional<Payment> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey);

	/** 회원 요청 경로가 쓰는 결제 번호 조회. 소유 확인이 이 조회를 타고 흐르므로 회원이 이름에 든다 */
	Optional<Payment> findByPaymentNumberAndMemberId(String paymentNumber, Long memberId);

	/**
	 * 드러난 승인의 결제 번호로 그 시도를 찾는다. 다른 결제 번호의 승인이 드러났을 때 그 주인의 시도를 찾는
	 * 자리이며, 정의상 남의 결제일 수 있어 회원으로 좁히지 않는다. 회원 요청 경로가 이것을 그대로 쓰면 소유
	 * 확인이 사라진다.
	 */
	Optional<Payment> findByPaymentNumber(String paymentNumber);

	/** 그 주문에 승인 결과를 모르는 결제가 있나 */
	boolean existsUnknownByOrderId(Long orderId);

	/** 그 회원의 주문에서 성공한 결제 */
	Optional<Payment> findSucceededByMemberIdAndOrderId(Long memberId, Long orderId);

	/**
	 * 주어진 주문들 중 승인을 부른 뒤의 결제(활성 슬롯을 쥔 결제 중 승인 전이 아닌 것)가 걸린 것.
	 * 배치가 부르는 자리라 회원으로 좁히지 않는다
	 */
	Set<Long> findOrderIdsWithPaymentPastApprovalCall(Collection<Long> orderIds);

	/** 주어진 주문 가운데 확인 중인 결제 시도가 걸린 것. 한 주문에 살아 있는 시도는 하나라 주문마다 많아야 한 줄이다 */
	List<PendingPaymentRow> findPendingByOrderIds(Collection<Long> orderIds);

	/** 주어진 주문마다 가장 나중에 시작한 결제 하나 */
	List<Payment> findLatestByOrderIds(Collection<Long> orderIds);

	/**
	 * 승인을 호출하고 응답을 기다리는 결제 중 대사 대상.
	 * 회차별로 나눠 고르고 임계 시각은 코드가 간격표에서 계산해 넘긴다 — 간격 계산을 조회에 넣으면
	 * 판단이 인프라로 새고 인덱스도 범위로 좁히지 못한다. 마지막 회차는 그 이상을 전부 받아 회수가
	 * 멈추지 않게 한다.
	 */
	List<ReconcileTarget> findInProgressReconcileTargets(
		LocalDateTime requestedBefore,
		int minReconcileCount,
		int maxReconcileCount,
		LocalDateTime reconciledBefore
	);

	/** 결과를 모르는 결제 중 대사 대상. 빨리 읽어 확정해야 하므로 대사 유예가 없다 */
	List<ReconcileTarget> findUnknownReconcileTargets(
		int minReconcileCount,
		int maxReconcileCount,
		LocalDateTime reconciledBefore
	);

	/**
	 * 통지 대상. 승급 기준이 승인 요청 시각 하나라 상태를 묶어 고른다.
	 *
	 * <p>알린 적 없는 시도를 먼저, 그다음 마지막으로 알린 시각이 이른 순(같으면 결제 식별자 순)으로 돌려준다.
	 * 대상이 한 주기에 집는 수를 넘게 쌓여도 알린 적 없는 시도가 밀리지 않게 하려는 것이다.
	 */
	List<Payment> findNotifyTargets(
		LocalDateTime requestedBefore,
		LocalDateTime notifiedBefore,
		Pageable pageable
	);
}
