package com.commerce.order.application.service.batch;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.test.JobLauncherTestUtils;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.common.alert.ManualOpsAlertExecutor;
import com.commerce.common.alert.OpsAlertKind;
import com.commerce.common.alert.SustainedFailureAlert;
import com.commerce.common.alert.slack.FakeSlackChannels;
import com.commerce.common.scheduling.ScheduledJobRunner;
import com.commerce.order.presentation.scheduler.OrderExpirationJobScheduler;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;

import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.domain.exception.OrderException;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.outbox.stock.application.dto.StockRestoreOutboxCreateCommand;
import com.commerce.outbox.stock.application.service.StockRestoreOutboxCreateService;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;

@Tag("batch")
@SpringBatchTest
@SpringBootTest
@ActiveProfiles("test")
@Import({PersistenceCleanupTestSupport.class, MemberPersistenceTestSupport.class, ProductPersistenceTestSupport.class, OrderPersistenceTestSupport.class, PaymentPersistenceTestSupport.class})
class OrderExpirationBatchTest {

	@SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection")
	@Autowired
	private JobLauncherTestUtils jobLauncherTestUtils;

	@Autowired
	private Job orderExpirationJob;

	@Autowired
	private JobLauncher jobLauncher;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private OrderPersistenceTestSupport orderPersistence;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	@MockitoBean
	private StockRestoreOutboxCreateService stockRestoreOutboxCreateService;

