package com.commerce.payment.application.usecase;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.approved;
import static com.commerce.payment.application.port.FakePaymentGateway.declined;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupAwaitingApproval;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupNotApprovable;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupNotFinished;
import static com.commerce.payment.application.port.FakePaymentGateway.undetermined;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderPaymentDeadline;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.domain.repository.OrderRepository;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.application.dto.PaymentView;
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
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.domain.VisibleState;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.PaymentRepository;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * 승인 요청을 실제 DB 위에서 끝까지 돌린다. 결제사는 테스트가 답을 정하는 가짜이고, "결제사에서 승인돼 있지
 * 않다"는 가짜 결제사가 승인 호출을 받지 않았거나 승인한 결제 번호가 없는 것으로 본다.
 *
 * <p>판정·전이·확정이 각자 커밋되고 경합에 지면 다시 판정하는 경계는 진짜 트랜잭션에서만 드러난다. 저장 실패와
 * 경합은 실제 빈을 감싸 일으킨다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class
})
class ApprovePaymentUseCaseIntegrationTest {

	private static final int UNIT_PRICE = 5_000;
	private static final long WAIT_SECONDS = 10;

	@Autowired
	private ApprovePaymentUseCase approvePaymentUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private GetPaymentUseCase getPaymentUseCase;

	@Autowired
	private ReconcilePaymentUseCase reconcilePaymentUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private OrderPaymentDeadline orderPaymentDeadline;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoBean
	private PgCallGuard pgCallGuard;

	@MockitoBean
	private NotificationPort notificationPort;

	@MockitoBean
	private StockRestoreAlertPort stockRestoreAlertPort;

	@MockitoBean
	private Clock clock;

	@MockitoSpyBean
	private PaymentRepository paymentRepository;

	@MockitoSpyBean
	private OrderRepository orderRepository;

	@MockitoSpyBean
	private PaymentService paymentService;

	@MockitoSpyBean
	private PaymentApprovalService paymentApprovalService;

