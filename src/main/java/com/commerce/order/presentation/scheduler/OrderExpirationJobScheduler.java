package com.commerce.order.presentation.scheduler;

import java.time.LocalDateTime;

import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.commerce.common.scheduling.ScheduledJobResult;
import com.commerce.common.scheduling.ScheduledJobRunner;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@Profile("!test")
@RequiredArgsConstructor
public class OrderExpirationJobScheduler {

	private final JobLauncher jobLauncher;
	private final Job orderExpirationJob;
	private final ScheduledJobRunner scheduledJobRunner;

	@Scheduled(cron = "${order.expiration.batch.cron:0 */5 * * * *}")
	public void run() {
		scheduledJobRunner.runWithResult("주문 만료", this::expireOrders);
	}

	private ScheduledJobResult expireOrders() {
		LocalDateTime now = LocalDateTime.now();
		JobParameters jobParameters = new JobParametersBuilder()
			.addString("now", now.toString())
			.toJobParameters();
		try {
			return resultOf(jobLauncher.run(orderExpirationJob, jobParameters));
		} catch (Exception ex) {
			log.error("Order expiration job launch failed. now={}", now, ex);
			return ScheduledJobResult.failed(ex);
		}
	}

	/** 종료 설명에는 예외 메시지가 들어 있어 쓰지 않는다 */
	private static ScheduledJobResult resultOf(JobExecution execution) {
		if (!execution.getStatus().isUnsuccessful()) {
			return ScheduledJobResult.succeeded();
		}
		return execution.getAllFailureExceptions().stream()
			.findFirst()
			.map(ScheduledJobResult::failed)
			.orElseGet(() -> ScheduledJobResult.failedWithExitCode(execution.getExitStatus().getExitCode()));
	}
}
