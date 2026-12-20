package com.commerce.payment.application.service;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.common.util.UlidGenerator;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 결제 도메인 안에서 끝나는 트랜잭션 단위작업.
 *
 * <p>상태가 바뀐 사실을 남기는 로그가 여기 있다. 판정은 도메인이 하지만 그 판정을 커밋으로 확정하는
 * 것은 이 자리이고, 도메인 안에 로그를 두면 커밋되지 않은 전이까지 남는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

	private static final String PAYMENT_NUMBER_PREFIX = "PAY-";

	private final PaymentRepository paymentRepository;
	private final OrderRepository orderRepository;
	private final OrderPaymentDeadline orderPaymentDeadline;

	/**
	 * 앞 결제 대기를 중단으로 끝내 활성 슬롯을 비우고 새 결제가 그 자리를 잡는다.
	 *
	 * <p>둘이 한 트랜잭션인 것이 이 메서드의 이유다. 나누면 두 커밋 사이에 다른 요청이 슬롯을 잡을 수
	 * 있고, 앞엣것만 커밋되면 앞 결제는 종결됐는데 회원은 결제창을 못 받는 상태가 남는다.
	 *
	 * <p>상태로 가르지 않는다. 다시 읽은 앞 시도가 결제 대기가 아니면 전이가 거부되고, 낙관 락에 지거나
	 * 유일 제약에 부딪혀도 그대로 던진다. 어느 경우든 부르는 쪽이 처음부터 다시 판정한다.
	 */
	@Transactional
	public Payment start(Long orderId, Long memberId, PaymentPg pg, String idempotencyKey, long amount) {
		paymentRepository.findActiveByOrderId(orderId).ifPresent(this::supersede);
		return create(orderId, memberId, pg, idempotencyKey, amount);
	}

	private void supersede(Payment active) {
		active.expire(PaymentCloseCode.SUPERSEDED);
		// 충돌을 이 자리에서 확정하는 저장이자, 슬롯을 비우는 갱신을 새 결제의 삽입보다 먼저 내보내는 저장이다.
		paymentRepository.saveChecked(active);
	}

	/**
	 * 결제창 금액이 주문 금액과 다르면 승인을 보내지 않고 실패로 끝낸다. 다시 읽은 시도가 결제 대기가 아니면
	 * 금액이 같아도 전이가 거부되고, 부르는 쪽이 처음부터 다시 판정한다.
	 *
	 * @param now 이 쓰기 직전에 읽은 시각. 이때 결제할 수 없는 주문이면 거부한다
	 * @return 끝냈으면 true, 두 금액이 같아 바꾸지 않았으면 false
	 */
	@Transactional
	public boolean failBeforeCall(Long id, long windowAmount, long orderAmount, LocalDateTime now) {
		Payment payment = load(id);
		rejectIfOrderUnpayable(payment, now);
		if (!payment.failBeforeCall(windowAmount, orderAmount)) {
			return false;
		}
		paymentRepository.saveChecked(payment);
		log.info("결제창 금액이 달라 결제 실패 종결 paymentId={} orderId={} windowAmount={} orderAmount={}",
			id, payment.getOrderId(), windowAmount, orderAmount);
		return true;
	}

	/**
	 * 승인 호출 직전. 결제 키를 담고 승인 요청 시각을 찍는다. 부르기 전에 따로 커밋하므로 응답을 못
	 * 받아도 그 결제를 다시 확인할 결제 키가 우리 쪽에 남는다.
	 *
	 * <p>이 저장에 지면 부르는 쪽이 결제사를 부르지 않고 처음부터 다시 판정한다. 승인 요청 시각에 결제할 수
	 * 없는 주문이면 거부한다.
	 *
	 * <p>주문 행을 먼저 잠근 뒤 판정한다. 같은 주문의 만료가 겹치면 그 커밋을 기다렸다가 취소를 보고 결제사를
	 * 부르지 않는다. 만료도 주문 → 결제 순으로 잡으므로 서로 기다리다 데드락에 빠지지 않는다.
	 */
	@Transactional
	public Payment markInProgress(Long id, String pgPaymentKey, LocalDateTime approvalRequestedAt) {
		Payment payment = load(id);
		Order order = orderRepository.findByIdForUpdate(payment.getOrderId())
			.orElseThrow(() -> new IllegalStateException("결제 시도의 주문이 없다 paymentId=" + payment.getId()));
		rejectIfUnpayable(payment, order, approvalRequestedAt);
		payment.markInProgress(pgPaymentKey, approvalRequestedAt);
		return paymentRepository.saveChecked(payment);
	}

	/**
	 * 승인 답으로 결과를 판단할 수 없다.
	 *
	 * @return 바꿨으면 true, 확인 중이 아니라 바꾸지 않았으면 false
	 */
	@Transactional
	public boolean markUnknown(Long id, boolean rejectedWithoutReason, String failureReason) {
		Payment payment = load(id);
		if (!payment.markUnknown(rejectedWithoutReason, failureReason)) {
			return false;
		}
		paymentRepository.saveChecked(payment);
		log.info("승인 결과 불명 paymentId={} orderId={} rejectedWithoutReason={}",
			id, payment.getOrderId(), rejectedWithoutReason);
		return true;
	}

	/**
	 * 결제사가 그 답만으로 승인되지 않았다는 것이 분명한 거절을 줬다. 슬롯이 풀려 회원이 그 주문을 다시
	 * 결제할 수 있다.
	 *
	 * @return 끝냈으면 true, 확인 중이 아니라 바꾸지 않았으면 false
	 */
	@Transactional
	public boolean decline(Long id, String failureReason) {
		Payment payment = load(id);
		if (!payment.decline(failureReason)) {
			return false;
		}
		paymentRepository.saveChecked(payment);
		log.info("결제 실패 종결 paymentId={} orderId={} closeCode={}",
			id, payment.getOrderId(), payment.getCloseCode());
		return true;
	}

	/**
	 * 다시 확인한 답이 실패를 정했다.
	 *
	 * @return 끝냈으면 true, 확인 중이 아니라 바꾸지 않았으면 false
	 */
	@Transactional
	public boolean failByLookup(Long id, PaymentCloseCode closeCode, PgLookupAnswer answer, String closeDetail) {
		Payment payment = load(id);
		if (!payment.failByLookup(closeCode, answer, closeDetail)) {
			return false;
		}
		paymentRepository.saveChecked(payment);
		log.info("다시 확인으로 결제 실패 종결 paymentId={} orderId={} closeCode={}",
			id, payment.getOrderId(), closeCode);
		return true;
	}

	/**
	 * 대사가 이 건을 집었다. 결제사를 부르기 전에 따로 커밋한다 — 결과 반영과 한 트랜잭션으로 묶으면
	 * 호출이나 응답 처리가 깨졌을 때 집은 사실까지 롤백되어 회차가 오르지 않고, 다시 집는 간격이 첫 값에
	 * 머물러 장애가 길어질수록 결제사를 더 세게 두드린다.
	 *
	 * <p>두 방어가 서로 다른 창을 막는다. 앞선 주기의 갱신이 아직 커밋 전이면 이 저장에서 낙관 락이
	 * 걸리고, 이미 커밋됐으면 집을 때 본 회차와 달라져 도메인이 거른다 — 다시 읽는 이 자리는 그 커밋된
	 * 값을 그대로 보므로 버전이 어긋나지 않는다.
	 *
	 * @return 집은 결제. 다른 주기가 이미 집었으면 비어 있다
	 */
	@Transactional
	public Optional<Payment> recordReconciled(Long id, int expectedReconcileCount, LocalDateTime pickedAt) {
		Payment payment = load(id);
		if (!payment.recordReconciled(expectedReconcileCount, pickedAt)) {
			return Optional.empty();
		}
		return Optional.of(paymentRepository.saveChecked(payment));
	}

	/** 통지를 보낸 뒤에 남긴다. 먼저 남기면 전송이 실패했을 때 알린 것으로 남아 다시 알리지 않는다 */
	@Transactional
	public void recordNotified(Long id, LocalDateTime notifiedAt) {
		Payment payment = load(id);
		payment.recordNotified(notifiedAt);
		paymentRepository.saveChecked(payment);
	}

	/**
	 * 판정과 이 쓰기 사이에 만료 시점이 지났으면 바꾸지 않는다. 응답이 다시 주문하라고 답할 때와 같은 판정을 써야
	 * 둘이 갈라지지 않는다.
	 *
	 * <p>결제 대기인지를 먼저 본다. 이미 확인 중이 된 시도에 늦게 닿은 승인 요청은 전이 거부로 다시 판정해 지금
	 * 상태를 받아야 한다. 결제 대기는 그 주문의 활성 자리를 차지하므로 확인 중인 다른 시도가 없다.
	 */
	private void rejectIfOrderUnpayable(Payment payment, LocalDateTime now) {
		if (payment.getStatus() != PaymentStatus.READY) {
			return;
		}
		Order order = orderRepository.findById(payment.getOrderId())
			.orElseThrow(() -> new IllegalStateException("결제 시도의 주문이 없다 paymentId=" + payment.getId()));
		rejectIfUnpayable(payment, order, now);
	}

	private void rejectIfUnpayable(Payment payment, Order order, LocalDateTime now) {
		if (payment.getStatus() != PaymentStatus.READY) {
			return;
		}
		if (order.isUnpayable(now, orderPaymentDeadline, false)) {
			throw new PaymentException(PaymentErrorCode.ORDER_NOT_PAYABLE);
		}
	}

	/** 앞 결제가 없을 때의 생성. 결제사에 보낼 결제 번호를 새로 발급하고 그 자리에서 활성 슬롯을 잡는다 */
	private Payment create(Long orderId, Long memberId, PaymentPg pg, String idempotencyKey, long amount) {
		Payment payment = Payment.start(orderId, memberId, pg, generatePaymentNumber(), idempotencyKey, amount);
		return paymentRepository.save(payment);
	}

	private String generatePaymentNumber() {
		return PAYMENT_NUMBER_PREFIX + UlidGenerator.generate();
	}

	/**
	 * 단위작업은 내부 식별자로 다시 로드한다. 밖에서 온 값으로 한 건을 집는 조회는 소유 확인이 새지
	 * 않았는지 대조하는 기준이라 그 개수를 늘리지 않는다.
	 */
	private Payment load(Long id) {
		return paymentRepository.findById(id)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
	}
}