	@MockitoSpyBean
	private PgCallLogService pgCallLogService;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private TransactionTemplate transactionTemplate;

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
	private FakePgCallGuard circuit;

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		gateway = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		circuit = FakePgCallGuard.delegatedFrom(pgCallGuard);
		willAnswer(invocation -> Instant.now()).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		gateway.releaseApproval();
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence
		);
	}

	// ── 승인됨 ───────────────────────────────────────────────────

	@DisplayName("카드로 승인되면 완료를 돌려주고, 조회도 완료이며, 같은 주문의 새 결제 시작은 이미 결제된 주문으로 거부된다")
	@Test
	void approve_whenCardApproved_returnsSucceededAndOrderIsPaid() {
		Fixture fixture = readyAttempt();

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(orderPersistence.getOrderStatusById(fixture.order().getId())).isEqualTo(OrderStatus.PAID);
		assertRejected(() -> start(fixture.member(), fixture.order()), PaymentErrorCode.ORDER_ALREADY_PAID);
		assertThat(gateway.approveSources()).containsExactly(PgCallSource.MEMBER_REQUEST);
	}

	@DisplayName("간편결제로 승인되어도 카드와 같이 완료다")
	@Test
	void approve_whenEasyPayApproved_returnsSucceeded() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.EASY_PAY));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertRejected(() -> start(fixture.member(), fixture.order()), PaymentErrorCode.ORDER_ALREADY_PAID);
	}

	@DisplayName("카드·간편결제가 아닌 결제수단으로 승인되면 받아들이지 않음이고 승인 금액 전부를 환불로 접수하되 결제사로 보내지 않는다")
	@Test
	void approve_whenOtherMethodApproved_rejectsAndOpensRefundOfWholeAmount() {
		Fixture fixture = readyAttempt();
		String key = key();
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.OTHER));

		PaymentView result = approve(fixture, key, UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(result.refundAmount()).isEqualTo(UNIT_PRICE);
		assertThat(get(fixture).refundAmount()).isEqualTo(UNIT_PRICE);
		Payment rejected = reload(fixture);
		assertThat(rejected.getCloseCode()).isEqualTo(PaymentCloseCode.METHOD_NOT_ALLOWED);
		assertThat(rejected.getPgPaymentKey()).isEqualTo(key);
		assertThat(refundsOf(rejected)).singleElement().satisfies(refund -> {
			assertThat(refund.getAmount()).isEqualTo(UNIT_PRICE);
			assertThat(refund.getStatus()).isEqualTo(RefundStatus.READY);
		});
		// 승인 흐름은 환불을 결제사로 보내지 않는다. 결제사에 나간 것은 승인 한 번뿐이다.
		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(gateway.lookupCalls()).isZero();
		assertThat(gateway.cancelCalls()).isZero();
		assertThat(orderPersistence.getOrderStatusById(fixture.order().getId())).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("받아들이지 않은 결제 시도의 환불은 열린 지 10초 뒤 발송 배치가 보내 결제사에서 승인 금액 전부 취소되고 주문은 그대로다")
	@Test
	void approve_whenRejected_dispatchBatchSendsRefundAfterGap() {
		Fixture fixture = readyAttempt();
		String key = key();
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.OTHER));
		approve(fixture, key, UNIT_PRICE);

		dispatchRefundUseCase.dispatch();
		assertThat(gateway.cancelCalls()).isZero();

		willAnswer(invocation -> Instant.now().plusSeconds(11)).given(clock).instant();
		dispatchRefundUseCase.dispatch();

		assertThat(refundsOf(reload(fixture))).singleElement()
			.extracting(Refund::getStatus).isEqualTo(RefundStatus.SUCCEEDED);
		assertThat(gateway.pgCancels(key)).singleElement().satisfies(cancel -> {
			assertThat(cancel.done()).isTrue();
			assertThat(cancel.amount()).isEqualTo(UNIT_PRICE);
		});
		assertThat(gateway.cancelSources()).containsExactly(PgCallSource.BATCH);
		assertThat(orderPersistence.getOrderStatusById(fixture.order().getId())).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("결제사가 주문 금액과 다른 금액으로 승인하면 받아들이지 않음이고 돌려줄 금액은 그 승인 금액이며, 새 결제 시작은 새 결제 번호를 받는다")
	@Test
	void approve_whenApprovedWithDifferentAmount_rejectsWithApprovedAmount() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), 4_000, PgMethod.CARD));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(result.refundAmount()).isEqualTo(4_000);
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.AMOUNT_MISMATCH);
		PaymentView restarted = start(fixture.member(), fixture.order());
		assertThat(restarted.paymentNumber()).isNotEqualTo(fixture.paymentNumber());
		assertThat(restarted.status()).isEqualTo(VisibleState.Status.READY);
	}

	@DisplayName("받아들이지 않음이 된 주문을 다시 결제해 승인을 마치면 완료된다")
	@Test
	void approve_afterRejectedAttempt_newAttemptSucceeds() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.OTHER));
		approve(fixture, key(), UNIT_PRICE);
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.CARD));

		Fixture retried = fixture.withAttempt(start(fixture.member(), fixture.order()));
		PaymentView result = approve(retried, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.REJECTED);
	}

	@DisplayName("승인 답에 다른 결제 번호가 실려 오면 이 시도는 실패이고, 그 번호의 확인 중인 시도는 완료되어 그 주문의 새 결제 시작은 이미 결제된 주문으로 거부된다")
	@Test
	void approve_whenApprovalCarriesOtherPaymentNumber_failsThisAndCompletesTheOther() {
		Fixture fixture = readyAttempt();
		Fixture other = readyAttempt();
		String otherKey = key();
		paymentService.markInProgress(reload(other).getId(), otherKey, LocalDateTime.now());
		String sentKey = key();
		gateway.answerApproval(approved(other.paymentNumber(), otherKey, UNIT_PRICE, PgMethod.CARD));

		PaymentView result = approve(fixture, sentKey, UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(result.failureReason()).isNull();
		Payment failed = reload(fixture);
		assertThat(failed.getCloseCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
		assertThat(failed.getPgPaymentKey()).isEqualTo(sentKey);
		assertThat(get(other).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertRejected(() -> start(other.member(), other.order()), PaymentErrorCode.ORDER_ALREADY_PAID);
	}

	@DisplayName("승인 답의 결제 번호에 맞는 시도가 없어 보내는 운영자 알림이 실패해도 회원 응답과 시도 상태는 알림이 성공했을 때와 같다")
	@Test
	void approve_whenAlertForUnknownRevealedNumberFails_answersAsIfAlertSucceeded() {
		Fixture alerted = readyAttempt();
		Fixture alertFailed = readyAttempt();

		MemberFlowOutcome succeeded = approveRevealingUnknownNumber(alerted);
		willThrow(new IllegalStateException("알림 전송 실패"))
			.given(notificationPort).notifyManualReviewRequired(any(), any(), any());
		MemberFlowOutcome failed = approveRevealingUnknownNumber(alertFailed);

		assertThat(failed).isEqualTo(succeeded);
		assertThat(failed.view().status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(failed.closeCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
		then(notificationPort).should()
			.notifyManualReviewRequired(eq(alertFailed.order().getId()), eq(alertFailed.paymentNumber()), any());
	}

	@DisplayName("다시 확인한 답이 다른 시도의 승인 뒤 취소된 결제를 가리켜 보내는 운영자 알림이 실패해도 회원 응답과 두 시도의 상태는 알림이 성공했을 때와 같다")
	@Test
	void approve_whenAlertForOtherCanceledApprovalFails_answersAsIfAlertSucceeded() {
		Fixture alerted = readyAttempt();
		Fixture alertedOther = readyAttempt();
		Fixture alertFailed = readyAttempt();
		Fixture alertFailedOther = readyAttempt();

		MemberFlowOutcome succeeded = approveRevealingOthersCanceledApproval(alerted, alertedOther);
		willThrow(new IllegalStateException("알림 전송 실패"))
			.given(notificationPort).notifyManualReviewRequired(any(), any(), any());
		MemberFlowOutcome failed = approveRevealingOthersCanceledApproval(alertFailed, alertFailedOther);

		assertThat(failed).isEqualTo(succeeded);
		assertThat(failed.view().status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(failed.otherStatus()).isEqualTo(VisibleState.Status.SUCCEEDED);
		then(notificationPort).should()
			.notifyManualReviewRequired(eq(alertFailedOther.order().getId()), eq(alertFailedOther.paymentNumber()), any());
	}

	@DisplayName("드러난 승인의 결제 번호가 다른 회원의 결제 대기면 그 시도는 받아들이지 않음과 환불 접수로 끝나고 주문은 결제 완료가 되지 않는다")
	@Test
	void approve_whenApprovalRevealsAnotherMembersReadyAttempt_rejectsIt() {
		Fixture fixture = readyAttempt();
		Fixture other = readyAttempt();
		String revealedKey = key();
		gateway.answerApproval(approved(other.paymentNumber(), revealedKey, UNIT_PRICE, PgMethod.CARD));

		approve(fixture, key(), UNIT_PRICE);

		assertThat(get(other).status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(get(other).refundAmount()).isEqualTo(UNIT_PRICE);
		Payment rejected = reload(other);
		assertThat(rejected.getCloseCode()).isEqualTo(PaymentCloseCode.ATTEMPT_NOT_PENDING);
		// 승인 요청을 받은 적이 없는 시도에도 승인의 결제 키가 남아야 결제사에서 그 결제를 취소할 수 있다.
		assertThat(rejected.getPgPaymentKey()).isEqualTo(revealedKey);
		assertThat(refundsOf(rejected)).hasSize(1);
		assertThat(orderPersistence.getOrderStatusById(other.order().getId())).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("드러난 승인의 결제 번호가 실패한 시도면 받아들이지 않음으로 바뀌고 결제 키는 드러난 승인의 값으로 덮인다")
	@Test
	void approve_whenApprovalRevealsFailedAttempt_rejectsItWithRevealedKey() {
		Fixture fixture = readyAttempt();
		Fixture other = readyAttempt();
		gateway.answerApproval(declined("카드사 거절"));
		approve(other, "pg-key-sent-by-other", UNIT_PRICE);
		String revealedKey = key();
		gateway.answerApproval(approved(other.paymentNumber(), revealedKey, UNIT_PRICE, PgMethod.CARD));

		approve(fixture, key(), UNIT_PRICE);

		Payment rejected = reload(other);
		assertThat(rejected.getStatus()).isEqualTo(PaymentStatus.REJECTED);
		assertThat(rejected.getPgPaymentKey()).isEqualTo(revealedKey);
		assertThat(get(other).refundAmount()).isEqualTo(UNIT_PRICE);
		assertThat(refundsOf(rejected)).hasSize(1);
	}

	@DisplayName("드러난 승인의 결제 번호가 새 결제 시작으로 중단된 시도면 받아들이지 않음으로 바뀌고 환불을 접수한다")
	@Test
	void approve_whenApprovalRevealsSupersededAttempt_rejectsIt() {
		Fixture fixture = readyAttempt();
		Fixture superseded = readyAttempt();
		start(superseded.member(), superseded.order());
		gateway.answerApproval(approved(superseded.paymentNumber(), key(), UNIT_PRICE, PgMethod.CARD));

		approve(fixture, key(), UNIT_PRICE);

		assertThat(get(superseded).status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(get(superseded).refundAmount()).isEqualTo(UNIT_PRICE);
	}

	@DisplayName("이미 완료인 시도의 승인이 다른 시도의 답으로 다시 드러나도 완료 그대로이고 환불이 생기지 않는다")
	@Test
	void approve_whenApprovalRevealsAlreadySucceededAttempt_keepsItSucceeded() {
		Fixture paid = readyAttempt();
		String paidKey = key();
		approve(paid, paidKey, UNIT_PRICE);
		Fixture fixture = readyAttempt();
		gateway.answerApproval(approved(paid.paymentNumber(), paidKey, UNIT_PRICE, PgMethod.CARD));

		PaymentView result = approve(fixture, paidKey, UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(get(paid).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(refundsOf(reload(paid))).isEmpty();
		assertRejected(() -> start(paid.member(), paid.order()), PaymentErrorCode.ORDER_ALREADY_PAID);
	}

	@DisplayName("같은 주문에 완료된 시도가 있는데 그 주문의 실패한 시도의 승인이 드러나면 그 시도만 받아들이지 않음이 되고 완료는 그대로다")
	@Test
	void approve_whenRevealedAttemptsOrderAlreadyPaid_rejectsOnlyThatAttempt() {
		Fixture declinedFirst = readyAttempt();
		gateway.answerApproval(declined("카드사 거절"));
		approve(declinedFirst, key(), UNIT_PRICE);
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.CARD));
		Fixture paid = declinedFirst.withAttempt(start(declinedFirst.member(), declinedFirst.order()));
		approve(paid, key(), UNIT_PRICE);
		Fixture fixture = readyAttempt();
		gateway.answerApproval(approved(declinedFirst.paymentNumber(), key(), UNIT_PRICE, PgMethod.CARD));

		approve(fixture, key(), UNIT_PRICE);

		assertThat(get(declinedFirst).status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(get(declinedFirst).refundAmount()).isEqualTo(UNIT_PRICE);
		assertThat(get(paid).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(refundsOf(reload(paid))).isEmpty();
	}

	@DisplayName("200자 결제 키도 잘리지 않고 담겨 승인된다")
	@Test
	void approve_whenPaymentKeyIs200Chars_storesItWhole() {
		Fixture fixture = readyAttempt();
		String longKey = "k".repeat(200);

		PaymentView result = approve(fixture, longKey, UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(reload(fixture).getPgPaymentKey()).isEqualTo(longKey);
	}

	@DisplayName("승인 호출 기록에 결과가 채워지고 결제사 멱등키는 결제 번호다")
	@Test
	void approve_whenCalled_recordsCallWithPaymentNumberAsIdempotencyKey() {
		Fixture fixture = readyAttempt();

		approve(fixture, key(), UNIT_PRICE);

		assertThat(pgCallLogPersistence.findAll()).singleElement().satisfies(callLog -> {
			assertThat(callLog.getPaymentId()).isEqualTo(reload(fixture).getId());
			assertThat(callLog.getPgIdempotencyKey()).isEqualTo(fixture.paymentNumber());
			assertThat(callLog.getRespondedAt()).isNotNull();
		});
	}

	// ── 바로 실패 ────────────────────────────────────────────────

	@DisplayName("결제사가 이유를 밝히고 거절하면 실패와 거절 사유가 돌아오고 새 결제 시작은 새 결제 번호를 받는다")
	@Test
	void approve_whenDeclinedWithReason_returnsFailedWithReason() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(declined("카드사에서 거절했습니다"));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(result.failureReason()).isEqualTo("카드사에서 거절했습니다");
		assertThat(get(fixture).failureReason()).isEqualTo("카드사에서 거절했습니다");
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
		assertThat(gateway.approvedPaymentNumbers()).isEmpty();
		PaymentView restarted = start(fixture.member(), fixture.order());
		assertThat(restarted.paymentNumber()).isNotEqualTo(fixture.paymentNumber());
	}

	@DisplayName("510자 거절 사유도 잘리지 않고 커밋된다")
	@Test
	void approve_whenDeclineReasonIs510Chars_storesItWhole() {
		Fixture fixture = readyAttempt();
		String reason = "가".repeat(510);
		gateway.answerApproval(declined(reason));

		approve(fixture, key(), UNIT_PRICE);

		assertThat(reload(fixture).getFailureReason()).isEqualTo(reason);
	}

	@DisplayName("승인이 거절된 주문을 새 결제 시작으로 다시 결제해 승인을 마치면 완료된다")
	@Test
	void approve_afterDeclinedAttempt_newAttemptSucceeds() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(declined("거절"));
		approve(fixture, key(), UNIT_PRICE);
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.CARD));

		Fixture retried = fixture.withAttempt(start(fixture.member(), fixture.order()));

		assertThat(approve(retried, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
	}

	@DisplayName("결제창 금액이 주문 금액과 다르면 결제사를 부르지 않고 실패로 끝내며 조회도 실패다")
	@Test
	void approve_whenWindowAmountDiffers_failsWithoutCallingGateway() {
		Fixture fixture = readyAttempt();

		PaymentView result = approve(fixture, key(), UNIT_PRICE - 1);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.WINDOW_AMOUNT_MISMATCH);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(circuit.granted()).isZero();
	}

	// ── 판단할 수 없는 답 ─────────────────────────────────────────

	@DisplayName("승인 답을 받지 못하면 그 자리에서 다시 확인하지 않고 확인 중을 돌려준다")
	@Test
	void approve_whenApprovalUnanswered_returnsPendingWithoutLookup() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(false, false, null));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(gateway.lookupCalls()).isZero();
	}

	@DisplayName("판단할 수 없는 답을 받고 다시 확인에도 답이 없으면 확인 중을 돌려주고 결제사 장애라는 거부는 하지 않는다")
	@Test
	void approve_whenAnsweredButLookupUnanswered_returnsPending() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, false, null));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(gateway.lookupCalls()).isEqualTo(1);
	}

	@DisplayName("판단할 수 없는 답을 받고 다시 확인한 답이 승인 전이어도 승인을 다시 보내지 않고 확인 중을 돌려준다")
	@Test
	void approve_whenLookupAwaitingApproval_returnsPendingWithoutResending() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, false, "일시적인 오류가 발생했습니다"));
		gateway.answerLookup(lookupAwaitingApproval(fixture.paymentNumber(), UNIT_PRICE));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(gateway.lookupCalls()).isEqualTo(1);
	}

	@DisplayName("이미 처리된 결제라는 답은 그것만으로 완료가 되지 않고 다시 확인한 승인으로 완료가 된다")
	@Test
	void approve_whenAlreadyProcessedThenLookupApproved_succeedsByLookup() {
		Fixture fixture = readyAttempt();
		String key = key();
		gateway.answerApproval(undetermined(true, false, null));
		gateway.answerLookup(lookupApproved(fixture.paymentNumber(), key, UNIT_PRICE, PgMethod.CARD, false));

		PaymentView result = approve(fixture, key, UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(gateway.lookupSources()).containsExactly(PgCallSource.MEMBER_REQUEST);
	}

	@DisplayName("승인 가능 시간이 지났다는 답 뒤 다시 확인이 더는 승인될 수 없다고 하면 실패이고 처음 답의 문구가 거절 사유로 온다")
	@Test
	void approve_whenExpiredThenLookupNotApprovable_failsWithFirstMessage() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, false, "결제 시간이 만료되었습니다"));
		gateway.answerLookup(lookupNotApprovable(fixture.paymentNumber(), UNIT_PRICE, null));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(result.failureReason()).isEqualTo("결제 시간이 만료되었습니다");
		assertThat(start(fixture.member(), fixture.order()).paymentNumber()).isNotEqualTo(fixture.paymentNumber());
	}

	@DisplayName("일시적인 오류라는 답 뒤 다시 확인이 더는 승인될 수 없다고 하면 실패이고, 승인됐다고 하면 완료다")
	@Test
	void approve_whenProviderErrorThenLookup_followsLookupAnswer() {
		Fixture failing = readyAttempt();
		gateway.answerApproval(undetermined(true, false, "일시적인 오류가 발생했습니다"));
		gateway.answerLookup(lookupNotApprovable(failing.paymentNumber(), UNIT_PRICE, "승인 실패"));
		assertThat(approve(failing, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.FAILED);

		Fixture approving = readyAttempt();
		String key = key();
		gateway.answerLookup(lookupApproved(approving.paymentNumber(), key, UNIT_PRICE, PgMethod.CARD, false));
		assertThat(approve(approving, key, UNIT_PRICE).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
	}

	@DisplayName("이유 없는 거절 뒤 다시 확인한 금액이 보낸 것과 다르고 승인되지 않았으면 실패이고 결제사에서 승인되지 않았다")
	@Test
	void approve_whenDeclinedWithoutReasonAndLookupAmountDiffers_fails() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, true, null));
		gateway.answerLookup(lookupNotFinished(fixture.paymentNumber(), UNIT_PRICE + 1_000));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
		assertThat(gateway.approvedPaymentNumbers()).isEmpty();
	}

	@DisplayName("이유 없는 거절 뒤 다시 확인한 결제 번호가 다르고 승인되지 않았으면 실패이고 거절 사유는 오지 않으며 새 결제 시작은 새 결제 번호를 받는다")
	@Test
	void approve_whenDeclinedWithoutReasonAndLookupNumberDiffers_failsWithoutReason() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, true, null));
		gateway.answerLookup(lookupNotFinished("PAY-someone-else", UNIT_PRICE));

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(result.failureReason()).isNull();
		assertThat(gateway.approvedPaymentNumbers()).isEmpty();
		assertThat(start(fixture.member(), fixture.order()).paymentNumber()).isNotEqualTo(fixture.paymentNumber());
	}

	@DisplayName("이유 없는 거절 뒤 다시 확인한 번호와 금액이 같고 승인되지 않았으면 확인 중이다")
	@Test
	void approve_whenDeclinedWithoutReasonAndLookupMatches_staysPending() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, true, null));
		gateway.answerLookup(lookupNotFinished(fixture.paymentNumber(), UNIT_PRICE));

		assertThat(approve(fixture, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(reload(fixture).isRejectedWithoutReason()).isTrue();
	}

	@DisplayName("이유 없는 거절 뒤 다시 확인하지 못해도 확인 중이다")
	@Test
	void approve_whenDeclinedWithoutReasonAndLookupUnanswered_staysPending() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, true, null));

		assertThat(approve(fixture, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.PENDING);
	}

	@DisplayName("이미 결제한 자기 다른 주문의 결제 키를 실으면 이 시도는 실패이고 그 원래 시도는 완료 그대로이며 돌려줄 금액이 생기지 않는다")
	@Test
	void approve_whenCarryingOwnPaidAttemptsKey_failsAndKeepsOriginal() {
		Fixture paid = readyAttempt();
		String paidKey = key();
		approve(paid, paidKey, UNIT_PRICE);
		Order secondOrder = saveOrder(paid.member());
		Fixture fixture = new Fixture(paid.member(), secondOrder, start(paid.member(), secondOrder));
		gateway.answerApproval(undetermined(true, true, null));
		gateway.answerLookup(lookupApproved(paid.paymentNumber(), paidKey, UNIT_PRICE, PgMethod.CARD, false));

		PaymentView result = approve(fixture, paidKey, UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(get(paid).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(refundsOf(reload(paid))).isEmpty();
	}

	@DisplayName("결제사 승인이 금액 0이면 승인으로 확정하지 않고 확인 중으로 둔다")
	@Test
	void approve_whenApprovalAmountIsZero_staysPending() {
		Fixture fixture = readyAttempt();
		String key = key();
		gateway.answerApproval(undetermined(true, false, null));
		gateway.answerLookup(lookupApproved(fixture.paymentNumber(), key, 0, PgMethod.CARD, false));

		assertThat(approve(fixture, key, UNIT_PRICE).status()).isEqualTo(VisibleState.Status.PENDING);

		Fixture approvedZero = readyAttempt();
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), 0, PgMethod.CARD));
		assertThat(approve(approvedZero, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(refundPersistence.findAll()).isEmpty();
	}

	@DisplayName("결제사가 승인했어도 그 답을 반영하기 전의 결제 상태 조회는 완료가 아니라 확인 중이다")
	@Test
	void get_whileApprovalAnswerNotReflected_returnsPending() throws Exception {
		Fixture fixture = readyAttempt();
		String key = key();
		gateway.holdApproval();
		ExecutorService requester = Executors.newSingleThreadExecutor();
		Future<PaymentView> approving = requester.submit(() -> approve(fixture, key, UNIT_PRICE));
		assertThat(gateway.awaitApprovalHeld()).isTrue();

		PaymentView whileHeld = get(fixture);
		gateway.releaseApproval();
		PaymentView result = approving.get(WAIT_SECONDS, TimeUnit.SECONDS);
		requester.shutdown();

		assertThat(whileHeld.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
	}

	// ── 이미 처리된 시도 ─────────────────────────────────────────

	@DisplayName("완료된 시도에 승인 요청이 다시 오면 결제사를 부르지 않고 완료를 돌려준다")
	@Test
	void approve_whenAttemptSucceeded_returnsSucceededWithoutCall() {
		Fixture fixture = readyAttempt();
		approve(fixture, key(), UNIT_PRICE);

		assertThat(approve(fixture, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(gateway.approveCalls()).isEqualTo(1);
	}

	@DisplayName("확인 중인 시도에 승인 요청이 다시 오면 거부가 아닌 확인 중을 돌려준다")
	@Test
	void approve_whenAttemptPending_returnsPending() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(false, false, null));
		approve(fixture, key(), UNIT_PRICE);

		assertThat(approve(fixture, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(gateway.approveCalls()).isEqualTo(1);
	}

	@DisplayName("실패한 시도에 승인 요청이 다시 오면 같은 실패를 돌려주고 결제사에서 승인되지 않았다")
	@Test
	void approve_whenAttemptFailed_returnsSameFailure() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(declined("한도 초과"));
		approve(fixture, key(), UNIT_PRICE);

		PaymentView again = approve(fixture, key(), UNIT_PRICE);

		assertThat(again.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(again.failureReason()).isEqualTo("한도 초과");
		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(gateway.approvedPaymentNumbers()).isEmpty();
	}

	@DisplayName("받아들이지 않음인 시도에 승인 요청이 다시 오면 받아들이지 않음과 같은 돌려줄 금액을 돌려준다")
	@Test
	void approve_whenAttemptRejected_returnsSameRefundAmount() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.OTHER));
		approve(fixture, key(), UNIT_PRICE);

		PaymentView again = approve(fixture, key(), UNIT_PRICE);

		assertThat(again.status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(again.refundAmount()).isEqualTo(UNIT_PRICE);
		assertThat(refundsOf(reload(fixture))).hasSize(1);
	}

	// ── 결제할 수 없는 주문·끝난 시도 ─────────────────────────────

	@DisplayName("결제할 수 없는 주문의 결제 대기로 승인을 요청하면 금액을 바꿔도 다시 주문해야 한다는 거부이고, 다시 보내도 같으며 결제사를 부르지 않는다")
	@Test
	void approve_whenOrderUnpayableAndAttemptReady_rejectsWithNotPayable() {
		Fixture fixture = readyAttempt();
		orderPersistence.moveCreatedAt(fixture.order().getId(), LocalDateTime.now().minusHours(2));

		assertRejected(() -> approve(fixture, key(), UNIT_PRICE - 1), PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertRejected(() -> approve(fixture, key(), UNIT_PRICE), PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.EXPIRED);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("결제할 수 없는 주문의 중단된 시도로 승인을 요청하면 다시 주문해야 한다는 거부이고 다시 보내도 같다")
	@Test
	void approve_whenOrderUnpayableAndAttemptExpired_rejectsWithNotPayable() {
		Fixture fixture = readyAttempt();
		start(fixture.member(), fixture.order());
		orderPersistence.moveCreatedAt(fixture.order().getId(), LocalDateTime.now().minusHours(2));

		assertRejected(() -> approve(fixture, key(), UNIT_PRICE), PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertRejected(() -> approve(fixture, key(), UNIT_PRICE), PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("새 결제 시작으로 중단된 시도로 승인을 요청하면 주문이 결제 완료여도 끝난 결제라는 거부이고 다시 보내도 같다")
	@Test
	void approve_whenAttemptSupersededAndOrderPaid_rejectsWithAttemptClosed() {
		Fixture superseded = readyAttempt();
		Fixture current = superseded.withAttempt(start(superseded.member(), superseded.order()));
		approve(current, key(), UNIT_PRICE);

		assertRejected(() -> approve(superseded, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertRejected(() -> approve(superseded, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertThat(gateway.approveCalls()).isEqualTo(1);
		assertThat(gateway.approvedPaymentNumbers()).doesNotContain(superseded.paymentNumber());
	}

	@DisplayName("중단된 시도의 주문에 확인 중인 다른 시도가 있으면 만료 시점이 지나도 끝난 결제라는 거부다")
	@Test
	void approve_whenAttemptSupersededAndOtherPendingPastDeadline_rejectsWithAttemptClosed() {
		Fixture superseded = readyAttempt();
		Fixture pending = superseded.withAttempt(start(superseded.member(), superseded.order()));
		gateway.answerApproval(undetermined(false, false, null));
		approve(pending, key(), UNIT_PRICE);
		orderPersistence.moveCreatedAt(superseded.order().getId(), LocalDateTime.now().minusHours(2));

		assertRejected(() -> approve(superseded, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertThat(gateway.approveCalls()).isEqualTo(1);
	}

	// ── 결제 대기를 떠나는 쓰기의 만료 ────────────────────────────

	@DisplayName("결제창 금액이 달라 실패로 끝내는 쓰기는 만료 시점과 같은 시각이면 다시 주문해야 한다는 거부이고 결제 대기 그대로이며, 1ms 전이면 실패로 끝낸다")
	@Test
	void failBeforeCall_aroundDeadline_rejectsFromDeadline() {
		Fixture fixture = readyAttempt();
		Long id = reload(fixture).getId();
		LocalDateTime deadline = deadlineOf(fixture);

		assertRejected(() -> paymentService.failBeforeCall(id, UNIT_PRICE - 1, UNIT_PRICE, deadline),
			PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.READY);

		assertThat(paymentService.failBeforeCall(id, UNIT_PRICE - 1, UNIT_PRICE, deadline.minusNanos(1_000_000))).isTrue();
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.WINDOW_AMOUNT_MISMATCH);
	}

	@DisplayName("확인 중으로 바꾸는 쓰기는 만료 시점과 같은 시각이면 다시 주문해야 한다는 거부이고 결제 대기 그대로이며, 1ms 전이면 확인 중으로 바꾼다")
	@Test
	void markInProgress_aroundDeadline_rejectsFromDeadline() {
		Fixture fixture = readyAttempt();
		Long id = reload(fixture).getId();
		LocalDateTime deadline = deadlineOf(fixture);

		assertRejected(() -> paymentService.markInProgress(id, key(), deadline), PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.READY);

		paymentService.markInProgress(id, key(), deadline.minusNanos(1_000_000));
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
	}

	@DisplayName("이미 확인 중인 시도는 만료 시점 뒤 시각이어도 두 쓰기 모두 다시 주문하라는 거부가 아니라 전이 거부다")
	@Test
	void leavingReadyWrites_whenAttemptAlreadyPendingPastDeadline_rejectTransition() {
		Fixture fixture = readyAttempt();
		Long id = reload(fixture).getId();
		paymentService.markInProgress(id, key(), LocalDateTime.now());
		LocalDateTime afterDeadline = deadlineOf(fixture).plusSeconds(1);

		assertRejected(() -> paymentService.failBeforeCall(id, UNIT_PRICE, UNIT_PRICE, afterDeadline),
			PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED);
		assertRejected(() -> paymentService.failBeforeCall(id, UNIT_PRICE - 1, UNIT_PRICE, afterDeadline),
			PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED);
		assertRejected(() -> paymentService.markInProgress(id, key(), afterDeadline),
			PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
	}

	@DisplayName("만료 전에 판정을 통과한 승인 요청이 결제창 금액이 달라 실패로 끝내려는 때 만료 시점이 지났으면 결제사를 부르지 않고 다시 주문해야 한다는 거부이고, 조회는 중단이다")
	@Test
	void approve_whenDeadlinePassesBeforeFailBeforeCall_rejectsWithNotPayable() {
		Fixture fixture = readyAttempt();
		// 결제 상태 조회는 시계 대역이 아니라 실제 시각으로 보므로, 만료 시점이 실제로 지난 주문으로 만든다.
		orderPersistence.moveCreatedAt(fixture.order().getId(), LocalDateTime.now().minusHours(2));
		LocalDateTime deadline = deadlineOf(fixture);
		expireClockAfterReads(1, deadline);

		assertRejected(() -> approve(fixture, key(), UNIT_PRICE - 1), PaymentErrorCode.ORDER_NOT_PAYABLE);

		then(paymentService).should().failBeforeCall(anyLong(), anyLong(), anyLong(), eq(deadline.plusSeconds(1)));
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.EXPIRED);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("만료 전에 판정을 통과한 승인 요청이 확인 중으로 바꾸려는 때 만료 시점이 지났으면 결제사를 부르지 않고 다시 주문해야 한다는 거부이고, 조회는 중단이다")
	@Test
	void approve_whenDeadlinePassesBeforeMarkInProgress_rejectsWithNotPayable() {
		Fixture fixture = readyAttempt();
		// 결제 상태 조회는 시계 대역이 아니라 실제 시각으로 보므로, 만료 시점이 실제로 지난 주문으로 만든다.
		orderPersistence.moveCreatedAt(fixture.order().getId(), LocalDateTime.now().minusHours(2));
		LocalDateTime deadline = deadlineOf(fixture);
		expireClockAfterReads(2, deadline);

		assertRejected(() -> approve(fixture, key(), UNIT_PRICE), PaymentErrorCode.ORDER_NOT_PAYABLE);

		then(paymentService).should().markInProgress(anyLong(), anyString(), eq(deadline.plusSeconds(1)));
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.EXPIRED);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(circuit.outstanding()).isZero();
	}

	// ── 찾을 수 없음 ─────────────────────────────────────────────

	@DisplayName("남의 결제 번호, 없는 결제 번호, 형식이 다른 결제 번호는 모두 결제를 찾을 수 없다는 같은 답이고 남의 시도는 그대로다")
	@Test
	void approve_whenNumberNotOwned_rejectsWithNotFoundAndLeavesAttempt() {
		Fixture owner = readyAttempt();
		Fixture pendingOwner = readyAttempt();
		gateway.answerApproval(undetermined(false, false, null));
		approve(pendingOwner, key(), UNIT_PRICE);
		int callsBefore = gateway.approveCalls();
		Member stranger = saveMember();

		assertRejected(() -> approvePaymentUseCase.approve(
			stranger.getId(), owner.paymentNumber(), key(), UNIT_PRICE - 1), PaymentErrorCode.PAYMENT_NOT_FOUND);
		assertRejected(() -> approvePaymentUseCase.approve(
			stranger.getId(), pendingOwner.paymentNumber(), key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_NOT_FOUND);
		assertRejected(() -> approvePaymentUseCase.approve(
			stranger.getId(), "PAY-NOT-EXISTING", key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_NOT_FOUND);
		assertRejected(() -> approvePaymentUseCase.approve(
			owner.member().getId(), "bad!", key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_NOT_FOUND);

		assertThat(get(owner).status()).isEqualTo(VisibleState.Status.READY);
		assertThat(get(pendingOwner).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(gateway.approveCalls()).isEqualTo(callsBefore);
	}

	@DisplayName("남의 결제 번호가 완료·실패·받아들이지 않음·중단이어도 결제창 금액과 상관없이 결제를 찾을 수 없다는 같은 답이고 그 시도는 그대로다")
	@Test
	void approve_whenFinishedAttemptNotOwned_rejectsWithNotFoundAndLeavesAttempt() {
		Fixture succeeded = readyAttempt();
		approve(succeeded, key(), UNIT_PRICE);
		Fixture failed = readyAttempt();
		gateway.answerApproval(declined("한도 초과"));
		approve(failed, key(), UNIT_PRICE);
		Fixture rejected = readyAttempt();
		gateway.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.OTHER));
		approve(rejected, key(), UNIT_PRICE);
		Fixture superseded = readyAttempt();
		start(superseded.member(), superseded.order());
		int callsBefore = gateway.approveCalls();
		Member stranger = saveMember();

		for (Fixture target : List.of(succeeded, failed, rejected, superseded)) {
			for (int amount : List.of(UNIT_PRICE, UNIT_PRICE - 1)) {
				assertRejected(() -> approvePaymentUseCase.approve(
					stranger.getId(), target.paymentNumber(), key(), amount), PaymentErrorCode.PAYMENT_NOT_FOUND);
			}
		}

		assertThat(get(succeeded).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(get(failed).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(get(rejected).status()).isEqualTo(VisibleState.Status.REJECTED);
		assertThat(get(superseded).status()).isEqualTo(VisibleState.Status.EXPIRED);
		assertThat(gateway.approveCalls()).isEqualTo(callsBefore);
	}

	// ── 결제사 장애 ──────────────────────────────────────────────

	@DisplayName("서킷이 열려 있으면 결제사 장애라는 거부이고 시도는 결제 대기 그대로이며 결제사를 부르지 않는다")
	@Test
	void approve_whenCircuitOpen_rejectsWithUnavailableAndKeepsReady() {
		Fixture fixture = readyAttempt();
		circuit.open();

		assertRejected(() -> approve(fixture, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_PG_UNAVAILABLE);

		Payment kept = reload(fixture);
		assertThat(kept.getStatus()).isEqualTo(PaymentStatus.READY);
		assertThat(kept.getApprovalRequestedAt()).isNull();
		assertThat(kept.getPgPaymentKey()).isNull();
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.READY);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(pgCallLogPersistence.findAll()).isEmpty();
	}

	@DisplayName("결제사 장애라는 거부 뒤 장애가 끝나고 다시 보내면 처음 온 승인 요청과 같이 처리된다")
	@Test
	void approve_whenResentAfterCircuitCloses_isHandledAsFirstRequest() {
		Fixture fixture = readyAttempt();
		circuit.open();
		assertRejected(() -> approve(fixture, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_PG_UNAVAILABLE);
		circuit.close();

		assertThat(approve(fixture, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
	}

	@DisplayName("결제사 장애라는 거부 뒤 주문이 결제할 수 없게 됐으면 다시 주문해야 한다는 거부, 새 결제 시작이 있었으면 끝난 결제라는 거부다")
	@Test
	void approve_whenResentAfterStateChanged_followsNewState() {
		Fixture expiring = readyAttempt();
		Fixture superseded = readyAttempt();
		circuit.open();
		assertRejected(() -> approve(expiring, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_PG_UNAVAILABLE);
		assertRejected(() -> approve(superseded, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_PG_UNAVAILABLE);
		circuit.close();
		orderPersistence.moveCreatedAt(expiring.order().getId(), LocalDateTime.now().minusHours(2));
		start(superseded.member(), superseded.order());

		assertRejected(() -> approve(expiring, key(), UNIT_PRICE), PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertRejected(() -> approve(superseded, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("결제사 장애 중에도 이미 처리된 시도는 지금 상태를, 결제할 수 없으면 다시 주문 거부를, 중단이면 끝난 결제 거부를, 금액이 다르면 실패를 받는다")
	@Test
	void approve_whenCircuitOpen_stillAnswersRequestsThatNeedNoCall() {
		Fixture succeeded = readyAttempt();
		approve(succeeded, key(), UNIT_PRICE);
		Fixture unpayable = readyAttempt();
		orderPersistence.moveCreatedAt(unpayable.order().getId(), LocalDateTime.now().minusHours(2));
		Fixture superseded = readyAttempt();
		start(superseded.member(), superseded.order());
		Fixture mismatched = readyAttempt();
		circuit.open();

		assertThat(approve(succeeded, key(), UNIT_PRICE).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertRejected(() -> approve(unpayable, key(), UNIT_PRICE), PaymentErrorCode.ORDER_NOT_PAYABLE);
		assertRejected(() -> approve(superseded, key(), UNIT_PRICE), PaymentErrorCode.PAYMENT_ATTEMPT_CLOSED);
		assertThat(approve(mismatched, key(), UNIT_PRICE - 1).status()).isEqualTo(VisibleState.Status.FAILED);
	}

	@DisplayName("서킷이 승인은 허락했지만 그 자리의 다시 확인을 막으면 조회하지 않고 확인 중으로 둔다")
	@Test
	void approve_whenCircuitOpensBeforeInRequestLookup_leavesPendingWithoutLookup() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval((payment, amount) -> {
			circuit.open();
			return undetermined(true, false, null);
		});

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(gateway.lookupCalls()).isZero();
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("허락을 받고 승인 호출 직전 전이에 실패해 부르지 않고 끝나도 남은 허락이 없다")
	@Test
	void approve_whenMarkInProgressFails_returnsPermit() {
		Fixture fixture = readyAttempt();
		willThrow(new DataAccessResourceFailureException("커밋 실패"))
			.given(paymentService).markInProgress(anyLong(), anyString(), any());

		assertThatThrownBy(() -> approve(fixture, key(), UNIT_PRICE))
			.isInstanceOf(DataAccessResourceFailureException.class);

		assertThat(circuit.granted()).isEqualTo(1);
		assertThat(circuit.outstanding()).isZero();
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("승인 호출 기록을 남기지 못하면 부르지 않고 허락을 돌려주며 시도는 확인 중으로 남아 대사가 끝낸다")
	@Test
	void approve_whenCallLogFails_doesNotCallAndReturnsPermit() {
		Fixture fixture = readyAttempt();
		String key = key();
		willThrow(new DataAccessResourceFailureException("기록 실패"))
			.given(pgCallLogService).startApproveCall(anyLong(), anyString(), any());

		PaymentView result = approve(fixture, key, UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(gateway.approveCalls()).isZero();
		assertThat(circuit.outstanding()).isZero();
	}

	// ── 결제사를 부른 뒤의 반영 실패 ──────────────────────────────

	@DisplayName("승인 확정이 경합에 세 번 지면 확인 중으로 두고 지금 상태로 답한다")
	@Test
	void approve_whenConfirmLosesThreeTimes_leavesPendingAndAnswers200() {
		Fixture fixture = readyAttempt();
		willAnswer(invocation -> {
			Payment saving = invocation.getArgument(0);
			if (saving.getStatus() == PaymentStatus.SUCCEEDED) {
				throw new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED);
			}
			return invocation.callRealMethod();
		}).given(paymentRepository).saveChecked(any());

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		then(paymentApprovalService).should(times(3)).complete(any(), any(), any());
	}

	@DisplayName("승인 확정이 주문 행의 락 대기 시간을 넘기면 다시 하지 않고 확인 중으로 둔 채 지금 상태로 답한다")
	@Test
	void approve_whenConfirmTimesOutOnOrderLock_doesNotRetryAndLeavesPending() throws Exception {
		Fixture fixture = readyAttempt();
		Thread requester = Thread.currentThread();
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService holder = Executors.newSingleThreadExecutor();
		AtomicReference<Future<?>> holding = new AtomicReference<>();
		AtomicInteger requesterLocks = new AtomicInteger();
		// 요청 스레드가 주문 행을 처음 잠그는 것은 승인 직전 쓰기다. 그 쓰기가 커밋된 뒤 승인 확정이 잠그기 직전에
		// 다른 트랜잭션이 그 행을 먼저 쥐게 한다.
		willAnswer(invocation -> {
			if (Thread.currentThread() != requester || requesterLocks.incrementAndGet() == 1) {
				return invocation.callRealMethod();
			}
			holding.set(holder.submit(() -> transactionTemplate.executeWithoutResult(status -> {
				jdbcTemplate.queryForList("SELECT id FROM tbl_order WHERE id = ? FOR UPDATE", fixture.order().getId());
				locked.countDown();
				awaitQuietly(release);
			})));
			assertThat(locked.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
			Integer previous = jdbcTemplate.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
			jdbcTemplate.execute("SET SESSION innodb_lock_wait_timeout = 1");
			try {
				return invocation.callRealMethod();
			} finally {
				jdbcTemplate.execute("SET SESSION innodb_lock_wait_timeout = " + previous);
			}
		}).given(orderRepository).findByIdForUpdate(any());

		PaymentView result;
		try {
			result = approve(fixture, key(), UNIT_PRICE);
		} finally {
			release.countDown();
			if (holding.get() != null) {
				holding.get().get(WAIT_SECONDS, TimeUnit.SECONDS);
			}
			holder.shutdown();
		}

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		then(paymentApprovalService).should(times(1)).complete(any(), any(), any());
	}

	@DisplayName("다시 확인한 답의 반영이 경합에 세 번 지면 확인 중으로 두고 지금 상태로 답한다")
	@Test
	void approve_whenLookupReflectionLosesThreeTimes_leavesPending() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, false, null));
		gateway.answerLookup(lookupNotApprovable(fixture.paymentNumber(), UNIT_PRICE, "만료"));
		willThrow(new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED))
			.given(paymentService).failByLookup(anyLong(), any(), any(), any());

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		then(paymentService).should(times(3)).failByLookup(anyLong(), any(), any(), any());
	}

	@DisplayName("승인 답을 붙잡아 둔 사이 다른 요청이 그 시도를 완료로 바꾸고 답이 읽기 시간 초과면 완료 그대로 답한다")
	@Test
	void approve_whenAttemptCompletedWhileAnswerHeld_keepsSucceeded() throws Exception {
		Fixture fixture = readyAttempt();
		String key = key();
		gateway.answerApproval(undetermined(false, false, null));
		gateway.holdApproval();
		ExecutorService requester = Executors.newSingleThreadExecutor();
		Future<PaymentView> pending = requester.submit(() -> approve(fixture, key, UNIT_PRICE));
		assertThat(gateway.awaitApprovalHeld()).isTrue();

		Payment calling = reload(fixture);
		paymentApprovalService.complete(calling.getId(), calling.getOrderId(), approvalOf(calling, UNIT_PRICE, "tx-1"));
		gateway.releaseApproval();
		PaymentView result = pending.get(WAIT_SECONDS, TimeUnit.SECONDS);
		requester.shutdown();

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
	}

	@DisplayName("결과 불명 표시를 커밋하지 못해도 그 자리에서 다시 확인해 그 답의 거절 사유로 끝낸다")
	@Test
	void approve_whenMarkUnknownFails_resolvesByLookupWithLookupReason() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, false, "처음 답의 문구"));
		gateway.answerLookup(lookupNotApprovable(fixture.paymentNumber(), UNIT_PRICE, "다시 확인한 답의 문구"));
		willThrow(new DataAccessResourceFailureException("커밋 실패"))
			.given(paymentService).markUnknown(anyLong(), anyBoolean(), any());

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(result.failureReason()).isEqualTo("다시 확인한 답의 문구");
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
	}

	@DisplayName("결과 불명 표시를 커밋하지 못하고 다시 확인한 답에 문구가 없으면 거절 사유 없이 실패로 끝낸다")
	@Test
	void approve_whenMarkUnknownFailsAndLookupHasNoMessage_failsWithoutReason() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, false, "처음 답의 문구"));
		gateway.answerLookup(lookupNotApprovable(fixture.paymentNumber(), UNIT_PRICE, null));
		willThrow(new DataAccessResourceFailureException("커밋 실패"))
			.given(paymentService).markUnknown(anyLong(), anyBoolean(), any());

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(result.failureReason()).isNull();
	}

	@DisplayName("결과 불명 표시를 커밋하지 못하고 다시 확인에도 답이 없으면 결제사를 부르기 직전 상태로 남는다")
	@Test
	void approve_whenMarkUnknownFailsAndLookupUnanswered_staysInProgress() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(undetermined(true, false, "처음 답의 문구"));
		willThrow(new DataAccessResourceFailureException("커밋 실패"))
			.given(paymentService).markUnknown(anyLong(), anyBoolean(), any());

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		Payment kept = reload(fixture);
		assertThat(kept.getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		assertThat(kept.getFailureReason()).isNull();
	}

	@DisplayName("승인 거절의 반영이 경합에 세 번 지면 확인 중으로 둔다")
	@Test
	void approve_whenDeclineLosesThreeTimes_leavesPending() {
		Fixture fixture = readyAttempt();
		gateway.answerApproval(declined("거절"));
		willThrow(new PaymentException(PaymentErrorCode.PAYMENT_CONCURRENTLY_MODIFIED))
			.given(paymentService).decline(anyLong(), any());

		PaymentView result = approve(fixture, key(), UNIT_PRICE);

		assertThat(result.status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
		then(paymentService).should(times(3)).decline(anyLong(), any());
	}

	@DisplayName("승인 답을 받은 뒤 호출 기록 결과를 쓰지 못해도 판정과 응답은 그대로이고 ERROR 로그가 남는다")
	@Test
	void approve_whenCallResultRecordFails_keepsDecisionAndLogsError() {
		Fixture fixture = readyAttempt();
		willThrow(new DataAccessResourceFailureException("기록 실패"))
			.given(pgCallLogService).recordResult(any(), any(), any());
		Logger logger = (Logger)LoggerFactory.getLogger(SendApprovalUseCase.class);
		ListAppender<ILoggingEvent> logs = new ListAppender<>();
		logs.start();
		logger.addAppender(logs);

		PaymentView result;
		try {
			result = approve(fixture, key(), UNIT_PRICE);
		} finally {
			logger.detachAppender(logs);
		}

		assertThat(result.status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(orderPersistence.getOrderStatusById(fixture.order().getId())).isEqualTo(OrderStatus.PAID);
		assertThat(logs.list).anySatisfy(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.ERROR);
			assertThat(event.getFormattedMessage()).contains("승인 호출 결과를 기록하지 못했다");
		});
	}

	@DisplayName("마지막 다시 읽기가 실패하면 서버 오류로 끝나지만 시도는 확인 중으로 남아 대사가 결제 키로 확정한다")
	@Test
	void approve_whenFinalReadFails_throwsAndReconcileSettles() {
		Fixture fixture = readyAttempt();
		String key = key();
		gateway.answerApproval(undetermined(false, false, null));
		AtomicBoolean firstRead = new AtomicBoolean(true);
		willAnswer(invocation -> {
			if (firstRead.getAndSet(false)) {
				return invocation.callRealMethod();
			}
			throw new DataAccessResourceFailureException("읽기 실패");
		}).given(paymentRepository).findByPaymentNumberAndMemberId(any(), any());

		// 이 예외는 공통 처리가 서버 오류로 답한다.
		assertThatThrownBy(() -> approve(fixture, key, UNIT_PRICE))
			.isInstanceOf(DataAccessResourceFailureException.class);
		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);

		gateway.answerLookup(lookupApproved(fixture.paymentNumber(), key, UNIT_PRICE, PgMethod.CARD, false));
		reconcilePaymentUseCase.reconcile();

		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private PaymentView approve(Fixture fixture, String pgPaymentKey, int amount) {
		return approvePaymentUseCase.approve(fixture.member().getId(), fixture.paymentNumber(), pgPaymentKey, amount);
	}

	private PaymentView get(Fixture fixture) {
		return getPaymentUseCase.get(fixture.member().getId(), fixture.paymentNumber());
	}

	private Payment reload(Fixture fixture) {
		return paymentPersistence.findByPaymentNumber(fixture.paymentNumber()).orElseThrow();
	}

	private LocalDateTime deadlineOf(Fixture fixture) {
		return orderPaymentDeadline.expiresAt(orderRepository.findById(fixture.order().getId()).orElseThrow().getCreatedAt());
	}

	/**
	 * 시계가 처음 {@code reads}번은 만료 시점 1분 전을, 그 뒤로는 만료 시점 1초 뒤를 돌려준다. 승인 요청은 판정,
	 * 결제창 금액이 달라 실패로 끝내는 쓰기, 확인 중으로 바꾸는 쓰기 순으로 시계를 읽는다.
	 */
	private void expireClockAfterReads(int reads, LocalDateTime deadline) {
		AtomicInteger readCount = new AtomicInteger();
		willAnswer(invocation -> {
			LocalDateTime now = readCount.incrementAndGet() <= reads ? deadline.minusMinutes(1) : deadline.plusSeconds(1);
			return now.atZone(ZoneId.systemDefault()).toInstant();
		}).given(clock).instant();
	}

	private List<Refund> refundsOf(Payment payment) {
		return refundPersistence.findAll().stream()
			.filter(refund -> refund.getPaymentId().equals(payment.getId()))
			.toList();
	}

	private void assertRejected(ThrowingCallable call, PaymentErrorCode expected) {
		assertThatThrownBy(call).isInstanceOfSatisfying(PaymentException.class,
			ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));
	}

	private static String key() {
		return "pg-key-" + (++uniqueSuffix);
	}

	private Fixture readyAttempt() {
		Member member = saveMember();
		Order order = saveOrder(member);
		return new Fixture(member, order, start(member, order));
	}

	private PaymentView start(Member member, Order order) {
		return startPaymentUseCase.start(new StartPaymentCommand(
			member.getId(), order.getId(), PaymentPg.TOSSPAYMENTS, "idem-" + (++uniqueSuffix)));
	}

	private Member saveMember() {
		return memberPersistence.save(
			Member.createUser(MemberEmail.from("approve-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("approve-user")));
	}

	private Order saveOrder(Member member) {
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		return orderPersistence.saveAndFlush(order);
	}

	private MemberFlowOutcome approveRevealingUnknownNumber(Fixture fixture) {
		gateway.answerApproval(approved("PAY-nobody-" + (++uniqueSuffix), key(), UNIT_PRICE, PgMethod.CARD));
		PaymentView view = approve(fixture, key(), UNIT_PRICE);
		return MemberFlowOutcome.of(view, reload(fixture), null);
	}

	private MemberFlowOutcome approveRevealingOthersCanceledApproval(Fixture fixture, Fixture other) {
		String otherKey = key();
		paymentService.markInProgress(reload(other).getId(), otherKey, LocalDateTime.now());
		gateway.answerApproval(undetermined(true, false, null));
		gateway.answerLookup(lookupApproved(other.paymentNumber(), otherKey, UNIT_PRICE, PgMethod.CARD, true));
		PaymentView view = approve(fixture, key(), UNIT_PRICE);
		return MemberFlowOutcome.of(view, reload(fixture), get(other).status());
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	/** 시도마다 다른 결제 번호를 빼고, 회원 응답과 시도 상태만 비교한다 */
	private record MemberFlowOutcome(
		PaymentView view,
		PaymentStatus status,
		PaymentCloseCode closeCode,
		VisibleState.Status otherStatus
	) {

		private static MemberFlowOutcome of(PaymentView view, Payment attempt, VisibleState.Status otherStatus) {
			PaymentView withoutNumber = new PaymentView(
				null, view.status(), view.failureReason(), view.refundAmount(), view.amount());
			return new MemberFlowOutcome(withoutNumber, attempt.getStatus(), attempt.getCloseCode(), otherStatus);
		}
	}

	private record Fixture(Member member, Order order, PaymentView attempt) {

		private String paymentNumber() {
			return attempt.paymentNumber();
		}

		/** 같은 주문의 다른 시도 */
		private Fixture withAttempt(PaymentView other) {
			return new Fixture(member, order, other);
		}
	}
}
