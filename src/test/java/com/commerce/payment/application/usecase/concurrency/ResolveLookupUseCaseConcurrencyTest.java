package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.times;

import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.usecase.ResolveLookupUseCase;
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 같은 답을 두 흐름이 겹쳐 반영해도 결과가 하나인지 본다. 승인 요청 안의 다시 확인과 대사가 겹치는 경우, 다른
 * 시도의 다시 확인이 드러낸 승인과 그 시도 자신의 확정이 겹치는 경우다.
 *
 * <p>진 쪽은 시도를 읽어 할 일을 정한 뒤 확정 트랜잭션에 들어가기 직전에 세운다. 확정 트랜잭션 안에서 세우면
 * 진 쪽이 주문 행 락을 쥔 채 서서 이긴 쪽이 그 락을 기다리게 된다.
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
class ResolveLookupUseCaseConcurrencyTest {

	private static final int UNIT_PRICE = 5_000;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private ResolveLookupUseCase resolveLookupUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private PaymentService paymentService;

	@MockitoSpyBean
	private PaymentApprovalService paymentApprovalService;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private PgCallGuard pgCallGuard;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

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

	private FakePaymentGateway gateway;

	private static final AtomicInteger uniqueSuffix = new AtomicInteger();

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		gateway = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		FakePgCallGuard.delegatedFrom(pgCallGuard);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			refundPersistence, paymentPersistence, memberPersistence, productPersistence, orderPersistence
		);
	}

	// ── 요청 안의 다시 확인과 대사 ────────────────────────────────

	@DisplayName("받아들일 수 없는 승인을 요청과 대사가 함께 확정해도 진 쪽이 먼저 읽었든 나중에 읽었든 받아들이지 않음 한 번에 환불 행은 하나다")
	@Test
	void resolve_whenBothConfirmUnacceptableApproval_opensOneRefund() throws InterruptedException {
		for (boolean loserReadsFirst : new boolean[] {true, false}) {
			Fixture fixture = unknownAttempt();
			gateway.answerLookup(lookupApproved(fixture.paymentNumber(), fixture.key(), UNIT_PRICE, PgMethod.OTHER, false));

			raceRequestAndBatch(fixture, loserReadsFirst, Point.COMPLETE);

			Payment rejected = reload(fixture);
			assertThat(rejected.getStatus()).isEqualTo(PaymentStatus.REJECTED);
			assertThat(refundPersistence.findAll().stream()
				.filter(refund -> refund.getPaymentId().equals(rejected.getId()))).hasSize(1);
		}
	}

	@DisplayName("번호에 맞는 시도가 없는 다른 결제 번호의 승인을 요청과 대사가 함께 받아도 시도는 한 번 실패로 끝나고 운영자 알림은 하나다")
	@Test
	void resolve_whenBothReceiveUnmatchedOtherApproval_notifiesOnce() throws InterruptedException {
		for (boolean loserReadsFirst : new boolean[] {true, false}) {
			Fixture fixture = unknownAttempt();
			gateway.answerLookup(lookupApproved("PAY-nobody", fixture.key(), UNIT_PRICE, PgMethod.CARD, false));

			raceRequestAndBatch(fixture, loserReadsFirst, Point.COMPLETE_OTHER);

			assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.FAILED);
			then(notificationPort).should(times(1))
				.notifyManualReviewRequired(eq(fixture.order().getId()), eq(fixture.paymentNumber()), any());
		}
	}

	@DisplayName("승인 뒤 취소된 결제를 요청과 대사가 함께 확정해도 완료 한 번에 알림은 많아야 하나이고 환불 행 없이 주문은 결제 완료다")
	@Test
	void resolve_whenBothConfirmCanceledApproval_notifiesAtMostOnce() throws InterruptedException {
		for (boolean loserReadsFirst : new boolean[] {true, false}) {
			Fixture fixture = unknownAttempt();
			gateway.answerLookup(lookupApproved(fixture.paymentNumber(), fixture.key(), UNIT_PRICE, PgMethod.CARD, true));

			raceRequestAndBatch(fixture, loserReadsFirst, Point.COMPLETE);

			assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
			assertThat(orderPersistence.getOrderStatusById(fixture.order().getId())).isEqualTo(OrderStatus.PAID);
			assertThat(refundPersistence.findAll()).isEmpty();
			then(notificationPort).should(times(1))
				.notifyManualReviewRequired(eq(fixture.order().getId()), eq(fixture.paymentNumber()), any());
		}
	}

	// ── 드러난 다른 번호의 승인과 그 시도 자신의 확정 ───────────────

	@DisplayName("시도 X가 드러낸 Y의 승인과 Y 자신의 확정이 겹쳐도 Y는 완료 하나로 끝나고 환불이 없으며 X는 실패다")
	@Test
	void resolve_whenRevealedApprovalOverlapsOwnConfirm_endsInOneState() throws InterruptedException {
		for (boolean revealerLoses : new boolean[] {true, false}) {
			for (boolean loserReadsFirst : new boolean[] {true, false}) {
				Fixture x = unknownAttempt();
				Fixture y = unknownAttempt();
				gateway.answerLookup(lookupApproved(y.paymentNumber(), y.key(), UNIT_PRICE, PgMethod.CARD, false));

				raceRevealerAndOwner(x, y, revealerLoses, loserReadsFirst);

				assertThat(reload(x).getStatus()).isEqualTo(PaymentStatus.FAILED);
				assertThat(reload(y).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
				assertThat(orderPersistence.getOrderStatusById(y.order().getId())).isEqualTo(OrderStatus.PAID);
				assertThat(refundPersistence.findAll()).isEmpty();
			}
		}
	}

	@DisplayName("시도 X가 드러낸 Y의 받아들일 수 없는 승인과 Y 자신의 확정이 겹쳐도 환불 접수는 한 번이고 X는 실패다")
	@Test
	void resolve_whenRevealedUnacceptableApprovalOverlapsOwnConfirm_opensOneRefund() throws InterruptedException {
		for (boolean revealerLoses : new boolean[] {true, false}) {
			for (boolean loserReadsFirst : new boolean[] {true, false}) {
				Fixture x = unknownAttempt();
				Fixture y = unknownAttempt();
				gateway.answerLookup(lookupApproved(y.paymentNumber(), y.key(), UNIT_PRICE, PgMethod.OTHER, false));

				raceRevealerAndOwner(x, y, revealerLoses, loserReadsFirst);

				Payment rejected = reload(y);
				assertThat(reload(x).getStatus()).isEqualTo(PaymentStatus.FAILED);
				assertThat(rejected.getStatus()).isEqualTo(PaymentStatus.REJECTED);
				assertThat(refundPersistence.findAll().stream()
					.filter(refund -> refund.getPaymentId().equals(rejected.getId()))).hasSize(1);
			}
		}
	}

	// ── 순서 만들기 ──────────────────────────────────────────────

	private enum Point {
		COMPLETE,
		COMPLETE_OTHER
	}

	/** 요청 안의 다시 확인이 지는 쪽, 대사가 이기는 쪽이다. 서로 같은 답을 받는다 */
	private void raceRequestAndBatch(Fixture fixture, boolean loserReadsFirst, Point point)
		throws InterruptedException {
		race(point, loserReadsFirst,
			() -> resolveLookupUseCase.resolve(fixture.paymentId(), fixture.key(), PgCallSource.BATCH),
			() -> resolveLookupUseCase.resolve(fixture.paymentId(), fixture.key(), PgCallSource.MEMBER_REQUEST));
	}

	/** X는 Y의 승인을 드러내고, Y는 자기 승인을 확정한다 */
	private void raceRevealerAndOwner(Fixture x, Fixture y, boolean revealerLoses, boolean loserReadsFirst)
		throws InterruptedException {
		Runnable reveal = () -> resolveLookupUseCase.resolve(x.paymentId(), x.key(), PgCallSource.BATCH);
		Runnable own = () -> resolveLookupUseCase.resolve(y.paymentId(), y.key(), PgCallSource.BATCH);
		if (revealerLoses) {
			race(Point.COMPLETE_OTHER, loserReadsFirst, own, reveal);
		} else {
			race(Point.COMPLETE, loserReadsFirst, reveal, own);
		}
	}

	/**
	 * 진 쪽이 먼저 읽는 순서는 진 쪽을 할 일을 정한 뒤 확정 직전에 세우고 이긴 쪽을 끝까지 커밋시킨다.
	 * 나중에 읽는 순서는 이긴 쪽을 다 끝낸 뒤 진 쪽을 돌린다.
	 */
	private void race(Point point, boolean loserReadsFirst, Runnable winner, Runnable loserCall)
		throws InterruptedException {
		if (!loserReadsFirst) {
			winner.run();
			loserCall.run();
			return;
		}

		Gate gate = new Gate();
		switch (point) {
			case COMPLETE -> willAnswer(gate::pause).given(paymentApprovalService).complete(any(), any(), any());
			case COMPLETE_OTHER ->
				willAnswer(gate::pause).given(paymentApprovalService).completeOtherAndFail(any(), any(), any(), any());
		}
		AtomicReference<Throwable> thrown = new AtomicReference<>();
		Thread loser = new Thread(() -> {
			try {
				loserCall.run();
			} catch (Throwable ex) {
				thrown.set(ex);
			}
		});
		gate.loser = loser;
		loser.start();

		assertThat(gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		winner.run();
		gate.release.countDown();
		loser.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		assertThat(thrown.get()).isNull();
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private Payment reload(Fixture fixture) {
		return paymentPersistence.findById(fixture.paymentId()).orElseThrow();
	}

	/** 승인 응답이 끊겨 결과를 모르는 시도 */
	private Fixture unknownAttempt() {
		Member member = memberPersistence.save(
			Member.createUser(MemberEmail.from("resolve-race-" + uniqueSuffix.incrementAndGet() + "@example.com"), "password123", MemberUsername.from("race-user")));
		Product product = productPersistence.save(
			Product.create("상품-" + uniqueSuffix.incrementAndGet(), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		Order saved = orderPersistence.saveAndFlush(order);
		String paymentNumber = startPaymentUseCase.start(new StartPaymentCommand(
			member.getId(), saved.getId(), PaymentPg.TOSSPAYMENTS, "idem-" + uniqueSuffix.incrementAndGet())).paymentNumber();
		Long paymentId = paymentPersistence.findByPaymentNumber(paymentNumber).orElseThrow().getId();
		String key = "pg-key-" + uniqueSuffix.incrementAndGet();
		paymentService.markInProgress(paymentId, key, LocalDateTime.now().minusMinutes(5));
		paymentService.markUnknown(paymentId, false, null);
		return new Fixture(saved, paymentId, paymentNumber, key);
	}

	private record Fixture(Order order, Long paymentId, String paymentNumber, String key) {
	}

	/** 진 쪽 스레드가 처음 닿을 때만 선다 */
	private static final class Gate {

		private final CountDownLatch reached = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private volatile Thread loser;

		private Object pause(InvocationOnMock invocation) throws Throwable {
			if (Thread.currentThread() == loser && reached.getCount() > 0) {
				reached.countDown();
				release.await(WAIT_SECONDS, TimeUnit.SECONDS);
			}
			return invocation.callRealMethod();
		}
	}
}
