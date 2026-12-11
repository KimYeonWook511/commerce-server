package com.commerce.payment.domain.policy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 환불의 시간 규칙과 밀림 판정. 시각만 받아 판정하고 아무것도 실행하지 않는다.
 *
 * <p>배치는 여기서 받은 경계로 대상을 고르고, 보내기 멈춤과 넘기는 때는 전이 메서드가 그 순간의 시각으로 다시
 * 묻는다. 같은 경계를 여러 곳이 따로 들면 대사와 1시간 넘기기가 같은 환불을 집는 식으로 어긋난다.
 *
 * <p>기다렸다 집는 규칙(발송 틈, 보낸 뒤 유예, 간격표, 넘긴 뒤 조회, 다시 알림)은 기준 시각이 경계보다 앞서야
 * 지난 것이고, 마감 규칙(보내기 멈춤, 넘기는 때)은 경계와 같아도 된 것이다. 마감은 "55분이 안 됐을 때만
 * 보낸다", "1시간이 된 환불을 넘긴다"이기 때문이다.
 *
 * <p>컨테이너 등록 애노테이션을 두지 않는 이유는 결제 정책과 같다. 설정에서 오는 값을 등록하는 자리가 읽어
 * 넘긴다.
 */
public class RefundPostProcessPolicy {

	/** 회원 요청 흐름이 먼저 집도록 열린 뒤 발송 배치가 기다리는 틈 */
	static final Duration DISPATCH_GAP = Duration.ofSeconds(10);

	/**
	 * 보낸 뒤 대사가 기다리는 시간. 배치 읽기 제한(65초)과 연결 제한(3초)의 합보다 길어야 아직 답을 기다리는
	 * 호출이 있는 환불을 대사가 집지 않는다.
	 */
	static final Duration SEND_GRACE = Duration.ofSeconds(90);

	/**
	 * 새 취소를 멈추는 때. 여기에 배치 읽기 제한(65초)과 연결 제한(3초)을 더해도 넘기는 때보다 짧아야, 넘길 때
	 * 답을 기다리는 취소가 없다.
	 */
	static final Duration SEND_STOP = Duration.ofMinutes(55);

	/** 완료되지 않은 환불을 사람이 처리로 넘기는 때 */
	static final Duration HAND_OVER = Duration.ofHours(1);

	/** 넘긴 환불 중 보낸 적 있는 것을 다시 조회하는 간격 */
	static final Duration RECHECK_INTERVAL = Duration.ofMinutes(10);

	/** 인증 실패가 이어지는 동안 다시 알리는 간격 */
	static final Duration AUTH_FAILURE_REALERT = Duration.ofHours(1);

	/** 밀림이 이어지는 동안 배치마다 다시 알리는 간격 */
	static final Duration BACKLOG_REALERT = Duration.ofHours(1);

	/** 결과를 모르는 환불을 다시 집는 간격표. 결제 대사와 같은 표다 */
	private final ReconcileSchedule reconcileSchedule;

	/** 접수된 지 이만큼 지나도록 돈이 돌아가지 않으면 운영자에게 알린다 */
	private final Duration notifyEscalation;

	/** 알린 뒤 다시 알리기까지의 간격 */
	private final Duration notifyInterval;

	/** 한 차례 대상 수가 이 수를 넘으면 밀린 것으로 보고 알린다. 자르는 값이 아니라 알리는 값이다 */
	private final int backlogThreshold;

	public RefundPostProcessPolicy(
		List<Duration> reconcileIntervals,
		Duration notifyEscalation,
		Duration notifyInterval,
		int backlogThreshold
	) {
		if (backlogThreshold <= 0) {
			// 0이나 음수면 대상이 하나만 있어도 밀린 것이 되어 차례마다 알린다.
			throw new IllegalArgumentException("밀림 기준은 1 이상이어야 한다");
		}
		this.reconcileSchedule = new ReconcileSchedule(reconcileIntervals);
		this.notifyEscalation = notifyEscalation;
		this.notifyInterval = notifyInterval;
		this.backlogThreshold = backlogThreshold;
	}

	/** 발송 배치가 집는 {@code READY}의 경계. 열린 시각이 이보다 앞서야 한다 */
	public LocalDateTime dispatchOpenedBefore(LocalDateTime now) {
		return now.minus(DISPATCH_GAP);
	}

	/** 환불 대사가 집는 {@code IN_PROGRESS}의 경계. 마지막으로 보낸 시각이 이보다 앞서야 한다 */
	public LocalDateTime sendGraceRequestedBefore(LocalDateTime now) {
		return now.minus(SEND_GRACE);
	}

