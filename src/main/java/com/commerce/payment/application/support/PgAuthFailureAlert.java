package com.commerce.payment.application.support;

import java.time.Clock;
import java.time.LocalDateTime;

import org.springframework.stereotype.Component;

import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 결제사 인증 실패를 운영자에게 알린다. 인증은 상점 전체에 걸려 고칠 사람이 빨리 알아야 하고, 이어지는 동안에는
 * 정해진 간격마다만 다시 알린다. 결제사 호출이 한 번 인증을 통과하면 이어짐이 끝난다.
 *
 * <p>마지막으로 알린 시각은 이 인스턴스 안에만 든다. 서버마다 따로 알려도 간격만큼만 겹친다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PgAuthFailureAlert {

	private final NotificationPort notificationPort;
	private final RefundPostProcessPolicy refundPostProcessPolicy;
	private final Clock clock;

	/** 이어지는 인증 실패를 처음 받은 시각 */
	private LocalDateTime firstFailedAt;

	private LocalDateTime lastAlertedAt;

	/** 결제사가 인증 실패로 답했다. 알릴 때면 알리고, 알림이 실패하면 다음 인증 실패 때 다시 보낸다 */
	public void onAuthFailure(String pgCode) {
		LocalDateTime now = LocalDateTime.now(clock);
		LocalDateTime firstFailed;
		LocalDateTime previousAlertedAt;
		synchronized (this) {
			if (firstFailedAt == null) {
				firstFailedAt = now;
			}
			if (!refundPostProcessPolicy.shouldAlertAuthFailure(lastAlertedAt, now)) {
				return;
			}
			// 보내기 전에 찍어 같은 때 인증 실패를 받은 다른 흐름이 함께 알리지 않게 한다.
			firstFailed = firstFailedAt;
			previousAlertedAt = lastAlertedAt;
			lastAlertedAt = now;
		}
		try {
			notificationPort.notifyPgAuthFailure(pgCode, firstFailed);
		} catch (RuntimeException ex) {
			synchronized (this) {
				if (now.equals(lastAlertedAt)) {
					lastAlertedAt = previousAlertedAt;
				}
			}
			log.error("결제사 인증 실패 알림을 보내지 못했다 pgCode={}", pgCode, ex);
		}
	}

	/** 결제사 호출이 인증을 통과했다. 다음 인증 실패는 새 이어짐이라 바로 알린다 */
	public synchronized void onAuthPassed() {
		firstFailedAt = null;
		lastAlertedAt = null;
	}
}
