package com.commerce.payment.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Repository;

import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.exception.DuplicatePaymentAttemptException;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.ReconcileTarget;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class PaymentRepositoryAdapter implements PaymentRepository {

	/**
	 * 결제 테이블의 유일 제약 이름은 모두 이 접두어를 갖는다. 셋(활성 슬롯·회원 멱등키·결제 키) 중
	 * 무엇에 부딪혔든 뜻이 같아 이름을 하나하나 가리지 않는다.
	 */
	private static final String UK_PAYMENT_PREFIX = "uk_payment_";

	private final JpaPaymentRepository jpaPaymentRepository;

	/**
	 * 결제의 유일 제약에 부딪힌 것만 도메인 예외로 옮긴다. 활성 슬롯·회원 멱등키·결제 키 중 무엇이든
	 * 같은 자리를 다른 요청이 먼저 잡았다는 뜻이라 회원이 할 일이 같아 하나로 접는다.
	 *
	 * <p>나머지 무결성 위반(필수값 누락·외래 키 등)은 그대로 올려 보내 안전망이 받게 한다 — 회원이 할 수
	 * 있는 일이 없는 결함이고, 같은 응답으로 접으면 조사할 근거가 사라진다. 제약 이름을 볼 수 있는 것이
	 * 이 자리뿐이라 여기서 가른다.
	 */
	@Override
	public Payment save(Payment payment) {
		try {
			return jpaPaymentRepository.saveAndFlush(payment);
		} catch (DataIntegrityViolationException ex) {
			if (violatesUniqueOfPayment(ex)) {
				throw new DuplicatePaymentAttemptException();
			}
			throw ex;
		}
	}

	private boolean violatesUniqueOfPayment(DataIntegrityViolationException ex) {
		return ex.getCause() instanceof ConstraintViolationException cause
			&& cause.getConstraintName() != null
			&& cause.getConstraintName().toLowerCase().contains(UK_PAYMENT_PREFIX);
	}

	/**
	 * 낙관 락 충돌을 이 호출 안에서 확정한다. flush를 어댑터 프레임으로 당겨야 충돌이 여기서 터지고,
	 * 그것을 도메인 예외로 바꿔 트랜잭션 밖의 호출자가 물러날지 전파할지 정할 수 있다.
	 * 충돌 뒤 트랜잭션은 rollback-only이므로 catch 블록에서 추가 쓰기를 하지 않는다.
	 */
	@Override
	public Payment saveChecked(Payment payment) {
		try {
			return jpaPaymentRepository.saveAndFlush(payment);
		} catch (ObjectOptimisticLockingFailureException ex) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
		}
	}

	/**
	 * 이 저장이 뒤 저장보다 먼저 DB에 나가게 한다. Hibernate는 코드에 적힌 줄 순서로 쓰기를 내보내지
	 * 않고 삽입을 갱신보다 먼저 내보내므로, 앞 결제의 슬롯을 비우는 갱신을 먼저 적어도 새 결제의 삽입이
	 * 앞질러 도착해 아직 차 있는 슬롯에 부딪힌다.
	 */
	@Override
	public Payment saveFlushed(Payment payment) {
		return jpaPaymentRepository.saveAndFlush(payment);
	}

	@Override
	public Optional<Payment> findById(Long id) {
		return jpaPaymentRepository.findById(id);
	}

	@Override
	public Optional<Payment> findActiveByOrderId(Long orderId) {
		return jpaPaymentRepository.findByActiveOrderKey(orderId);
	}

	@Override
	public Optional<Payment> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey) {
		return jpaPaymentRepository.findByMemberIdAndIdempotencyKey(memberId, idempotencyKey);
	}

	@Override
	public Optional<Payment> findByPaymentKeyAndMemberId(String paymentKey, Long memberId) {
		return jpaPaymentRepository.findByPaymentKeyAndMemberId(paymentKey, memberId);
	}

	@Override
	public Optional<Payment> findByPaymentKey(String paymentKey) {
		return jpaPaymentRepository.findByPaymentKey(paymentKey);
	}

	@Override
	public boolean existsUnknownByOrderId(Long orderId) {
		return jpaPaymentRepository.existsUnknownByOrderId(orderId);
	}

	@Override
	public Optional<Payment> findSucceededByMemberIdAndOrderId(Long memberId, Long orderId) {
		return jpaPaymentRepository.findSucceededByMemberIdAndOrderId(memberId, orderId);
	}

	@Override
	public Set<Long> findOrderIdsWithPaymentPastApprovalCall(Collection<Long> orderIds) {
		if (orderIds.isEmpty()) {
			return Set.of();
		}
		return new HashSet<>(jpaPaymentRepository.findActiveOrderKeysPastApprovalCallIn(orderIds));
	}

	@Override
	public List<Payment> findLatestByOrderIds(Collection<Long> orderIds) {
		if (orderIds.isEmpty()) {
			return List.of();
		}
		return jpaPaymentRepository.findLatestByOrderIdIn(orderIds);
	}

	@Override
	public List<ReconcileTarget> findInProgressReconcileTargets(
		LocalDateTime requestedBefore,
		int minReconcileCount,
		int maxReconcileCount,
		LocalDateTime reconciledBefore
	) {
		return jpaPaymentRepository.findInProgressReconcileTargets(
			requestedBefore, minReconcileCount, maxReconcileCount, reconciledBefore);
	}

	@Override
	public List<ReconcileTarget> findUnknownReconcileTargets(
		int minReconcileCount,
		int maxReconcileCount,
		LocalDateTime reconciledBefore
	) {
		return jpaPaymentRepository.findUnknownReconcileTargets(
			minReconcileCount, maxReconcileCount, reconciledBefore);
	}

	@Override
	public List<Payment> findNotifyTargets(
		LocalDateTime createdBefore,
		LocalDateTime notifiedBefore,
		Pageable pageable
	) {
		return jpaPaymentRepository.findNotifyTargets(createdBefore, notifiedBefore, pageable);
	}

	@Override
	public List<Payment> findExpireTargets(LocalDateTime createdBefore, Pageable pageable) {
		return jpaPaymentRepository.findExpireTargets(createdBefore, pageable);
	}
}
