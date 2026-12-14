package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.commerce.common.retry.ContentionRetry;
import com.commerce.payment.application.dto.OtherApprovalResult;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.port.dto.PgPaymentSnapshot;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.support.PaymentContention;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.policy.ApprovalDecision;
import com.commerce.payment.domain.policy.PgLookupAction;
import com.commerce.payment.domain.policy.PgLookupVerdict;
import com.commerce.payment.domain.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 확인 중인 시도를 결제 키로 다시 확인해 그 답대로 정한다. 승인 요청 안의 다시 확인과 대사가 이 한 자리를
 * 함께 쓴다. 조회만 하고, 승인을 다시 보낼지는 돌려준 답으로 대사가 정한다.
 *
 * <p>트랜잭션을 열지 않는다. 조회는 트랜잭션 밖에서 하고, 답으로 정한 일은 각자의 트랜잭션에서 낙관 락으로
 * 커밋한다. 경합에 지면 시도를 다시 읽어 같은 답으로 다시 판정하고, 끝내 반영하지 못하면 확인 중으로 둔다 —
 * 결제사가 이미 답을 줬으므로 실패로 끝내지 않고 다음 대사가 다시 확인한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResolveLookupUseCase {

	private final PaymentRepository paymentRepository;
	private final PaymentGatewayPort paymentGatewayPort;
	private final PgCallGuard pgCallGuard;
	private final PaymentService paymentService;
	private final PaymentApprovalService paymentApprovalService;
	private final NotificationPort notificationPort;
	private final ContentionRetry contentionRetry;
	private final Clock clock;

	/**
	 * 회원 요청 안에서는 조회 직전에 서킷의 허락을 받는다. 허락하지 않으면 조회하지 않고 확인 중으로 둔다.
	 * 대사는 서킷을 거치지 않는다 — 서킷이 열린 동안 대사까지 멈추면 확인 중인 시도가 풀리지 않는다.
	 *
	 * @return 다시 확인한 답. 그 답을 반영하지 못했어도 돌려준다. 조회하지 못했거나 답을 옮기지 못했으면 답하지 않음이다
	 */
	public PgLookupAnswer resolve(Long paymentId, String pgPaymentKey, PgCallSource source) {
		Optional<Looked> looked = source == PgCallSource.MEMBER_REQUEST
			? lookupWithPermit(pgPaymentKey)
			: Optional.of(lookup(pgPaymentKey, source));
		if (looked.isEmpty()) {
			log.info("서킷이 다시 확인을 막아 확인 중으로 둔다 paymentId={}", paymentId);
			return PgLookupAnswer.unanswered();
		}

		PgLookupAnswer answer;
		try {
			answer = toAnswer(looked.get().result());
		} catch (RuntimeException ex) {
			// 어댑터가 승인으로 나누지 않았어야 할 값이다. 그런 값으로 돈을 확정하지 않는다.
			log.error("다시 확인한 답을 옮기지 못해 확인 중으로 둔다 paymentId={}", paymentId, ex);
			return PgLookupAnswer.unanswered();
		}
		apply(paymentId, answer, looked.get().sentAt());
		return answer;
	}

	/**
	 * 이미 받은 답으로 시도를 정한다. 승인 답도 이 자리로 들어온다 — 승인 답이 다른 결제 번호의 것이면 다시
	 * 확인한 답이 그럴 때와 같이 처리해야 두 길이 다르게 판정하지 않는다.
	 *
	 * @param sentAt 그 답을 받으려고 결제사를 부르기 직전에 읽은 시각
	 */
	public void apply(Long paymentId, PgLookupAnswer answer, LocalDateTime sentAt) {
		Optional<Notice> notice;
		try {
			notice = contentionRetry.run("다시 확인 반영", () -> reflect(paymentId, answer, sentAt),
				PaymentContention::isLoss, PaymentContention::exhausted);
		} catch (RuntimeException ex) {
			log.error("다시 확인한 답을 반영하지 못해 확인 중으로 둔다 paymentId={} outcome={}",
				paymentId, answer.outcome(), ex);
			return;
		}
		notice.ifPresent(this::notifyAfterCommit);
	}

	private Optional<Looked> lookupWithPermit(String pgPaymentKey) {
		Optional<PgCallPermit> acquired = pgCallGuard.tryAcquire();
		if (acquired.isEmpty()) {
			return Optional.empty();
		}
		PgCallPermit permit = acquired.get();
		try {
			Looked looked = lookup(pgPaymentKey, PgCallSource.MEMBER_REQUEST);
			permit.complete(looked.result().gatewayFault());
			return Optional.of(looked);
		} finally {
			permit.release();
		}
	}

	private Looked lookup(String pgPaymentKey, PgCallSource source) {
		LocalDateTime sentAt = LocalDateTime.now(clock);
		return new Looked(paymentGatewayPort.lookup(pgPaymentKey, source), sentAt);
	}

	/**
	 * 시도를 다시 읽어 할 일을 정하고 그 일을 커밋한다. 이긴 쪽이 시도를 끝냈으면 판정이 아무것도 하지 않음으로
	 * 끝난다. 커밋 뒤 알릴 것을 돌려준다.
	 */
	private Optional<Notice> reflect(Long paymentId, PgLookupAnswer answer, LocalDateTime sentAt) {
		Payment attempt = paymentRepository.findById(paymentId)
			.orElseThrow(() -> new IllegalStateException("다시 확인할 시도가 없다 paymentId=" + paymentId));
		PgLookupAction action = PgLookupVerdict.decide(attempt, answer, sentAt);
		return switch (action) {
			case NONE -> {
				log.info("다시 확인한 답으로 바꿀 것이 없다 paymentId={} status={} outcome={}",
					paymentId, attempt.getStatus(), answer.outcome());
				yield Optional.empty();
			}
			case CONFIRM_APPROVAL -> {
				ApprovalDecision decision = paymentApprovalService.complete(
					attempt.getId(), attempt.getOrderId(), answer.approval());
				yield canceledAfterApproval(decision, answer, attempt);
			}
			case CONFIRM_OTHER_AND_FAIL -> confirmOtherAndFail(attempt, answer);
			case FAIL_DECLINED, FAIL_KEY_MISMATCH, FAIL_NOT_FOUND -> {
				paymentService.failByLookup(
					attempt.getId(), action.closeCode(), answer,
					"lookupOutcome=" + answer.outcome() + " lookupPaymentNumber=" + answer.orderId());
				yield Optional.empty();
			}
		};
	}

	/** 그 번호의 시도는 트랜잭션 전에 결제 번호로만 찾는다. 남의 시도일 수 있어 회원으로 거르지 않는다 */
	private Optional<Notice> confirmOtherAndFail(Payment attempt, PgLookupAnswer answer) {
		PgApproval approval = answer.approval();
		Optional<Payment> other = paymentRepository.findByPaymentNumber(approval.paymentNumber());
		OtherApprovalResult result = paymentApprovalService.completeOtherAndFail(
			other.map(Payment::getId).orElse(null),
			other.map(Payment::getOrderId).orElse(null),
			attempt.getId(),
			approval);

		if (other.isPresent()) {
			return canceledAfterApproval(result.otherDecision(), answer, other.get());
		}
		// 결제 번호는 모두 이 서버가 만들므로 결제사가 틀린 답을 줄 때만 온다. 이 시도를 바꾼 쪽만 알려, 겹친
		// 다시 확인이 함께 받아도 알림은 하나다.
		if (!result.thisFailed()) {
			return Optional.empty();
		}
		return Optional.of(new Notice(attempt.getOrderId(), attempt.getPaymentNumber(),
			"드러난 승인의 결제 번호에 맞는 시도가 없다 revealedPaymentNumber=" + approval.paymentNumber()));
	}

	/**
	 * 승인 뒤 결제사에서 취소된 결제를 이번에 완료로 바꿨으면 알린다. 결제사는 밖에서 일어난 취소를 알려 주지
	 * 않아, 알리지 않으면 돈이 돌아간 주문이 결제 완료로 남은 것을 아무도 모른다. 이번에 완료로 바꾼 쪽만
	 * 알리므로 같은 답을 겹쳐 받아도 알림은 하나다. 환불과 주문에 반영하는 일은 환불 기능이 정한다.
	 */
	private Optional<Notice> canceledAfterApproval(ApprovalDecision decision, PgLookupAnswer answer, Payment completed) {
		if (!answer.canceledAfterApproval() || decision.type() != ApprovalDecision.Type.COMPLETE) {
			return Optional.empty();
		}
		return Optional.of(new Notice(completed.getOrderId(), completed.getPaymentNumber(),
			"승인 뒤 결제사에서 취소된 결제를 완료로 확정했다"));
	}

	/** 커밋 뒤에 보낸다. 보내지 못해도 확정은 그대로다 */
	private void notifyAfterCommit(Notice notice) {
		try {
			notificationPort.notifyManualReviewRequired(notice.orderId(), notice.paymentNumber(), notice.reason());
		} catch (RuntimeException ex) {
			log.error("다시 확인 뒤 운영자 알림을 보내지 못했다 orderId={} paymentNumber={}",
				notice.orderId(), notice.paymentNumber(), ex);
		}
	}

	private static PgLookupAnswer toAnswer(PgLookupResult result) {
		return switch (result.outcome()) {
			case NOT_FOUND -> PgLookupAnswer.notFound();
			case UNANSWERED -> PgLookupAnswer.unanswered();
			case FOUND -> {
				PgPaymentSnapshot payment = result.payment();
				yield switch (result.status()) {
					case APPROVED -> PgLookupAnswer.approved(
						payment.toApproval(), result.failureMessage(), result.canceledAfterApproval());
					case NOT_APPROVABLE -> PgLookupAnswer.notApprovable(
						payment.paymentNumber(), payment.amount(), result.failureMessage());
					case AWAITING_APPROVAL -> PgLookupAnswer.awaitingApproval(
						payment.paymentNumber(), payment.amount(), result.failureMessage());
					case NOT_FINISHED -> PgLookupAnswer.notFinished(
						payment.paymentNumber(), payment.amount(), result.failureMessage());
				};
			}
		};
	}

	private record Looked(PgLookupResult result, LocalDateTime sentAt) {
	}

	private record Notice(Long orderId, String paymentNumber, String reason) {
	}
}
