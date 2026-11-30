package com.commerce.payment.application.usecase.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.member.domain.Member;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.exception.OrderErrorCode;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgRefundResult;
import com.commerce.payment.application.service.RefundService;
import com.commerce.payment.application.usecase.ClosePaymentUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 환불을 만드는 트랜잭션이 다른 트랜잭션과 겹칠 때의 불변식을 확인한다. 결제 행의 두 금액 갱신과 환불
 * 요청 멱등키 유일 제약이 이 방어의 전부라 실제 DB 위에서만 거동이 재현된다.
 *
 * <p>어느 쪽이 이기는지는 단언하지 않는다. 승자는 타이밍에 달려 있고, 지켜야 하는 것은 "환불 사건이
 * 하나", "돌려주기로 한 금액이 승인 금액을 넘지 않는다"라는 불변식이다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class
})
class ClosePaymentUseCaseConcurrencyTest {

	private static final int UNIT_PRICE = 5_000;
	private static final int THREADS = 2;
	private static final String PG_TRANSACTION_ID = "pg-tx-1";

	@Autowired
	private ClosePaymentUseCase closePaymentUseCase;

	@Autowired
	private RefundRepository refundRepository;

	@Autowired
	private RefundService refundService;

	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	@MockitoBean
	private NotificationPort notificationPort;

