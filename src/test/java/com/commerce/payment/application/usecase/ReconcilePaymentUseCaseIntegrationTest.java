package com.commerce.payment.application.usecase;

import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;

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
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 대사가 어떤 결제를 고르고 집는지 실제 DB 위에서 확인한다. 대상 조회가 인덱스와 상태 조건 위에 서 있고,
 * 집었다는 기록이 건마다 따로 커밋된다는 것도 진짜 커밋 경계에서만 드러난다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class
})
class ReconcilePaymentUseCaseIntegrationTest {

	private static final int UNIT_PRICE = 5_000;
	private static final String PG_PAYMENT_KEY = "pg-payment-1";
	private static final String PG_TRANSACTION_ID = "hist-1";

	@Autowired
	private ReconcilePaymentUseCase reconcilePaymentUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	@Autowired
	private PaymentService paymentService;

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

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	/** 집은 건을 결제 키로 다시 확인하는 데까지 간다. 여기서는 답을 받지 못한 것으로 두어 집기만 본다 */
	@BeforeEach
	void setUp() {
		given(paymentGatewayPort.lookup(any(), any())).willReturn(PgLookupResult.unanswered(false));
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			paymentPersistence, memberPersistence, productPersistence, orderPersistence
		);
	}

	// ── 대상 고르기 ──────────────────────────────────────────────

	@DisplayName("결과를 모르는 결제를 집으면 회차와 집은 시각이 커밋된다")
	@Test
	void reconcile_whenPaymentIsUnknown_commitsThePickRecord() {
		Fixture fixture = unknownPayment();

		reconcilePaymentUseCase.reconcile();

		Payment payment = reload(fixture);
		assertThat(payment.getReconcileCount()).isEqualTo(1);
		assertThat(payment.getLastReconcileAt()).isNotNull();
		assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
	}

	@DisplayName("승인을 부른 지 대사 유예가 지나지 않은 결제는 집지 않는다")
	@Test
	void reconcile_whenApprovalCallIsStillInFlight_leavesPaymentUntouched() {
		Fixture fixture = readyPayment();
		Payment calling = fixture.payment();
		calling.markInProgress(PG_PAYMENT_KEY, LocalDateTime.now());
		paymentPersistence.save(calling);

		reconcilePaymentUseCase.reconcile();

		// 요청 흐름이 아직 그 호출을 쥐고 있을 수 있다.
		assertThat(reload(fixture).getReconcileCount()).isZero();
	}

	@DisplayName("종착에 이른 결제는 대사가 다시 보지 않아 상태가 그대로다")
	@Test
	void reconcile_whenPaymentAlreadySettled_leavesItUntouched() {
		Fixture succeeded = unknownPayment();
		Payment done = succeeded.payment();
		done.succeed(approvalOf(done, succeeded.amount(), PG_TRANSACTION_ID));
		paymentPersistence.save(done);

		Fixture failed = unknownPayment();
		Payment closed = failed.payment();
		closed.failByLookup(PaymentCloseCode.PG_DECLINED,
			PgLookupAnswer.notApprovable(closed.getPaymentNumber(), closed.getAmount(), "거절"), null);
		paymentPersistence.save(closed);

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(succeeded).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(reload(succeeded).getReconcileCount()).isZero();
		assertThat(reload(failed).getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(reload(failed).getReconcileCount()).isZero();
	}

	@DisplayName("여러 번 집힌 결제도 통지 시간을 넘긴 뒤까지 계속 대사 대상이 된다")
	@Test
	void reconcile_whenPickedManyTimes_keepsRecovering() {
		Fixture fixture = unknownPayment();
		Payment stale = fixture.payment();
		for (int round = 0; round < 12; round++) {
			stale.recordReconciled(round, LocalDateTime.now().minusHours(6));
		}
		stale.recordNotified(LocalDateTime.now().minusHours(3));
		paymentPersistence.save(stale);

		reconcilePaymentUseCase.reconcile();

		// 멈추면 그 결제가 활성 슬롯을 쥔 채 남아 그 주문을 영영 결제할 수 없다.
		assertThat(reload(fixture).getReconcileCount()).isEqualTo(13);
	}

	// ── 겹친 집기 ────────────────────────────────────────────────

	@DisplayName("집기가 다른 주기와 겹쳐 낙관 락에 걸리면 그 건만 건너뛰고 남은 건은 계속 집는다")
	@Test
	void reconcile_whenClaimLosesOptimisticLock_skipsOnlyThatOne() {
		Fixture contended = unknownPayment();
		Fixture remaining = unknownPayment();
		// 두 집기가 실제로 겹쳐 진 쪽이 받는 것. 값 재확인이 아니라 이 갈래를 세운다.
		willThrow(new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED))
			.given(paymentRepository)
			.saveChecked(argThat(payment -> contended.payment().getId().equals(payment.getId())));

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(contended).getReconcileCount()).isZero();
		// 진 쪽에서 회차가 통째로 깨지면 뒤의 건이 그 주기에 영영 안 돌아간다.
		assertThat(reload(remaining).getReconcileCount()).isEqualTo(1);
	}

	@DisplayName("다른 주기가 먼저 집어 커밋한 건은 다시 집지 않고 그 회차의 남은 건은 계속 집는다")
	@Test
	void reconcile_whenAnotherRoundAlreadyCommittedItsClaim_skipsItAndKeepsGoing() {
		Fixture taken = unknownPayment();
		Fixture remaining = unknownPayment();

		// 목록을 받은 직후 다른 주기가 첫 건을 집어 커밋한 상황. 갱신이 이미 끝났으므로 낙관 락은 이 창을
		// 가리지 못하고, 집을 때 본 회차와 달라졌다는 것만이 그 사실을 알려 준다.
		AtomicBoolean claimedByOther = new AtomicBoolean();
		willAnswer(invocation -> {
			Object targets = invocation.callRealMethod();
			if (claimedByOther.compareAndSet(false, true)) {
				paymentService.recordReconciled(taken.payment().getId(), 0, LocalDateTime.now());
			}
			return targets;
		}).given(paymentRepository).findUnknownReconcileTargets(anyInt(), anyInt(), any());

		reconcilePaymentUseCase.reconcile();

		assertThat(reload(taken).getReconcileCount()).isEqualTo(1);
		assertThat(reload(remaining).getReconcileCount()).isEqualTo(1);
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private Payment reload(Fixture fixture) {
		return paymentPersistence.findById(fixture.payment().getId()).orElseThrow();
	}

	/** 승인을 부르고 응답을 못 받은 채 대사 유예를 넘긴 결제 */
	private Fixture unknownPayment() {
		Fixture fixture = readyPayment();
		Payment payment = fixture.payment();
		payment.markInProgress(PG_PAYMENT_KEY, LocalDateTime.now().minusMinutes(5));
		payment.markUnknown(false, null);
		return new Fixture(fixture.member(), fixture.order(), paymentPersistence.save(payment));
	}

	private Fixture readyPayment() {
		Member member = saveMember();
		Order order = saveOrder(member);
		Payment payment = Payment.start(order.getId(), member.getId(), PaymentPg.TOSSPAYMENTS,
			"PAY-" + (++uniqueSuffix), "idem-" + uniqueSuffix, order.getTotalPrice());
		return new Fixture(member, order, paymentPersistence.save(payment));
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser(MemberEmail.from("reconcile-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("recon-user")));
	}

	private Order saveOrder(Member member) {
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = Order.create(member.getId());
		order.addOrderItem(product.getId(), 1, UNIT_PRICE);
		return orderPersistence.saveAndFlush(order);
	}

	private record Fixture(Member member, Order order, Payment payment) {

		private int amount() {
			return payment.getAmount();
		}
	}
}
