package com.commerce.payment.application.usecase.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.PgCallPermit;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgRefundResult;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.ExecuteRefundUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;

/**
 * 회원 흐름과 발송 배치가 같은 환불을 동시에 보낼 때, 부르기 직전 전이가 하나만 통과시키고 회원 흐름이 받은
 * 서킷 허락이 어느 쪽이 이기든 한 번 끝나는지 실제 DB와 실제 서킷 위에서 확인한다. 진행 중 전이의 경합은
 * 실제 저장소에서만 일어나므로 결제사만 대역으로 둔다.
 */
@SpringBootTest(properties = {
	"payment.pg.circuit-breaker.sliding-window-size=20",
	"payment.pg.circuit-breaker.minimum-number-of-calls=10"
})
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class ExecuteRefundUseCaseCircuitConcurrencyTest {

	private static final int AMOUNT = 10_000;
	private static final int TRIAL_CALLS = 5;

	@Autowired
	private ExecuteRefundUseCase executeRefundUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private PgCallGuard pgCallGuard;

	@Autowired
	private CircuitBreaker circuitBreaker;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private PaymentPersistenceTestSupport paymentPersistence;

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

	private final AtomicInteger refundCalls = new AtomicInteger();

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		circuitBreaker.reset();
		refundCalls.set(0);
		given(paymentGatewayPort.refund(any(), any(), any())).willAnswer(invocation -> {
			refundCalls.incrementAndGet();
			return PgRefundResult.succeeded("pg-cancel-tx", "성공",
				new PgCallRecord(PgErrorType.NONE, "Success", 200, "{}"));
		});
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(pgCallLogPersistence, refundPersistence, paymentPersistence);
	}

	@DisplayName("반열림에서 회원 흐름과 발송 배치가 같은 환불을 동시에 보내도 결제사 취소는 한 번만 나가고 남은 시험 호출로 서킷이 닫힌다")
	@Test
	void send_whenMemberFlowAndDispatchRaceInHalfOpen_callsGatewayOnceAndCircuitDoesNotStick()
		throws InterruptedException {
		// Given
		Payment payment = savePayment();
		Refund refund = saveRefund(payment);
		circuitBreaker.transitionToOpenState();
		circuitBreaker.transitionToHalfOpenState();

		// When
		ConcurrentLinkedQueue<Exception> unexpected = runConcurrently(
			// 주문 취소가 커밋한 직후 자기 손에 든 환불로 보내는 모양이다.
			() -> executeRefundUseCase.send(payment, reload(refund), PgCallSource.MEMBER_REQUEST),
			() -> dispatchRefundUseCase.dispatch());

		// Then
		assertThat(unexpected).isEmpty();
		assertThat(refundCalls.get()).isEqualTo(1);
		assertThat(reload(refund).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
		// 회원 흐름이 이겼으면 그 결과가 한 건 들어가 있고, 졌으면 허락이 반납돼 자리가 다섯 그대로다. 어느 쪽이든
		// 남은 자리를 시험 호출 결과로 채우면 서킷이 닫혀야 한다. 반납되지 않은 허락이 있으면 자리가 모자라 반열림에 머문다.
		for (int i = 0; i < TRIAL_CALLS && circuitBreaker.getState() == State.HALF_OPEN; i++) {
			Optional<PgCallPermit> trial = pgCallGuard.tryAcquire();
			assertThat(trial).as("%d번째 시험 호출 자리", i + 1).isPresent();
			trial.get().complete(false);
		}
		assertThat(circuitBreaker.getState()).isEqualTo(State.CLOSED);
	}

	// ── 헬퍼 ──

	private ConcurrentLinkedQueue<Exception> runConcurrently(Runnable... senders) throws InterruptedException {
		CountDownLatch ready = new CountDownLatch(senders.length);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(senders.length);
		ConcurrentLinkedQueue<Exception> unexpected = new ConcurrentLinkedQueue<>();
		ExecutorService executor = Executors.newFixedThreadPool(senders.length);

		for (Runnable sender : senders) {
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					sender.run();
				} catch (Exception ex) {
					unexpected.add(ex);
				} finally {
					done.countDown();
				}
			});
		}

		ready.await();
		start.countDown();
		done.await();
		executor.shutdown();
		return unexpected;
	}

	private Payment savePayment() {
		int suffix = ++uniqueSuffix;
		Payment payment = Payment.start(
			700L + suffix, 800L + suffix, PaymentPg.NAVERPAY, "PK-RC-" + suffix, "idem-rc-" + suffix, AMOUNT);
		payment.markInProgress("pg-payment-rc-" + suffix, LocalDateTime.now());
		payment.succeed(AMOUNT, "pg-tx-rc-" + suffix);
		return paymentPersistence.save(payment);
	}

	private Refund saveRefund(Payment payment) {
		Refund refund = payment.openRefund(
			Optional.empty(), AMOUNT, RefundReason.ORDER_CANCELED, "IDEM-RC-" + uniqueSuffix);
		Refund saved = refundPersistence.save(refund);
		paymentPersistence.save(payment);
		return saved;
	}

	private Refund reload(Refund refund) {
		return refundPersistence.findAll().stream()
			.filter(candidate -> candidate.getId().equals(refund.getId()))
			.findFirst()
			.orElseThrow();
	}
}
