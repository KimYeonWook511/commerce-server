package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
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

import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.usecase.NotifyRefundUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 환불 통지 주기가 겹쳐 돌 때의 불변식을 확인한다. 통지 시각을 보낸 뒤에 남기는 순서가 이 방어의 전부라
 * 실제 DB 위에서만 재현된다.
 *
 * <p>어느 쪽이 이기는지는 단언하지 않는다. 승자는 타이밍에 달려 있고, 지켜야 하는 것은 결과가
 * 인터리빙과 무관하게 같다는 것이다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class
})
class RefundPostProcessConcurrencyTest {

	private static final long AMOUNT = 10_000;
	private static final int THREADS = 2;

	@Autowired
	private NotifyRefundUseCase notifyRefundUseCase;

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

	private final AtomicInteger notifyCount = new AtomicInteger();

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@AfterEach
	void tearDown() {
		notifyCount.set(0);
		persistenceCleanup.deleteAllInBatch(refundPersistence, paymentPersistence);
	}

	@DisplayName("통지가 겹쳐 돌면 두 번 나갈 수 있고, 보내지 못한 통지가 보낸 것으로 남지 않는다")
	@Test
	void notifyStalled_whenTwoCyclesOverlap_neverMarksAnUnsentNotification() throws InterruptedException {
		Refund refund = staleRefund(savePayment());
		willAnswer(invocation -> {
			notifyCount.incrementAndGet();
			return null;
		}).given(notificationPort).notifyManualReviewRequired(any(), any(), any());

		List<Exception> unexpected = runConcurrently(() -> notifyRefundUseCase.notifyStalled());

		assertThat(unexpected).isEmpty();
		// 시각을 먼저 찍어 하나만 통과시키면 전송이 실패했을 때 다시 대상이 되지 못한다. 중복을 택한다.
		assertThat(notifyCount.get()).isBetween(1, THREADS);
		assertThat(reload(refund).getLastNotifyAt()).isNotNull();
	}

	private List<Exception> runConcurrently(Runnable action) throws InterruptedException {
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(THREADS);
		List<Exception> unexpected = new CopyOnWriteArrayList<>();
		ExecutorService executor = Executors.newFixedThreadPool(THREADS);

		for (int i = 0; i < THREADS; i++) {
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					action.run();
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

	private Refund reload(Refund refund) {
		return refundPersistence.findAll().stream()
			.filter(candidate -> candidate.getId().equals(refund.getId()))
			.findFirst()
			.orElseThrow();
	}

	private Payment savePayment() {
		int suffix = ++uniqueSuffix;
		Payment payment = Payment.start(
			100L + suffix, 200L + suffix, PaymentPg.TOSSPAYMENTS, "PK-" + suffix, "idem-" + suffix, AMOUNT);
		payment.markInProgress("pg-payment-" + suffix, LocalDateTime.now());
		payment.succeed(approvalOf(payment, AMOUNT, "pg-tx-" + suffix));
		return paymentPersistence.save(payment);
	}

	/** 사람이 처리로 넘어가 아직 알리지 않은 환불 */
	private Refund staleRefund(Payment payment) {
		Refund refund = payment.openRefund(
			Optional.empty(), payment.getMemberId(), AMOUNT, RefundReason.ORDER_CANCELED, "IDEM-" + uniqueSuffix);
		Refund saved = refundPersistence.save(refund);
		paymentPersistence.save(payment);
		refundPersistence.overrideManualReview(saved.getId(), RefundReviewCode.UNSETTLED_TOO_LONG);
		return saved;
	}
}
