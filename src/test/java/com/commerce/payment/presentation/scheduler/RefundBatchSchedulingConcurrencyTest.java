package com.commerce.payment.presentation.scheduler;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.common.scheduling.ScheduledJobRunner;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.HandOverOverdueRefundUseCase;
import com.commerce.payment.application.usecase.ReconcileRefundUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 환불 배치를 실제 스케줄러 구성으로 띄워, 결제사가 답하지 않아 환불 풀의 스레드가 모두 잡혀도 1시간 넘기기가 제 주기에
 * 돌고 결제 통지·환불 통지·만료가 쓰는 풀이 굶지 않는지 본다. 시계와 주기는 운영 값 그대로다.
 *
 * <p>테스트 프로필은 주기 실행 진입점을 띄우지 않아, 환불 배치 진입점만 이 테스트가 직접 빈으로 등록한다. 진입점이
 * 도는 컨텍스트가 다른 테스트에 남지 않도록 클래스가 끝나면 컨텍스트를 닫는다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class RefundBatchSchedulingConcurrencyTest {

	private static final long APPROVED_AMOUNT = 30_000;
	private static final long REFUND_AMOUNT = 10_000;
	/** 환불 풀의 스레드 수. 결제사 답을 기다리는 발송과 대사가 이만큼 잡으면 풀이 다 찬다 */
	private static final int REFUND_POOL_THREADS = 2;
	/** 한 주기 위에 얹는 여유. 차례가 도는 시간과 DB 왕복을 덮는다 */
	private static final Duration SLACK = Duration.ofSeconds(5);
	private static final Duration ONE_ROUND = Duration.ofSeconds(RefundBatchScheduler.DELAY_SECONDS);

	@TestConfiguration
	static class RefundBatchEntryPoint {

		@Bean
		RefundBatchScheduler refundBatchScheduler(
			DispatchRefundUseCase dispatchRefundUseCase,
			ReconcileRefundUseCase reconcileRefundUseCase,
			HandOverOverdueRefundUseCase handOverOverdueRefundUseCase,
			ScheduledJobRunner scheduledJobRunner
		) {
			return new RefundBatchScheduler(dispatchRefundUseCase, reconcileRefundUseCase,
				handOverOverdueRefundUseCase, scheduledJobRunner);
		}
	}

	@Autowired
	private ApplicationContext context;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private FakePaymentGateway pg;
	private CountDownLatch releasePg;
	private final AtomicInteger waitingOnPg = new AtomicInteger();
	private final Set<String> waitingThreads = ConcurrentHashMap.newKeySet();

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		releasePg = new CountDownLatch(1);
		waitingOnPg.set(0);
		waitingThreads.clear();
		// 결제사가 응답 대기 한도까지 답하지 않는 것을 흉내 낸다. 테스트가 풀 때까지 부른 스레드를 붙잡는다.
		pg.answerCancel(request -> {
			waitForPg();
			return CancelReply.process();
		});
		pg.answerRefundLookup(pgPaymentKey -> {
			waitForPg();
			return new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true);
		});
	}

	@AfterEach
	void tearDown() {
		releasePg.countDown();
		await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnPg.get() == 0);
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	@DisplayName("결제사가 답하지 않아 발송과 대사가 환불 풀을 모두 잡아도, 열린 지 1시간이 된 환불은 1시간과 한 주기 안에 결제사를 부르지 않고 넘어간다")
	@Test
	void handOver_whileRefundPoolIsHeldByPg_handsOverWithinOneRound() {
		fillRefundPoolWithPgWaits();
		LocalDateTime openedAt = LocalDateTime.now().minusHours(1).plusSeconds(2);
		Fixture overdue = refundOpenedAt(openedAt);

		Duration untilDeadline = Duration.between(LocalDateTime.now(), openedAt.plusHours(1).plus(ONE_ROUND));
		await().atMost(untilDeadline.plus(SLACK)).untilAsserted(() -> {
			Refund refund = reload(overdue);
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
			assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		});

		// 넘기는 동안 환불 풀은 여전히 결제사 답을 기다리고 있었고, 넘긴 환불로는 결제사를 부르지 않았다.
		assertThat(waitingOnPg.get()).isEqualTo(REFUND_POOL_THREADS);
		assertThat(pg.cancelRequests()).noneMatch(request -> request.refundKey().equals(reload(overdue).getRefundKey()));
	}

	@DisplayName("환불 배치가 결제사 답을 기다리며 환불 풀을 모두 잡아도 결제 통지·환불 통지·결제 대사·만료가 쓰는 풀은 바로 돈다")
	@Test
	void otherPools_whileRefundPoolIsHeldByPg_runRightAway() throws InterruptedException {
		fillRefundPoolWithPgWaits();

		for (String pool : List.of(PaymentSchedulerConfig.SCHEDULER_BEAN, PaymentSchedulerConfig.RECONCILE_SCHEDULER_BEAN,
			ScheduledAnnotationBeanPostProcessor.DEFAULT_TASK_SCHEDULER_BEAN_NAME)) {
			CountDownLatch ran = new CountDownLatch(1);
			context.getBean(pool, TaskScheduler.class).schedule(ran::countDown, Instant.now());
			assertThat(ran.await(2, TimeUnit.SECONDS)).as("%s 풀이 돌지 못했다", pool).isTrue();
		}
		assertThat(waitingThreads).hasSize(REFUND_POOL_THREADS)
			.allSatisfy(thread -> assertThat(thread).startsWith("refund-batch-"));
	}

	// ── 헬퍼 ──

	/** 발송 대상 하나와 대사 대상 하나를 두어, 두 배치가 결제사 답을 기다리며 환불 풀의 스레드를 모두 잡게 한다 */
	private void fillRefundPoolWithPgWaits() {
		LocalDateTime now = LocalDateTime.now();
		refundOpenedAt(now.minusMinutes(1));
		// 보낸 상태를 먼저 담은 뒤 열린 시각을 옮겨, 그사이 발송 배치가 접수 상태로 집지 않게 한다.
		Fixture sent = openRefund();
		refundPersistence.overrideStatus(sent.refundId(), RefundStatus.IN_PROGRESS);
		refundPersistence.moveLastRequestedAt(sent.refundId(), now.minusMinutes(2));
		refundPersistence.moveCreatedAt(sent.refundId(), now.minusMinutes(3));

		await().atMost(ONE_ROUND.multipliedBy(2).plus(SLACK))
			.until(() -> waitingOnPg.get() == REFUND_POOL_THREADS);
	}

	private void waitForPg() {
		waitingThreads.add(Thread.currentThread().getName());
		waitingOnPg.incrementAndGet();
		try {
			releasePg.await(1, TimeUnit.MINUTES);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		} finally {
			waitingOnPg.decrementAndGet();
		}
	}

	private Refund reload(Fixture fixture) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getId().equals(fixture.refundId()))
			.findFirst()
			.orElseThrow();
	}

	/** 접수한 환불의 열린 시각을 옮긴다 */
	private Fixture refundOpenedAt(LocalDateTime openedAt) {
		Fixture fixture = openRefund();
		refundPersistence.moveCreatedAt(fixture.refundId(), openedAt);
		return fixture;
	}

	/**
	 * 카드로 승인된 결제에 회원 취소 환불 하나를 접수한다. 막 열린 환불은 발송 틈 동안 어느 배치도 집지 않아, 그 안에
	 * 행을 고치면 배치와 엇갈리지 않는다.
	 */
	private Fixture openRefund() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-refund-scheduling-" + suffix;
		Payment payment = Payment.start(3_000L + suffix, 3_500L + suffix, PaymentPg.TOSSPAYMENTS,
			"PK-refund-scheduling-" + suffix, "idem-refund-scheduling-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(approvalOf(payment, APPROVED_AMOUNT, "pg-tx-refund-scheduling-" + suffix));
		Payment saved = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		Refund refund = saved.openRefund(Optional.empty(), saved.getMemberId(), REFUND_AMOUNT,
			RefundReason.ORDER_CANCELED, "refund-scheduling-" + suffix);
		paymentPersistence.save(saved);
		return new Fixture(refundPersistence.save(refund).getId());
	}

	private record Fixture(Long refundId) {
	}
}
