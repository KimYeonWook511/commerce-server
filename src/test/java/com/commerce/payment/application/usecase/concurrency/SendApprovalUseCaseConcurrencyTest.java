package com.commerce.payment.application.usecase.concurrency;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.declined;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static com.commerce.payment.application.port.FakePaymentGateway.undetermined;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.application.usecase.ResolveLookupUseCase;
import com.commerce.payment.application.usecase.SendApprovalUseCase;
import com.commerce.payment.application.usecase.StartPaymentUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 승인 답을 기다리는 동안 다른 흐름이 시도를 완료로 끝냈을 때, 늦게 온 거절이나 판단할 수 없는 답이 완료를 덮지
 * 않는지 본다. 완료가 먼저 커밋된 순서와, 답을 반영하려고 시도를 읽은 뒤 저장 직전에 완료가 커밋된 순서를 모두 만든다.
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
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class SendApprovalUseCaseConcurrencyTest {

	private static final int UNIT_PRICE = 5_000;
	private static final long WAIT_SECONDS = 10;
	private static final String LATE_REASON = "늦게 온 답의 문구";

	@Autowired
	private SendApprovalUseCase sendApprovalUseCase;

	@Autowired
	private ResolveLookupUseCase resolveLookupUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	/** 답을 반영하는 쪽을 저장 직전에 세우려고 감싼다 */
	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	/** 부딪힌 뒤 다시 판정했는지 호출 수로 보려고 감싼다 */
	@MockitoSpyBean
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

	@Autowired
	private RefundPersistenceTestSupport refundPersistence;

	@Autowired
	private PgCallLogPersistenceTestSupport pgCallLogPersistence;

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
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence
		);
	}

	@DisplayName("완료가 먼저 커밋된 시도에 늦게 온 거절 답은 아무것도 바꾸지 않는다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void reflectDecline_whenCompletionCommitsFirst_keepsSucceeded(PaymentStatus status) {
		Payment attempt = pendingAttempt(status);
		gateway.answerApproval(declined("카드사에서 거절했습니다"));
		SendApprovalUseCase.Sent sent = send(attempt);

		complete(attempt);
		sendApprovalUseCase.reflect(sent);

		then(paymentService).should(times(1)).decline(eq(attempt.getId()), any());
		assertStillSucceeded(attempt);
	}

	@DisplayName("거절 답을 반영하다 커밋 전에 완료와 부딪히면 다시 판정해 완료를 그대로 둔다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void reflectDecline_whenCollidesWithCompletion_keepsSucceeded(PaymentStatus status) throws InterruptedException {
		Payment attempt = pendingAttempt(status);
		gateway.answerApproval(declined("카드사에서 거절했습니다"));
		SendApprovalUseCase.Sent sent = send(attempt);

		reflectWhileCompleting(attempt, sent);

		then(paymentService).should(times(2)).decline(eq(attempt.getId()), any());
		assertStillSucceeded(attempt);
	}

	@DisplayName("완료가 먼저 커밋된 시도에 늦게 온 판단할 수 없는 답은 아무것도 바꾸지 않는다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void reflectUndetermined_whenCompletionCommitsFirst_keepsSucceeded(PaymentStatus status) {
		Payment attempt = pendingAttempt(status);
		gateway.answerApproval(undetermined(true, false, LATE_REASON));
		SendApprovalUseCase.Sent sent = send(attempt);

		complete(attempt);
		sendApprovalUseCase.reflect(sent);

		then(paymentService).should(times(1)).markUnknown(eq(attempt.getId()), anyBoolean(), eq(LATE_REASON));
		assertStillSucceeded(attempt);
	}

	@DisplayName("판단할 수 없는 답을 반영하다 커밋 전에 완료와 부딪히면 다시 판정해 완료를 그대로 둔다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = PaymentStatus.class, names = {"IN_PROGRESS", "UNKNOWN"})
	void reflectUndetermined_whenCollidesWithCompletion_keepsSucceeded(PaymentStatus status)
		throws InterruptedException {
		Payment attempt = pendingAttempt(status);
		gateway.answerApproval(undetermined(true, false, LATE_REASON));
		SendApprovalUseCase.Sent sent = send(attempt);

		reflectWhileCompleting(attempt, sent);

		then(paymentService).should(times(2)).markUnknown(eq(attempt.getId()), anyBoolean(), eq(LATE_REASON));
		assertStillSucceeded(attempt);
	}

	// ── 순서 만들기 ──────────────────────────────────────────────

	/** 다른 흐름이 결제 키로 다시 확인해 시도를 완료로 끝낸다 */
	private void complete(Payment attempt) {
		gateway.answerLookup(lookupApproved(
			attempt.getPaymentNumber(), attempt.getPgPaymentKey(), UNIT_PRICE, PgMethod.CARD, false));
		resolveLookupUseCase.resolve(attempt.getId(), attempt.getPgPaymentKey(), PgCallSource.BATCH);
		assertThat(reload(attempt).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
	}

	/** 답을 반영하는 쪽이 확인 중인 시도를 읽고 저장하기 직전에 선 사이 완료를 커밋시킨다 */
	private void reflectWhileCompleting(Payment attempt, SendApprovalUseCase.Sent sent) throws InterruptedException {
		Gate gate = new Gate();
		willAnswer(gate::pause).given(paymentRepository).saveChecked(any());
		AtomicReference<Throwable> thrown = new AtomicReference<>();
		Thread loser = new Thread(() -> {
			try {
				sendApprovalUseCase.reflect(sent);
			} catch (Throwable ex) {
				thrown.set(ex);
			}
		});
		gate.loser = loser;
		loser.start();

		assertThat(gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		complete(attempt);
		gate.release.countDown();
		loser.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		assertThat(loser.isAlive()).isFalse();
		assertThat(thrown.get()).isNull();
	}

	private void assertStillSucceeded(Payment attempt) {
		Payment succeeded = reload(attempt);
		assertThat(succeeded.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
		assertThat(succeeded.getApprovedAmount()).isEqualTo(UNIT_PRICE);
		assertThat(succeeded.getCloseCode()).isNull();
		assertThat(succeeded.getFailureReason()).isNull();
		assertThat(orderPersistence.getOrderStatusById(attempt.getOrderId())).isEqualTo(OrderStatus.PAID);
		assertThat(refundPersistence.findAll()).isEmpty();
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private SendApprovalUseCase.Sent send(Payment attempt) {
		return sendApprovalUseCase.send(attempt, attempt.getAmount(), PgCallSource.BATCH).orElseThrow();
	}

	private Payment reload(Payment attempt) {
		return paymentPersistence.findById(attempt.getId()).orElseThrow();
	}

	/** 승인을 요청해 확인 중이 된 시도. 결과 불명이면 첫 승인의 답이 담겨 있다 */
	private Payment pendingAttempt(PaymentStatus status) {
		Member member = memberPersistence.save(
			Member.createUser(MemberEmail.from("send-approval-race-" + uniqueSuffix.incrementAndGet() + "@example.com"), "password123", MemberUsername.from("send-user")));
		Product product = productPersistence.save(
			Product.create("상품-" + uniqueSuffix.incrementAndGet(), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		Long orderId = orderPersistence.saveAndFlush(order).getId();
		Long paymentId = paymentPersistence.findByPaymentNumber(start(member.getId(), orderId)).orElseThrow().getId();
		paymentService.markInProgress(paymentId, "pg-key-" + uniqueSuffix.incrementAndGet(), LocalDateTime.now());
		if (status == PaymentStatus.UNKNOWN) {
			paymentService.markUnknown(paymentId, true, "첫 답의 문구");
		}
		Payment attempt = paymentPersistence.findById(paymentId).orElseThrow();
		assertThat(attempt.getStatus()).isEqualTo(status);
		return attempt;
	}

	private String start(Long memberId, Long orderId) {
		return startPaymentUseCase.start(new StartPaymentCommand(
			memberId, orderId, PaymentPg.TOSSPAYMENTS, "idem-" + uniqueSuffix.incrementAndGet())).paymentNumber();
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
