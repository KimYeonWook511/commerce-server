package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 운영자가 손대야 할 환불을 알린다. 운영자 환불 대상인 환불과, 결제사에서 두 번 취소된 채 완료돼 운영자가 한 번 몫을
 * 돌려받아야 하는 환불이다. 주기 실행으로만 돌고 밖에서 부를 수 있는 경로가 없다.
 *
 * <p>운영자 환불 대상은 그 상태가 이어지는 동안 간격마다 다시 알린다. 알림이 계속 온다는 것이 곧 아직 운영자 환불로
 * 완료되지 않았다는 사실이다. 완료 알림은 보내는 데 성공할 때까지 차례마다 다시 보낸다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotifyRefundUseCase {

	private static final int BATCH_SIZE = 100;

	private final RefundRepository refundRepository;
	private final PaymentRepository paymentRepository;
	private final RefundService refundService;
	private final NotificationPort notificationPort;
	private final RefundPostProcessPolicy policy;
	private final Clock clock;

	public void notifyStalled() {
		List<Refund> targets = refundRepository.findNotifyTargets(
			policy.notifiedBefore(LocalDateTime.now(clock)), PageRequest.of(0, BATCH_SIZE));
		if (targets.isEmpty()) {
			return;
		}

		log.info("환불 통지 시작 targets={}", targets.size());
		for (Refund target : targets) {
			try {
				notifyOne(target);
			} catch (Exception ex) {
				log.error("환불 통지 실패 refundId={} paymentId={}", target.getId(), target.getPaymentId(), ex);
			}
		}
	}

	/**
	 * 보내기 직전에 환불을 다시 읽어 고를 때와 달라졌으면 보내지 않는다. 그사이 완료로 바뀐 환불에 운영자 환불하라는
	 * 알림이 늦게 나가지 않게 한다.
	 *
	 * <p>보낸 뒤에 시각을 남긴다. 먼저 남기고 보내다 실패하면 알림이 한 번도 안 나갔는데 다시 대상이 되지 않는다.
	 * 대가로 동시에 도는 차례 둘이 각자 보낼 수 있지만, 돈이 얽힌 건은 알림이 안 가는 것보다 두 번 가는 것이 낫다.
	 */
	private void notifyOne(Refund selected) {
		boolean completion = selected.needsCompletionNotice();
		Optional<Refund> reloaded = refundRepository.findById(selected.getId());
		if (reloaded.isEmpty() || !stillDue(selected, reloaded.get(), completion)) {
			log.info("고른 뒤 환불이 바뀌어 이번 차례에는 알리지 않는다 refundId={} selectedStatus={}",
				selected.getId(), selected.getStatus());
			return;
		}
		Refund refund = reloaded.get();
		Payment payment = paymentRepository.findById(refund.getPaymentId())
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));

		if (completion) {
			notificationPort.notifyRefundCompleted(payment.getOrderId(), payment.getPaymentNumber(),
				refund.getRefundKey());
			refundService.recordCompletionNotified(refund.getId(), LocalDateTime.now(clock));
			return;
		}
		notificationPort.notifyManualReviewRequired(
			payment.getOrderId(), payment.getPaymentNumber(), manualReviewReason(refund));
		refundService.recordNotified(refund.getId(), LocalDateTime.now(clock));
	}

	private static boolean stillDue(Refund selected, Refund current, boolean completion) {
		if (completion) {
			return current.needsCompletionNotice();
		}
		return selected.getStatus() == RefundStatus.MANUAL_REVIEW && current.getStatus() == RefundStatus.MANUAL_REVIEW;
	}

	/** 운영자 환불은 관리자 화면에서 환불 번호로 찾아 요청하므로 환불 번호를 싣는다 */
	private static String manualReviewReason(Refund refund) {
		return "환불을 자동으로 더 진행할 수 없어 관리자 화면에서 운영자 환불해야 한다"
			+ "\n환불 번호: " + refund.getId()
			+ "\n이유: " + orNone(refund.reviewReason())
			+ "\n환불 거절 사유: " + orNone(refund.rejectReason());
	}

	private static String orNone(Object value) {
		return value == null ? "없음" : value.toString();
	}
}