	/** 보낸 지 유예가 지났나. 보낸 적이 없으면 기다릴 응답이 없어 지난 것이다 */
	public boolean isPastSendGrace(LocalDateTime lastRequestedAt, LocalDateTime now) {
		return lastRequestedAt == null || lastRequestedAt.isBefore(sendGraceRequestedBefore(now));
	}

	/** 대사 횟수별 {@code UNKNOWN} 대상 조건. 기준 시각은 마지막으로 집은 때, 없으면 마지막으로 보낸 때다 */
	public List<ReconcileWindow> reconcileWindows(LocalDateTime now) {
		return reconcileSchedule.windows(now);
	}

	/**
	 * 간격표로 다시 집을 때가 됐나. 기준 시각이 없으면 기다릴 기준이 없어 된 것이다.
	 *
	 * @param reconcileCount 지금까지 집은 횟수. 간격표의 몇 번째 간격을 쓸지 정한다
	 */
	public boolean isReconcileDue(
		int reconcileCount,
		LocalDateTime lastReconcileAt,
		LocalDateTime lastRequestedAt,
		LocalDateTime now
	) {
		LocalDateTime base = lastReconcileAt != null ? lastReconcileAt : lastRequestedAt;
		return base == null || base.isBefore(now.minus(reconcileSchedule.intervalFor(reconcileCount)));
	}

	/** 보내기 멈춤 경계. 열린 시각이 이 값과 같거나 앞서면 새 취소를 보내지 않는다 */
	public LocalDateTime sendStopOpenedAtOrBefore(LocalDateTime now) {
		return now.minus(SEND_STOP);
	}

	/** 열린 지 55분이 됐나. 됐으면 새 취소를 보내지 않는다 */
	public boolean isSendStopped(LocalDateTime openedAt, LocalDateTime now) {
		return !openedAt.isAfter(sendStopOpenedAtOrBefore(now));
	}

	/** 넘기는 때의 경계. 열린 시각이 이 값과 같거나 앞서면 사람이 처리로 넘긴다 */
	public LocalDateTime handOverOpenedAtOrBefore(LocalDateTime now) {
		return now.minus(HAND_OVER);
	}

	/** 열린 지 1시간이 됐나 */
	public boolean isHandOverDue(LocalDateTime openedAt, LocalDateTime now) {
		return !openedAt.isAfter(handOverOpenedAtOrBefore(now));
	}

	/** 넘긴 뒤 조회의 경계. 기준 시각(마지막으로 집은 때, 없으면 마지막으로 보낸 때)이 이보다 앞서야 한다 */
	public LocalDateTime recheckBasedBefore(LocalDateTime now) {
		return now.minus(RECHECK_INTERVAL);
	}

	/** 넘긴 환불을 다시 조회할 때가 됐나. 보낸 적 없는 환불은 결제사 취소가 생길 수 없어 조회하지 않는다 */
	public boolean isRecheckDue(LocalDateTime lastReconcileAt, LocalDateTime lastRequestedAt, LocalDateTime now) {
		if (lastRequestedAt == null) {
			return false;
		}
		LocalDateTime base = lastReconcileAt != null ? lastReconcileAt : lastRequestedAt;
		return base.isBefore(recheckBasedBefore(now));
	}

	/** 인증 실패를 알릴 때인가. 알린 적이 없으면 바로 알린다 */
	public boolean shouldAlertAuthFailure(LocalDateTime lastAlertedAt, LocalDateTime now) {
		return lastAlertedAt == null || lastAlertedAt.isBefore(now.minus(AUTH_FAILURE_REALERT));
	}

	/** 이번 차례의 대상 수가 밀렸다고 볼 만한가 */
	public boolean isBacklogged(int targetCount) {
		return targetCount > backlogThreshold;
	}

	/** 밀림을 알릴 때인가. 그 배치가 알린 적이 없으면 바로 알린다 */
	public boolean shouldAlertBacklog(LocalDateTime lastAlertedAt, LocalDateTime now) {
		return lastAlertedAt == null || lastAlertedAt.isBefore(now.minus(BACKLOG_REALERT));
	}

	/** 밀렸다고 보기로 한 값. 알림에 함께 실어 사람이 기준을 알 수 있게 한다 */
	public int backlogThreshold() {
		return backlogThreshold;
	}

	/** 접수된 지 통지 승급 시간이 지난 건을 가르는 임계 시각 */
	public LocalDateTime createdBeforeForNotify(LocalDateTime at) {
		return at.minus(notifyEscalation);
	}

	/** 다시 알릴 때가 된 건을 가르는 임계 시각. 아직 알린 적이 없으면 그것만으로 대상이다 */
	public LocalDateTime notifiedBefore(LocalDateTime at) {
		return at.minus(notifyInterval);
	}
}
