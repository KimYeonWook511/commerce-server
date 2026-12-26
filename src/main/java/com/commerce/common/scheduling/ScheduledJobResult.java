package com.commerce.common.scheduling;

import com.commerce.common.alert.ExceptionKind;

/**
 * 예외를 던지지 않고 실패로 끝날 수 있는 정기 작업의 회차 결과.
 *
 * @param failureKind 알림에 실을 예외 종류나 종료 코드. 성공이면 null
 */
public record ScheduledJobResult(String failureKind) {

	public static ScheduledJobResult succeeded() {
		return new ScheduledJobResult(null);
	}

	public static ScheduledJobResult failed(Throwable ex) {
		return new ScheduledJobResult(ExceptionKind.of(ex));
	}

	/** 예외 없이 실패한 회차. 예외 메시지가 섞일 수 있는 설명 대신 종료 코드만 받는다 */
	public static ScheduledJobResult failedWithExitCode(String exitCode) {
		return new ScheduledJobResult(exitCode);
	}

	boolean isFailed() {
		return failureKind != null;
	}
}
