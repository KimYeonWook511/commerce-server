package com.commerce.payment.application.usecase;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.commerce.payment.application.dto.ApprovalOutcome;
import com.commerce.payment.application.dto.ApprovalResult;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgHistoryResult;
import com.commerce.payment.application.port.dto.PgHistoryScope;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PgCallLog;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 회원이 결제창에서 돌아왔다. 결제사에 승인을 요청하고, 응답을 검증해 확정 흐름으로 넘긴다.
 *
 * <p>트랜잭션을 열지 않는다. 결제사 호출이 트랜잭션 안에 있으면 행 락을 쥔 채 외부 응답을 기다리게
 * 되고, 부르기 직전 전이의 낙관 락 충돌도 트랜잭션 밖에서 받아야 물러날 수 있다.
 *
 * <p>결제사를 부르기 전마다 서킷의 허락을 받고, 받은 허락은 어떤 경로로 끝나든 한 번 끝낸다. 끝내지 않은
 * 허락이 하나라도 남으면 반열림의 시험 호출 결과가 다 모이지 않아 모든 승인이 계속 거절된다.
 *
 * <p>확정하지 못한 경우는 모두 "결과 확인 중"으로 답한다. 성공으로 답하면 잡히지 않은 주문을 회원이
 * 기다리게 되고, 실패로 답하면 회원이 다시 결제해 돈이 두 번 나간다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RequestApprovalUseCase {

	private final PaymentRepository paymentRepository;
	private final PaymentGatewayPort paymentGatewayPort;
	private final PgCallGuard pgCallGuard;
	private final PaymentService paymentService;
	private final PgCallLogService pgCallLogService;
	private final ConfirmApprovalUseCase confirmApprovalUseCase;

	public ApprovalResult approve(Long memberId, String paymentKey, String pgPaymentId) {
		// 결제 키와 회원으로 함께 좁힌다. 남의 결제 키를 실으면 그 번호가 있는지조차 드러나지 않는다.
		Payment payment = paymentRepository.findByPaymentKeyAndMemberId(paymentKey, memberId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));

		switch (payment.getStatus()) {
			case SUCCEEDED -> {
				return ApprovalResult.succeeded(payment.getPgPaymentId());
			}
			// 이미 부른 뒤라 결과를 기다리는 중이다. 여기서 다시 부르면 같은 결제에 승인이 두 번 나간다.
			case IN_PROGRESS, UNKNOWN -> throw new PaymentException(PaymentErrorCode.PAYMENT_RESULT_PENDING);
			// 우리가 종결해도 결제사 쪽 예약은 살아 있어 옛 결제창의 인증이 여기로 돌아온다.
			case FAILED, REJECTED, EXPIRED -> throw new PaymentException(closedAttemptError(payment));
			case READY -> {
				// 아래로 이어간다.
			}
		}

		// 상태를 본 뒤라 서킷이 열려 있어도 이미 결과가 난 결제는 위의 응답을 그대로 받는다. 진행 중 전이
		// 앞이라 거절된 결제는 READY로 남아 회원이 같은 승인을 다시 보낼 수 있다.
		PgCallPermit permit = pgCallGuard.tryAcquire()
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE));
		try {
			return callAndResolve(payment, pgPaymentId, permit);
		} finally {
			// 결과를 알린 허락에는 아무 일도 하지 않는다. 진행 중 전이에 지거나 호출 기록을 못 남기거나 호출이
			// 예외로 끝나 결과 없이 나온 허락만 여기서 반납된다.
			permit.release();
		}
	}

	private ApprovalResult callAndResolve(Payment payment, String pgPaymentId, PgCallPermit permit) {
		Payment calling = beginApproval(payment, pgPaymentId);
		PgCallLog callLog = beginCallLog(calling);

		PgApproveResult result = paymentGatewayPort.approve(calling);
		permit.complete(result.gatewayFault());
		try {
			return resolve(calling, result);
		} finally {
			recordCallResult(callLog, result);
		}
	}

	/**
	 * 주문 만료로 종결된 시도만 가른다. 그 주문은 이미 취소돼 결제를 다시 시작해도 막히므로 회원이 할 일이
	 * 재주문이다. 읽은 뒤에 만료가 커밋된 경우는 부르기 직전 전이에 밀려 결과 확인 중으로 답하며, 다시
	 * 시도하면 여기서 갈린다.
	 */
	private PaymentErrorCode closedAttemptError(Payment payment) {
		if (payment.getCloseCode() == PaymentCloseCode.ORDER_EXPIRED) {
			return PaymentErrorCode.PAYMENT_ORDER_EXPIRED;
		}
		return PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED;
	}

	/**
	 * 부르기 직전 전이를 따로 커밋한다. 결제사 번호를 여기서 심지 않으면 응답을 못 받았을 때 그 승인을
	 * 가리키는 값이 우리 쪽에 하나도 없어, 대사가 이력을 읽으려 해도 열쇠가 없다.
	 *
	 * <p>이 커밋에 지면 부르지 않는다. 진 것이 곧 "이긴 쪽이 지금 부르고 있다"는 뜻이라 결과를 모르는
	 * 상황이며, 그때의 응답을 그대로 쓴다.
	 */
	private Payment beginApproval(Payment payment, String pgPaymentId) {
		try {
			return paymentService.markInProgress(payment.getId(), pgPaymentId, LocalDateTime.now());
		} catch (PaymentException ex) {
			if (ex.getErrorCode() == PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED
				|| ex.getErrorCode() == PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED) {
				log.info("부르기 직전 전이에 밀려 결제사를 부르지 않는다 paymentId={} 사유={}",
					payment.getId(), ex.getErrorCode());
				throw new PaymentException(PaymentErrorCode.PAYMENT_RESULT_PENDING);
			}
			throw ex;
		}
	}

	/**
	 * 호출 기록을 부르기 직전에 만든다. 이 저장이 실패하면 부르지 않는다 — 기록 없이 부르면 "불렀는지
	 * 알 수 있게 한다"는 목적이 통째로 무너진다. 전이는 이미 커밋돼 있으므로 그 건은 대사가 이력을
	 * 읽어 회수한다.
	 */
	private PgCallLog beginCallLog(Payment payment) {
		try {
			return pgCallLogService.startApproveCall(
				payment.getId(), payment.pgIdempotencyKey(), LocalDateTime.now());
		} catch (RuntimeException ex) {
			log.error("승인 호출 기록을 남기지 못해 결제사를 부르지 않는다 paymentId={}", payment.getId(), ex);
			throw new PaymentException(PaymentErrorCode.PAYMENT_RESULT_PENDING);
		}
	}

	/** 기록이 승인 판정을 흔들지 않는다. 판정의 정본은 이미 커밋됐고 이 행은 조사에서만 읽는다 */
	private void recordCallResult(PgCallLog callLog, PgApproveResult result) {
		try {
			pgCallLogService.recordResult(callLog, LocalDateTime.now(), result.callRecord());
		} catch (RuntimeException ex) {
			log.error("승인 호출 결과를 기록하지 못했다 pgCallLogId={}", callLog.getId(), ex);
		}
	}

	private ApprovalResult resolve(Payment payment, PgApproveResult result) {
		return switch (result.outcome()) {
			case SUCCEEDED -> toResult(payment,
				confirmApprovalUseCase.confirmApproved(payment, result, PgCallSource.MEMBER_REQUEST));
			// 답은 받았는데 그 답이 결과를 정하지 못했다. 이력을 읽으면 풀린다.
			case UNKNOWN -> result.answered() ? resolveFromHistory(payment) : leaveUnknown(payment, result.message());
			// 요청 흐름의 첫 호출이라 앞선 승인이 없다. 종결해 슬롯을 풀어야 회원이 다시 결제할 수 있다.
			case RETRYABLE_FAILURE -> closeFailed(payment, PaymentCloseCode.PG_UNAVAILABLE, result.message());
			case TERMINAL_FAILURE -> closeFailed(payment, PaymentCloseCode.PG_DECLINED, result.message());
		};
	}

	/**
	 * 이력 조회도 승인 호출과 같은 서킷을 거친다. 거절되면 503이 아니라 결과 불명이다 — 승인은 이미 결제사에
	 * 나갔으므로 결과를 모르는 상태다.
	 */
	private ApprovalResult resolveFromHistory(Payment payment) {
		Optional<PgCallPermit> acquired = pgCallGuard.tryAcquire();
		if (acquired.isEmpty()) {
			return leaveUnknown(payment, "결제사 서킷이 이력 조회를 거절했다");
		}
		PgCallPermit permit = acquired.get();
		try {
			// 승인 판정은 걸러 받지 않는다. 승인이 성립했는지와 그 뒤 취소됐는지를 함께 봐야 한다.
			PgHistoryResult history =
				paymentGatewayPort.readHistory(payment, PgHistoryScope.ALL, PgCallSource.MEMBER_REQUEST);
			permit.complete(history.gatewayFault());
			return toResult(payment,
				confirmApprovalUseCase.confirmFromHistory(payment, history, PgCallSource.MEMBER_REQUEST));
		} finally {
			permit.release();
		}
	}

	private ApprovalResult toResult(Payment payment, ApprovalOutcome outcome) {
		return switch (outcome.decision()) {
			case SUCCEEDED -> ApprovalResult.succeeded(payment.getPgPaymentId());
			case REJECTED -> throw new PaymentException(outcome.errorCode());
			case UNRESOLVED -> leaveUnknown(payment, "승인 결과를 확정하지 못했다");
			// 어긋난 것을 알린 뒤 그 결제를 그대로 둔다. 결과 불명으로 표시하면 답을 못 받은 건과
			// 구분되지 않고, 종결하면 슬롯이 풀려 돈이 두 번 나갈 수 있다.
			case MANUAL_REVIEW -> throw new PaymentException(PaymentErrorCode.PAYMENT_RESULT_PENDING);
		};
	}

	/**
	 * 결과를 모른 채 요청 흐름을 끝낸다. 그 자리에서 승인을 다시 부르지 않는다 — 결제사가 원천사로
	 * 승인을 보내 놓고 기다리는 중일 수 있어 가장 위험한 구간이다.
	 */
	private ApprovalResult leaveUnknown(Payment payment, String reason) {
		try {
			paymentService.markUnknown(payment.getId());
		} catch (PaymentException ex) {
			// 그 사이 다른 주체가 그 결제를 옮겼다. 결과를 모르는 것은 그대로라 응답은 같다.
			log.info("결과 불명 표시를 건너뛴다 paymentId={} 사유={}", payment.getId(), ex.getErrorCode());
		}
		log.info("승인 결과를 모른 채 응답한다 paymentId={} 사유={}", payment.getId(), reason);
		throw new PaymentException(PaymentErrorCode.PAYMENT_RESULT_PENDING);
	}

	private ApprovalResult closeFailed(Payment payment, PaymentCloseCode closeCode, String message) {
		paymentService.fail(payment.getId(), closeCode, message);
		throw new PaymentException(PaymentErrorCode.PAYMENT_APPROVAL_FAILED);
	}
}