	/** 반려가 커밋 뒤에 환불을 보내므로 결제사 경계를 대역으로 막는다. 이 테스트가 보는 것은 경합의 결과다 */
	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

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
	private RefundPersistenceTestSupport refundPersistence;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void stubGateway() {
		given(paymentGatewayPort.refund(any(), any(), any()))
			.willReturn(PgRefundResult.unanswered(true, "결제사를 부르지 않는다",
				new PgCallRecord(PgErrorType.TIMEOUT, null, null, null)));
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			refundPersistence, paymentPersistence, memberPersistence, productPersistence, orderPersistence
		);
	}

	@DisplayName("같은 환불 요청 멱등키를 가진 반려가 동시에 와도 환불 사건이 하나만 선다")
	@Test
	void reject_whenSameRequestKeyRaces_opensSingleRefund() throws InterruptedException {
		Payment payment = inProgressPayment();

		int failures = runConcurrently(index -> closePaymentUseCase.rejectOrderNotPayable(
			paymentPersistence.findById(payment.getId()).orElseThrow(),
			OrderErrorCode.ORDER_ALREADY_PAID, payment.getAmount(), PG_TRANSACTION_ID, PgCallSource.MEMBER_REQUEST));

		// 조회가 둘 다 못 찾은 것을 유일 제약이 잡고, 그것을 지나가더라도 결제 버전이 받는다.
		assertThat(refundPersistence.findAll()).hasSize(1);
		assertThat(failures).isLessThan(THREADS);
		assertThat(reload(payment).getRefundOpenedAmount()).isEqualTo(payment.getAmount());
	}

	@DisplayName("사유가 다른 반려가 동시에 와도 돌려주기로 한 금액이 승인 금액을 넘지 않는다")
	@Test
	void reject_whenDifferentReasonsRace_keepsTotalWithinApprovedAmount() throws InterruptedException {
		Payment payment = inProgressPayment();

		int failures = runConcurrently(index -> {
			Payment loaded = paymentPersistence.findById(payment.getId()).orElseThrow();
			if (index == 0) {
				closePaymentUseCase.rejectOrderNotPayable(
					loaded, OrderErrorCode.ORDER_ALREADY_PAID, payment.getAmount(), PG_TRANSACTION_ID,
					PgCallSource.MEMBER_REQUEST);
			} else {
				closePaymentUseCase.rejectAmountMismatch(loaded, payment.getAmount(), PG_TRANSACTION_ID,
					PgCallSource.MEMBER_REQUEST);
			}
		});

		// 키가 달라 유일 제약에는 걸리지 않는다. 그 자리는 돌려주기로 한 금액이 올린 결제 버전이 받는다.
		assertThat(refundPersistence.findAll()).hasSize(1);
		assertThat(failures).isLessThan(THREADS);
		assertThat(reload(payment).getRefundOpenedAmount()).isEqualTo(payment.getAmount());
	}

	@DisplayName("환불 확정과 새 환불 생성이 겹치면 한쪽이 통째로 되돌아간다")
	@Test
	void refundCompletionAndRejection_whenRacing_leavesOnlyOneOfThemApplied() throws InterruptedException {
		Payment payment = inProgressPayment();
		int pendingAmount = 3_000;
		Refund pending = openPendingMemberRefund(payment, pendingAmount);

		// 둘이 결제 행을 읽는 시점만 맞춘다. 어느 쪽이 이기는지는 진짜 낙관 락이 정하고, 맞추지 않으면
		// 한쪽이 커밋을 마친 뒤에 다른 쪽이 읽어 경합이 아예 성립하지 않는 회차가 섞인다.
		AtomicBoolean aligned = alignPaymentLoads();

		// 밀린 쪽 수를 세지 않는다. 어느 경로로 부르느냐에 따라 값이 달라져 지켜야 할 것을 가리지 않는다.
		runConcurrently(index -> {
			if (index == 0) {
				refundService.complete(pending.getId(), "pg-refund-1");
			} else {
				// 반려는 그 시점 남은 한도 전액을 열어 한도 검사에 걸리지 않는다. 회원 취소로는 언제나
				// 승인 전액을 요청해 이 경합을 세울 수 없다.
				closePaymentUseCase.rejectOrderNotPayable(
					paymentPersistence.findById(payment.getId()).orElseThrow(),
					OrderErrorCode.ORDER_ALREADY_PAID, payment.getAmount(), PG_TRANSACTION_ID,
					PgCallSource.MEMBER_REQUEST);
			}
		});

		// 창이 안 열리면 순차 실행이 되는데 아래 단언은 그때도 통과한다. 경합이 실제로 섰는지를 먼저 본다.
		assertThat(aligned).isTrue();

		Payment stored = reload(payment);
		int refundCount = refundPersistence.findAll().size();
		// 진 쪽이 통째로 되돌아가므로 최종 상태는 둘 중 하나다. 돌려주기로 한 금액이 3,000원인데 환불이
		// 둘이거나, 10,000원인데 실제로 돌아간 금액이 3,000원인 조합은 양쪽이 다 반영됐다는 뜻이다.
		boolean completionWon = stored.getRefundOpenedAmount() == pendingAmount
			&& stored.getRefundSucceededAmount() == pendingAmount
			&& refundCount == 1;
		boolean rejectionWon = stored.getRefundOpenedAmount() == payment.getAmount()
			&& stored.getRefundSucceededAmount() == 0
			&& refundCount == 2;
		assertThat(completionWon || rejectionWon).isTrue();
		assertThat(refundRepository.findById(pending.getId()).orElseThrow().getStatus())
			.isEqualTo(completionWon ? RefundStatus.SUCCEEDED : RefundStatus.UNKNOWN);
	}

	/**
	 * 두 트랜잭션이 결제 행을 다 읽을 때까지 서로 기다리게 한다. 읽는 값도 저장 결과도 진짜 리포지토리가
	 * 정하고 여기서 잡는 것은 순서뿐이다.
	 *
	 * @return 둘이 실제로 만났는지. 한쪽이 이 조회를 안 타게 되면 기다리다 그냥 지나가 경합이 서지 않는데,
	 *         그때도 단언은 순차 실행을 통과시키므로 부르는 쪽이 이 값을 함께 확인한다.
	 */
	private AtomicBoolean alignPaymentLoads() {
		CountDownLatch bothLoaded = new CountDownLatch(THREADS);
		AtomicBoolean aligned = new AtomicBoolean(true);
		willAnswer(invocation -> {
			Object loaded = invocation.callRealMethod();
			bothLoaded.countDown();
			if (!bothLoaded.await(5, TimeUnit.SECONDS)) {
				aligned.set(false);
			}
			return loaded;
		}).given(paymentRepository).findById(any());
		return aligned;
	}

	/** 밀려난 쪽의 수를 돌려준다. 어느 쪽이 밀렸는지는 타이밍에 달려 있어 단언하지 않는다 */
	private int runConcurrently(IntConsumer request) throws InterruptedException {
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(THREADS);
		ConcurrentLinkedQueue<Exception> failures = new ConcurrentLinkedQueue<>();
		ExecutorService executor = Executors.newFixedThreadPool(THREADS);

		for (int i = 0; i < THREADS; i++) {
			int index = i;
			executor.submit(() -> {
				ready.countDown();
				try {
					start.await();
					request.accept(index);
				} catch (Exception ex) {
					failures.add(ex);
				} finally {
					done.countDown();
				}
			});
		}

		ready.await();
		start.countDown();
		done.await();
		executor.shutdown();
		return failures.size();
	}

	private Payment reload(Payment payment) {
		return paymentPersistence.findById(payment.getId()).orElseThrow();
	}

	/** 결과를 모르는 회원 환불. 대사가 그것을 확정하는 사이에 반려가 겹치는 상황을 만든다 */
	private Refund openPendingMemberRefund(Payment payment, int amount) {
		payment.recordApproval(payment.getAmount(), PG_TRANSACTION_ID);
		Refund refund = payment.openRefund(Optional.empty(), amount, RefundReason.ORDER_CANCELED, "IDEM-pending");
		refund.markInProgress(LocalDateTime.now());
		refund.markUnknown();
		Refund saved = refundPersistence.save(refund);
		paymentPersistence.save(payment);
		assertThat(saved.getRequester()).isEqualTo(RefundRequester.MEMBER);
		return saved;
	}

	private Payment inProgressPayment() {
		Member member = saveMember();
		Order order = saveOrder(member);
		Payment payment = Payment.start(order.getId(), member.getId(), PaymentPg.NAVERPAY,
			"PAY-" + (++uniqueSuffix), "idem-" + uniqueSuffix, order.getTotalPrice());
		payment.markInProgress("pg-payment-1", LocalDateTime.now());
		return paymentPersistence.save(payment);
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser("reject-race-" + (++uniqueSuffix) + "@example.com", "password123", "race-user"));
	}

	private Order saveOrder(Member member) {
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = Order.create(member.getId());
		order.addOrderItem(product.getId(), 2, UNIT_PRICE);
		return orderPersistence.saveAndFlush(order);
	}
}
