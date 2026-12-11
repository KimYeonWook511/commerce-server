package com.commerce.payment.application.usecase;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Component;

import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.RefundTarget;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 열린 지 1시간이 되도록 완료되지 않은 환불을 사람이 처리로 넘긴다. 주기 실행으로만 돈다.
 *
 * <p>결제사를 부르지 않고 DB만 쓴다. 결제사가 느리거나 환불이 몰려도 1시간 약속을 지키려는 것이고, 그래서 결제사
 * 인증 실패와도 상관없이 넘긴다. 넘기기 직전에 보낸 취소가 뒤에 성립했으면 넘긴 뒤 조회가 찾는다.
 *
 * <p>트랜잭션을 열지 않는다. 건마다 따로 커밋해 한 건이 실패해도 나머지를 넘긴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HandOverOverdueRefundUseCase {

	private final RefundRepository refundRepository;
	private final RefundService refundService;
	private final RefundPostProcessPolicy policy;
	private final Clock clock;

	public void handOver() {
		List<RefundTarget> targets = refundRepository.findHandOverTargets(
			policy.handOverOpenedAtOrBefore(LocalDateTime.now(clock)));
		if (targets.isEmpty()) {
			return;
		}

		log.info("환불 1시간 넘기기 시작 targets={}", targets.size());
		for (RefundTarget target : targets) {
			try {
				handOverOne(target);
			} catch (Exception ex) {
				log.error("환불 1시간 넘기기 실패 refundId={} status={}", target.id(), target.status(), ex);
			}
		}
	}

	/**
	 * 고를 때 본 값으로 넘긴다. 그사이 다른 흐름이 바꿨으면 넘기지 않고, 아직 완료가 아니면 다음 차례가 새 값으로 다시
	 * 고른다.
	 */
	private void handOverOne(RefundTarget target) {
		try {
			if (!refundService.handOver(target.id(), target.basis(), LocalDateTime.now(clock))) {
				log.info("고른 뒤 환불이 바뀌어 이번 차례에는 넘기지 않는다 refundId={}", target.id());
			}
		} catch (PaymentException ex) {
			if (ex.getErrorCode() != PaymentErrorCode.REFUND_CONCURRENTLY_MODIFIED) {
				throw ex;
			}
			log.info("다른 흐름과 겹쳐 이번 차례에는 넘기지 않는다 refundId={}", target.id());
		}
	}
}
