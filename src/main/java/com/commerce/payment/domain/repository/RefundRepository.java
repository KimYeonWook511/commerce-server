package com.commerce.payment.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;

import com.commerce.payment.domain.Refund;

/**
 * 합계 조회를 두지 않는다. 한도 판정은 결제 행의 승인 금액과 돌려주기로 한 금액만 읽으므로 결제를 로드하는
 * 것으로 끝나고, 값을 두 곳에서 읽으면 어긋났을 때 어느 쪽을 믿을지를 정해야 한다.
 */
public interface RefundRepository {

	/** 아무것도 기대하지 않는 저장 */
	Refund save(Refund refund);

	/** 낙관 락 충돌을 이 호출 안에서 확정한다 */
	Refund saveChecked(Refund refund);

	Optional<Refund> findById(Long id);

	/**
	 * 회원 취소 환불을 회원 번호와 취소 멱등 키로 찾는다. 유일 제약과 같은 범위라 같은 회원이 다른 주문에 쓴
	 * 키도 찾히고, 시스템 환불은 회원 번호가 비어 걸리지 않는다.
	 */
	Optional<Refund> findMemberRefund(Long memberId, String idempotencyKey);

	/** 그 결제의 시스템 환불. 승인 반려는 결제당 한 건이라 이미 있으면 그것을 돌려준다 */
	Optional<Refund> findSystemRefundByPaymentId(Long paymentId);

	/**
	 * 환불 통지 대상. 완료 알림이 남은 환불({@link Refund#needsCompletionNotice()})과, 알린 적 없거나 다시 알릴 때가
	 * 된 사람이 처리하는 환불이다.
	 *
	 * <p>고르는 순서는 완료 알림이 남은 환불, 알린 적 없는 사람이 처리하는 환불, 마지막으로 알린 시각이 이른 사람이
	 * 처리하는 환불 차례이고, 같은 단계 안에서는 마지막으로 알린 시각과 식별자 순이다. 한 차례에 집는 수를 자르므로,
	 * 다시 알릴 환불이 쌓여도 새로 넘어간 환불과 완료 알림이 밀리지 않게 하는 순서다.
	 *
	 * @param notifiedBefore 사람이 처리하는 환불은 마지막으로 알린 시각이 이보다 앞서야 다시 알린다
	 */
	List<Refund> findNotifyTargets(LocalDateTime notifiedBefore, Pageable pageable);

	/**
	 * 발송 배치 대상. 열린 시각이 발송 틈 경계보다 앞서고 보내기 멈춤 경계보다 뒤인 접수 상태 환불이다.
	 *
	 * @param openedBefore            열린 시각이 이보다 앞서야 한다
	 * @param sendStopOpenedAtOrBefore 열린 시각이 이 값과 같거나 앞서면 빠진다
	 */
	List<RefundTarget> findDispatchTargets(LocalDateTime openedBefore, LocalDateTime sendStopOpenedAtOrBefore);

	/**
	 * 환불 대사가 대사 횟수 창 하나에서 고르는 결과를 모르는 환불. 기준 시각은 마지막으로 집은 때, 없으면 마지막으로
	 * 보낸 때다.
	 *
	 * @param reconciledBefore         기준 시각이 이보다 앞서야 한다
	 * @param handOverOpenedAtOrBefore 열린 시각이 이 값과 같거나 앞서면 1시간 넘기기의 몫이라 빠진다
	 */
	List<RefundTarget> findUnknownReconcileTargets(
		int minReconcileCount,
		int maxReconcileCount,
		LocalDateTime reconciledBefore,
		LocalDateTime handOverOpenedAtOrBefore
	);

	/**
	 * 환불 대사가 고르는 답을 기다리는 환불. 보낸 지 유예가 지나야 한다.
	 *
	 * @param requestedBefore          마지막으로 보낸 시각이 이보다 앞서야 한다
	 * @param handOverOpenedAtOrBefore 열린 시각이 이 값과 같거나 앞서면 1시간 넘기기의 몫이라 빠진다
	 */
	List<RefundTarget> findInProgressReconcileTargets(
		LocalDateTime requestedBefore,
		LocalDateTime handOverOpenedAtOrBefore
	);

	/**
	 * 1시간 넘기기 대상. 열린 지 1시간이 된 완료되지 않은 환불이다.
	 *
	 * @param handOverOpenedAtOrBefore 열린 시각이 이 값과 같거나 앞서야 한다
	 */
	List<RefundTarget> findHandOverTargets(LocalDateTime handOverOpenedAtOrBefore);

	/**
	 * 넘긴 뒤 조회 대상. 결제사에 보낸 적 있는 사람이 처리하는 환불 중 기준 시각(마지막으로 집은 때, 없으면 마지막으로
	 * 보낸 때)이 경계보다 앞선 것이다.
	 *
	 * @param basedBefore 기준 시각이 이보다 앞서야 한다
	 */
	List<RefundTarget> findRecheckTargets(LocalDateTime basedBefore);
}
