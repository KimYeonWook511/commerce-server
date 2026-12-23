package com.commerce.order.presentation.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import java.net.ConnectException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobExecutionAlreadyRunningException;
import org.springframework.transaction.CannotCreateTransactionException;

import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.scheduling.ScheduledJobRunner;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

@ExtendWith(MockitoExtension.class)
class OrderExpirationJobSchedulerTest {

	private static final OpsAlertKind JOB = OpsAlertKind.SCHEDULED_JOB_FAILURE;
	private static final String NAME = "주문 만료";

	@Mock
	private JobLauncher jobLauncher;

	@Mock
	private Job orderExpirationJob;

	@Mock
	private SustainedFailureAlert sustainedFailureAlert;

	private OrderExpirationJobScheduler scheduler;
	private Logger logger;
	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void setUp() {
		scheduler = new OrderExpirationJobScheduler(jobLauncher, orderExpirationJob,
			new ScheduledJobRunner(sustainedFailureAlert));
		logger = (Logger)LoggerFactory.getLogger(OrderExpirationJobScheduler.class);
		logs = new ListAppender<>();
		logs.start();
		logger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		logger.detachAppender(logs);
	}

	@DisplayName("배치가 완료되면 성공으로 기록한다")
	@Test
	void run_whenJobCompleted_recordsSuccess() throws Exception {
		given(jobLauncher.run(eq(orderExpirationJob), any())).willReturn(endedWith(BatchStatus.COMPLETED));

		scheduler.run();

		then(sustainedFailureAlert).should().recordSuccess(JOB, NAME);
		then(sustainedFailureAlert).shouldHaveNoMoreInteractions();
	}

	@DisplayName("배치가 실패 상태로 끝나면 step이 가진 실패 예외의 종류로 실패를 기록한다")
	@Test
	void run_whenJobFailedInStep_recordsStepExceptionKind() throws Exception {
		JobExecution execution = endedWith(BatchStatus.FAILED);
		execution.createStepExecution("orderExpirationStep")
			.addFailureException(new CannotCreateTransactionException("DB", new ConnectException()));
		given(jobLauncher.run(eq(orderExpirationJob), any())).willReturn(execution);

		scheduler.run();

		then(sustainedFailureAlert).should()
			.recordFailure(JOB, NAME, "CannotCreateTransactionException(ConnectException)");
		then(sustainedFailureAlert).shouldHaveNoMoreInteractions();
	}

	@DisplayName("실패 상태로 끝난 배치에 예외가 없으면 종료 설명 없이 종료 코드로 실패를 기록한다")
	@Test
	void run_whenJobFailedWithoutException_recordsExitCodeOnly() throws Exception {
		JobExecution execution = endedWith(BatchStatus.FAILED);
		execution.setExitStatus(ExitStatus.FAILED.addExitDescription("Duplicate entry 'a@b.com' for key"));
		given(jobLauncher.run(eq(orderExpirationJob), any())).willReturn(execution);

		scheduler.run();

		then(sustainedFailureAlert).should().recordFailure(JOB, NAME, "FAILED");
		then(sustainedFailureAlert).shouldHaveNoMoreInteractions();
	}

	@DisplayName("배치를 실행하지 못하면 예외를 던지지 않고 지금 로그를 남기며 실패로 기록한다")
	@Test
	void run_whenLaunchFails_logsErrorAndRecordsFailure() throws Exception {
		given(jobLauncher.run(eq(orderExpirationJob), any()))
			.willThrow(new JobExecutionAlreadyRunningException("실행 중"));

		scheduler.run();

		assertThat(logs.list).singleElement().satisfies(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.ERROR);
			assertThat(event.getFormattedMessage()).startsWith("Order expiration job launch failed. now=");
			assertThat(event.getThrowableProxy()).isNotNull();
		});
		then(sustainedFailureAlert).should().recordFailure(JOB, NAME, "JobExecutionAlreadyRunningException");
		then(sustainedFailureAlert).shouldHaveNoMoreInteractions();
	}

	private static JobExecution endedWith(BatchStatus status) {
		JobExecution execution = new JobExecution(1L);
		execution.setStatus(status);
		return execution;
	}
}