	@BeforeEach
	void setUp() {
		jobLauncherTestUtils.setJob(orderExpirationJob);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			paymentPersistence, memberPersistence, productPersistence, orderPersistence
		);
	}

	@DisplayName("결제를 한 번도 시작하지 않은 만료 주문은 배치에서 취소되고 outbox 이벤트가 생성된다")
	@Test
	void orderExpirationJob_whenOrderExpired_cancelOrder() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		JobParameters parameters = jobParameters(pastDeadline());

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Order result = orderPersistence.findById(order.getId()).orElseThrow();
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);
		then(stockRestoreOutboxCreateService).should()
			.createOutboxEvent(argThat(command -> command.getOrderId().equals(result.getId())));
		assertThat(paymentPersistence.count()).isZero();
	}

	@DisplayName("결제를 여러 번 다시 시작한 주문도 만료 기준이 지나면 취소되고 품목 수량만큼 재고 복구가 요청된다")
	@Test
	void orderExpirationJob_whenPaymentRestartedRepeatedly_cancelOrderAndRequestRestore() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product, 3));
		startPaymentRepeatedly(order, member, "restart-restore");
		JobParameters parameters = jobParameters(pastDeadline());

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.CANCELED);
		then(stockRestoreOutboxCreateService).should().createOutboxEvent(argThat(command ->
			command.getOrderId().equals(order.getId())
				&& command.getItems().size() == 1
				&& command.getItems().getFirst().getProductId().equals(product.getId())
				&& command.getItems().getFirst().getQuantity() == 3));
	}

	@DisplayName("만료된 주문의 마지막 결제가 종결되어 그 주문의 활성 슬롯이 빈다")
	@Test
	void orderExpirationJob_whenPaymentRestartedRepeatedly_closeLastPaymentAndReleaseSlot() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		Payment last = startPaymentRepeatedly(order, member, "restart-slot");
		JobParameters parameters = jobParameters(pastDeadline());

		// when
		jobLauncherTestUtils.launchJob(parameters);

		// then
		Payment closed = paymentPersistence.findById(last.getId()).orElseThrow();
		assertThat(closed.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(closed.getActiveOrderKey()).isNull();
		assertThat(paymentPersistence.findActiveByOrderId(order.getId())).isEmpty();
	}

	@DisplayName("주문 만료로 닫힌 결제는 대체 종결과 다른 종결 코드로 남는다")
	@Test
	void orderExpirationJob_whenReadyPaymentClosed_recordOrderExpiredCloseCode() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		Payment last = startPaymentRepeatedly(order, member, "restart-code");
		JobParameters parameters = jobParameters(pastDeadline());

		// when
		jobLauncherTestUtils.launchJob(parameters);

		// then
		PaymentCloseCode closeCode = paymentPersistence.findById(last.getId()).orElseThrow().getCloseCode();
		assertThat(closeCode).isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
		assertThat(closeCode).isNotEqualTo(PaymentCloseCode.SUPERSEDED);
		assertThat(paymentPersistence.findAll())
			.filteredOn(payment -> !payment.getId().equals(last.getId()))
			.extracting(Payment::getCloseCode)
			.containsOnly(PaymentCloseCode.SUPERSEDED);
	}

	@DisplayName("만료 시점과 같은 시각에 돌면 그 주문은 이미 결제할 수 없어 취소되고 결제 대기도 주문 만료로 끝난다")
	@Test
	void orderExpirationJob_whenRunAtExpiry_expireOrderAndCloseReadyPayment() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		Payment ready = paymentPersistence.save(readyPayment(order, member, "at-expiry"));

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(jobParameters(expiresAt(order)));

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.CANCELED);
		Payment closed = paymentPersistence.findById(ready.getId()).orElseThrow();
		assertThat(closed.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
		assertThat(closed.getCloseCode()).isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
		assertThat(closed.getActiveOrderKey()).isNull();
	}

	@DisplayName("만료 시점 1초 전에 돌면 결제할 수 있는 주문이라 오래된 결제 대기도 끝나지 않는다")
	@Test
	void orderExpirationJob_whenRunOneSecondBeforeExpiry_keepOrderAndReadyPayment() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		Payment ready = paymentPersistence.save(readyPayment(order, member, "before-expiry"));

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(jobParameters(expiresAt(order).minusSeconds(1)));

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.INIT);
		Payment result = paymentPersistence.findById(ready.getId()).orElseThrow();
		assertThat(result.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(result.getActiveOrderKey()).isEqualTo(order.getId());
		then(stockRestoreOutboxCreateService).should(never()).createOutboxEvent(any());
	}

	@DisplayName("만료 대상이 없으면 아무 것도 처리하지 않는다")
	@Test
	void orderExpirationJob_whenNoExpiredOrders_writeNothing() throws Exception {
		// given
		LocalDateTime now = LocalDateTime.now();
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		orderPersistence.save(createOrder(member, product));
		JobParameters parameters = jobParameters(now);

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		StepExecution stepExecution = execution.getStepExecutions().iterator().next();
		assertThat(stepExecution.getReadCount()).isEqualTo(0);
		assertThat(stepExecution.getWriteCount()).isEqualTo(0);
		then(stockRestoreOutboxCreateService).should(never())
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("만료 기준을 지나지 않은 주문은 배치에서 유지된다")
	@Test
	void orderExpirationJob_whenOrderNotExpired_keepOrder() throws Exception {
		// given
		LocalDateTime now = LocalDateTime.now();
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		JobParameters parameters = jobParameters(now);

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		Order result = orderPersistence.findById(order.getId()).orElseThrow();
		assertThat(result.getStatus()).isEqualTo(OrderStatus.INIT);
		then(stockRestoreOutboxCreateService).should(never())
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("만료 기준을 지나지 않은 주문은 승인 전 결제가 걸려 있어도 결제와 함께 그대로 남는다")
	@Test
	void orderExpirationJob_whenOrderWithReadyPaymentNotExpired_keepOrderAndPayment() throws Exception {
		// given
		LocalDateTime now = LocalDateTime.now();
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		Payment ready = paymentPersistence.save(readyPayment(order, member, "not-expired"));
		JobParameters parameters = jobParameters(now);

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.INIT);
		Payment result = paymentPersistence.findById(ready.getId()).orElseThrow();
		assertThat(result.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(result.getActiveOrderKey()).isEqualTo(order.getId());
	}

	@DisplayName("만료 주문이 청크 사이즈를 넘어도 모두 취소 처리된다")
	@Test
	void orderExpirationJob_whenOrdersExceedChunk_processAllOrders() throws Exception {
		// given
		// 한 회원에게 결제 전 주문은 하나라 주문마다 회원을 나눈다.
		Product product = productPersistence.save(createProduct());
		int totalOrders = 120;
		List<Order> orders = new ArrayList<>();
		for (int i = 0; i < totalOrders; i++) {
			orders.add(orderPersistence.save(createOrder(memberPersistence.save(createMember()), product)));
		}
		JobParameters parameters = jobParameters(pastDeadline());

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		StepExecution stepExecution = execution.getStepExecutions().iterator().next();
		assertThat(stepExecution.getReadCount()).isEqualTo(totalOrders);
		assertThat(stepExecution.getWriteCount()).isEqualTo(totalOrders);

		List<Long> orderIds = orders.stream().map(Order::getId).toList();
		List<Order> updatedOrders = orderPersistence.findAllById(orderIds);
		assertThat(updatedOrders).allMatch(order -> order.getStatus() == OrderStatus.CANCELED);
		then(stockRestoreOutboxCreateService).should(times(totalOrders))
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("같은 조건으로 배치를 다시 실행해도 추가 처리하지 않는다")
	@Test
	void orderExpirationJob_whenRunTwice_doNothingOnSecondRun() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		orderPersistence.save(createOrder(memberPersistence.save(createMember()), product, 2));

		JobParameters firstParameters = jobParameters(pastDeadline());
		JobParameters secondParameters = jobParameters(pastDeadline());

		// when
		JobExecution firstExecution = jobLauncherTestUtils.launchJob(firstParameters);
		JobExecution secondExecution = jobLauncherTestUtils.launchJob(secondParameters);

		// then
		assertThat(firstExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(secondExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);

		Order result = orderPersistence.findById(order.getId()).orElseThrow();
		assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELED);

		StepExecution secondStep = secondExecution.getStepExecutions().iterator().next();
		assertThat(secondStep.getReadCount()).isEqualTo(0);
		assertThat(secondStep.getWriteCount()).isEqualTo(0);
		then(stockRestoreOutboxCreateService).should(times(2))
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("결제를 함께 종결하며 만료된 주문은 다음 회차의 만료 대상이 아니다")
	@Test
	void orderExpirationJob_whenOrderExpiredWithPayment_doNothingOnNextRun() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		Payment ready = paymentPersistence.save(readyPayment(order, member, "next-run"));
		jobLauncherTestUtils.launchJob(jobParameters(pastDeadline()));

		// when
		JobExecution nextExecution = jobLauncherTestUtils.launchJob(jobParameters(pastDeadline()));

		// then
		assertThat(nextExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		StepExecution nextStep = nextExecution.getStepExecutions().iterator().next();
		assertThat(nextStep.getReadCount()).isEqualTo(0);
		assertThat(nextStep.getWriteCount()).isEqualTo(0);
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.CANCELED);
		assertThat(paymentPersistence.findById(ready.getId()).orElseThrow().getCloseCode())
			.isEqualTo(PaymentCloseCode.ORDER_EXPIRED);
		then(stockRestoreOutboxCreateService).should(times(1))
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
	}

	@DisplayName("주문 만료 처리 중 CustomException이 발생하면 해당 주문을 skip한다")
	@Test
	void orderExpirationJob_whenCustomExceptionOccurs_skipItem() throws Exception {
		// given
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		doThrow(new OrderException(OrderErrorCode.ORDER_CANCEL_NOT_ALLOWED))
			.when(stockRestoreOutboxCreateService)
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
		JobParameters parameters = jobParameters(pastDeadline());

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		StepExecution stepExecution = execution.getStepExecutions().iterator().next();
		assertThat(stepExecution.getWriteSkipCount()).isGreaterThanOrEqualTo(1);
		assertThat(stepExecution.getRollbackCount()).isGreaterThan(0);
		Order result = orderPersistence.findById(order.getId()).orElseThrow();
		assertThat(result.getStatus()).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("승인 호출 중인 결제가 걸린 주문은 만료 배치에서 제외되고 결제도 그대로 남는다")
	@Test
	void orderExpirationJob_whenOrderHasInProgressPayment_skipExpiration() throws Exception {
		// given
		LocalDateTime now = LocalDateTime.now();
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		Payment inProgress = readyPayment(order, member, "in-progress");
		inProgress.markInProgress("pg-in-progress", now);
		Payment saved = paymentPersistence.save(inProgress);
		JobParameters parameters = jobParameters(pastDeadline());

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.INIT);
		assertThat(paymentPersistence.findById(saved.getId()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.IN_PROGRESS);
		then(stockRestoreOutboxCreateService).should(never()).createOutboxEvent(any());
	}

	@DisplayName("UNKNOWN 결제가 걸린 INIT 주문은 만료 배치에서 제외된다")
	@Test
	void orderExpirationJob_whenOrderHasUnknownPayment_skipExpiration() throws Exception {
		// given
		LocalDateTime now = LocalDateTime.now();
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));

		Payment unknown = paymentPersistence.save(unknownPayment(order.getId(), member.getId(), "1", now));

		JobParameters parameters = jobParameters(pastDeadline());

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		StepExecution stepExecution = execution.getStepExecutions().iterator().next();
		assertThat(stepExecution.getReadCount()).isEqualTo(0);
		assertThat(stepExecution.getWriteCount()).isEqualTo(0);
		Order result = orderPersistence.findById(order.getId()).orElseThrow();
		assertThat(result.getStatus()).isEqualTo(OrderStatus.INIT);
		then(stockRestoreOutboxCreateService).should(never()).createOutboxEvent(any());
		assertThat(paymentPersistence.findById(unknown.getId()).orElseThrow().getStatus())
			.isEqualTo(PaymentStatus.UNKNOWN);
	}

	@DisplayName("결과 불명이던 결제가 실패로 확정되어 슬롯을 반납하면 다음 회차가 그 주문을 만료시킨다")
	@Test
	void orderExpirationJob_whenUnknownPaymentFailedLater_expireOrderOnNextRun() throws Exception {
		// given
		LocalDateTime now = LocalDateTime.now();
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());
		Order order = orderPersistence.save(createOrder(member, product));
		Payment unknown = paymentPersistence.save(unknownPayment(order.getId(), member.getId(), "resolved", now));
		jobLauncherTestUtils.launchJob(jobParameters(pastDeadline()));
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.INIT);
		Payment resolved = paymentPersistence.findById(unknown.getId()).orElseThrow();
		resolved.failByLookup(PaymentCloseCode.PG_DECLINED,
			PgLookupAnswer.notApprovable(resolved.getPaymentNumber(), resolved.getAmount(), "거절"), null);
		paymentPersistence.save(resolved);

		// when
		JobExecution nextExecution = jobLauncherTestUtils.launchJob(jobParameters(pastDeadline()));

		// then
		assertThat(nextExecution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		assertThat(orderPersistence.getOrderStatusById(order.getId())).isEqualTo(OrderStatus.CANCELED);
		then(stockRestoreOutboxCreateService).should()
			.createOutboxEvent(argThat(command -> command.getOrderId().equals(order.getId())));
	}

	@DisplayName("UNKNOWN 결제 주문은 제외되고 일반 만료 주문은 정상 처리된다")
	@Test
	void orderExpirationJob_whenMixedOrders_processOnlyNonBlockedOrders() throws Exception {
		// given
		LocalDateTime now = LocalDateTime.now();
		Member member = memberPersistence.save(createMember());
		Product product = productPersistence.save(createProduct());

		Order blockedOrder = orderPersistence.save(createOrder(member, product));
		Order normalOrder = orderPersistence.save(createOrder(memberPersistence.save(createMember()), product));

		paymentPersistence.save(unknownPayment(blockedOrder.getId(), member.getId(), "2", now));

		JobParameters parameters = jobParameters(pastDeadline());

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
		StepExecution stepExecution = execution.getStepExecutions().iterator().next();
		assertThat(stepExecution.getReadCount()).isEqualTo(1);
		assertThat(stepExecution.getWriteCount()).isEqualTo(1);
		assertThat(orderPersistence.getOrderStatusById(blockedOrder.getId())).isEqualTo(OrderStatus.INIT);
		assertThat(orderPersistence.getOrderStatusById(normalOrder.getId())).isEqualTo(OrderStatus.CANCELED);
	}

	@DisplayName("판정 시각 파라미터가 없으면 배치 실행이 실패한다")
	@Test
	void orderExpirationJob_whenNowMissing_failJob() throws Exception {
		// given
		JobParameters parameters = new JobParametersBuilder()
			.addLong("run.id", System.nanoTime())
			.toJobParameters();

		// when
		JobExecution execution = jobLauncherTestUtils.launchJob(parameters);

		// then
		assertThat(execution.getStatus()).isEqualTo(BatchStatus.FAILED);
		StepExecution stepExecution = execution.getStepExecutions().iterator().next();
		assertThat(stepExecution.getExitStatus().getExitDescription())
			.contains("Non-skippable exception during read");
	}

	@DisplayName("만료 배치가 실패 상태로 두 번 이어서 끝나면 예외 메시지 없이 예외 종류를 정기 작업 실패로 알린다")
	@Test
	void scheduledRun_whenJobKeepsFailing_alertsWithoutExceptionMessage() throws Exception {
		// given
		Order order = orderPersistence.save(
			createOrder(memberPersistence.save(createMember()), productPersistence.save(createProduct())));
		orderPersistence.moveCreatedAt(order.getId(), LocalDateTime.now().minusDays(1));
		doThrow(new IllegalStateException("Duplicate entry 'a@b.com' for key"))
			.when(stockRestoreOutboxCreateService)
			.createOutboxEvent(any(StockRestoreOutboxCreateCommand.class));
		ManualOpsAlertExecutor executor = new ManualOpsAlertExecutor(LocalDateTime.parse("2026-12-23T10:00:00"));
		try (FakeSlackChannels channels = new FakeSlackChannels()) {
			OrderExpirationJobScheduler scheduler = new OrderExpirationJobScheduler(jobLauncher, orderExpirationJob,
				new ScheduledJobRunner(new SustainedFailureAlert(executor.clock(), executor, channels.sender())));

			// when
			scheduler.run();
			executor.advanceTo(LocalDateTime.parse("2026-12-23T10:05:00"));
			channels.assertNothingSent();
			scheduler.run();
			executor.runPending();

			// then
			assertThat(channels.onlyTextSentTo(OpsAlertKind.SCHEDULED_JOB_FAILURE))
				.startsWith("정기 작업이 계속 실패한다\n- 주문 만료: 2026-12-23 10:00:00부터, 마지막 예외 ")
				.contains("IllegalStateException")
				.doesNotContain("a@b.com", "Duplicate");
		}
	}

	private JobParameters jobParameters(LocalDateTime now) {
		return new JobParametersBuilder()
			.addString("now", now.toString())
			.addLong("run.id", System.nanoTime())
			.toJobParameters();
	}

	/** 지금까지 만든 주문이 모두 만료 시점을 지난 시각 */
	private LocalDateTime pastDeadline() {
		return orderPaymentDeadline.expiresAt(LocalDateTime.now());
	}

	/** DB에 저장된 생성 시각으로 구한 만료 시점. 저장할 때 소수 초가 반올림될 수 있어 다시 읽는다 */
	private LocalDateTime expiresAt(Order order) {
		LocalDateTime createdAt = orderPersistence.findById(order.getId()).orElseThrow().getCreatedAt();
		return orderPaymentDeadline.expiresAt(createdAt);
	}

	private Member createMember() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return Member.createUser(MemberEmail.from("batch-expire-" + suffix + "@example.com"), "password123", MemberUsername.from("u" + suffix));
	}

	private Product createProduct() {
		return Product.create("batch-product", 1000, null, null, ProductStatus.ON_SALE);
	}

	private Order createOrder(Member member, Product product) {
		return createOrder(member, product, 1);
	}

	private Order createOrder(Member member, Product product, int quantity) {
		Order order = directOrder(member.getId(), line(product.getId(), quantity, product.getPrice()));
		return order;
	}

	private Payment readyPayment(Order order, Member member, String suffix) {
		return Payment.start(order.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PK-batch-" + suffix, "IDEM-batch-" + suffix, order.getTotalPrice());
	}

	/** 결제를 세 번 시작해 앞의 둘은 대체 종결되고 마지막 결제가 슬롯을 쥔 상태를 만든다 */
	private Payment startPaymentRepeatedly(Order order, Member member, String suffix) {
		for (int attempt = 1; attempt <= 2; attempt++) {
			Payment superseded = readyPayment(order, member, suffix + "-" + attempt);
			superseded.expire(PaymentCloseCode.SUPERSEDED);
			paymentPersistence.save(superseded);
		}
		return paymentPersistence.save(readyPayment(order, member, suffix + "-3"));
	}

	// 만료 배치가 건너뛰는 기준은 승인을 부른 뒤의 결제가 걸렸는지다. 결과를 모르는 결제가 그 대표 경우다.
	private Payment unknownPayment(Long orderId, Long memberId, String suffix, LocalDateTime now) {
		Payment payment = Payment.start(orderId, memberId, PaymentPg.TOSSPAYMENTS,
			"PK-batch-" + suffix, "IDEM-batch-" + suffix, 1000);
		payment.markInProgress("pg-unknown-" + suffix, now);
		payment.markUnknown(false, null);
		return payment;
	}

}
