package com.commerce.common.scheduling;

import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;

import lombok.RequiredArgsConstructor;

/**
 * 정기 작업의 한 회차를 돌리고 성공·실패를 이어지는 실패 알림에 넘긴다. 모든 {@code @Scheduled} 메서드가 이것을 거친다.
 *
 * <p>회차가 던진 예외는 그대로 다시 던진다. 스케줄러가 그것을 ERROR 로그로 남긴다.
 */
@Component
@RequiredArgsConstructor
public class ScheduledJobRunner {

	private final SustainedFailureAlert sustainedFailureAlert;

	/** @param jobName 알림에 실을 작업 이름 */
	public void run(String jobName, Runnable job) {
		runWithResult(jobName, () -> {
			job.run();
			return ScheduledJobResult.succeeded();
		});
	}

	/** 예외를 던지지 않고 실패로 끝날 수 있는 작업을 돌린다 */
	public void runWithResult(String jobName, Supplier<ScheduledJobResult> job) {
		ScheduledJobResult result;
		try {
			result = job.get();
		} catch (Throwable ex) {
			sustainedFailureAlert.recordFailure(OpsAlertKind.SCHEDULED_JOB_FAILURE, jobName, ex);
			throw ex;
		}
		if (result.isFailed()) {
			sustainedFailureAlert.recordFailure(OpsAlertKind.SCHEDULED_JOB_FAILURE, jobName, result.failureKind());
		} else {
			sustainedFailureAlert.recordSuccess(OpsAlertKind.SCHEDULED_JOB_FAILURE, jobName);
		}
	}
}
