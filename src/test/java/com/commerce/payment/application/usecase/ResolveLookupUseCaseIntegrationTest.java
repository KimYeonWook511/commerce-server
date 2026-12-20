package com.commerce.payment.application.usecase;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.order.domain.OrderFixture.line;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupAwaitingApproval;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupNotApprovable;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupNotFinished;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicReference;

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

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.dto.PaymentView;
import com.commerce.payment.application.dto.StartPaymentCommand;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.service.PaymentApprovalService;
import com.commerce.payment.application.service.PaymentService;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PaymentStatus;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgLookupAnswer;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.VisibleState;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;

/**
 * 확인 중인 시도를 결제 키로 다시 확인해 정하는 흐름을 실제 DB 위에서 돌린다. 대사와 승인 요청 안의 다시
 * 확인이 이 한 자리를 쓰므로, 답마다의 결과와 그런 결제 없음의 10분 경계를 여기서 본다. 시각은 시계를 붙잡아
 * 정확히 만든다.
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
	RefundPersistenceTestSupport.class
})
class ResolveLookupUseCaseIntegrationTest {

	private static final int UNIT_PRICE = 5_000;
	private static final LocalDateTime REQUESTED_AT =
		LocalDateTime.now().minusDays(1).truncatedTo(ChronoUnit.SECONDS);

	@Autowired
	private ResolveLookupUseCase resolveLookupUseCase;

	@Autowired
	private ReconcilePaymentUseCase reconcilePaymentUseCase;

	@Autowired
	private StartPaymentUseCase startPaymentUseCase;

	@Autowired
	private GetPaymentUseCase getPaymentUseCase;

	@Autowired
	private PaymentService paymentService;

	@Autowired
	private PaymentApprovalService paymentApprovalService;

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
	private FakePgCallGuard circuit;
	private final AtomicReference<LocalDateTime> now = new AtomicReference<>();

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
		now.set(null);
		willAnswer(invocation -> {
			LocalDateTime fixed = now.get();
			return fixed == null ? Instant.now() : fixed.atZone(ZoneId.systemDefault()).toInstant();
		}).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			refundPersistence, paymentPersistence, memberPersistence, productPersistence, orderPersistence
		);
	}

	// ── 대사 ─────────────────────────────────────────────────────

	@DisplayName("대사가 승인 응답이 끊긴 결제와 승인 호출 직전에 서버가 멈춘 결제를 결제 키로 다시 확인해 확정한다")
	@Test
	void reconcile_settlesUnknownAndStalledInProgressAttempts() {
		Fixture cut = unknownAttempt(false, null, LocalDateTime.now().minusMinutes(5));
		Fixture stalled = inProgressAttempt(LocalDateTime.now().minusMinutes(5));
		gateway.answerLookup(key -> key.equals(cut.key())
			? lookupApproved(cut.paymentNumber(), cut.key(), UNIT_PRICE, PgMethod.CARD, false)
			: lookupNotApprovable(stalled.paymentNumber(), UNIT_PRICE, "만료"));

		reconcilePaymentUseCase.reconcile();

		assertThat(get(cut).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(get(stalled).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(gateway.lookupSources()).containsOnly(PgCallSource.BATCH);
		assertThat(gateway.approveCalls()).isZero();
	}

	@DisplayName("서킷이 열려 있어도 대사는 서킷을 거치지 않고 조회한다")
	@Test
	void reconcile_whenCircuitOpen_stillLooksUp() {
		Fixture fixture = unknownAttempt(false, null, LocalDateTime.now().minusMinutes(5));
		gateway.answerLookup(lookupApproved(fixture.paymentNumber(), fixture.key(), UNIT_PRICE, PgMethod.CARD, false));
		circuit.open();

		reconcilePaymentUseCase.reconcile();

		assertThat(gateway.lookupCalls()).isEqualTo(1);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(circuit.granted()).isZero();
	}

	@DisplayName("요청 안의 다시 확인은 서킷이 열려 있으면 조회하지 않고 확인 중으로 둔다")
	@Test
	void resolve_whenMemberRequestAndCircuitOpen_skipsLookup() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		circuit.open();

		resolveLookupUseCase.resolve(fixture.paymentId(), fixture.key(), PgCallSource.MEMBER_REQUEST);

		assertThat(gateway.lookupCalls()).isZero();
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);
	}

	// ── 답에 따라 ────────────────────────────────────────────────

	@DisplayName("결제사가 다시 확인에 답하지 않으면 승인 요청 시각부터 1시간이 넘어도 확인 중이다")
	@Test
	void resolve_whenLookupNeverAnswered_staysPendingPastAnHour() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		now.set(REQUESTED_AT.plusHours(2));

		resolve(fixture);
		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);
		assertThat(gateway.lookupCalls()).isEqualTo(2);
	}

	@DisplayName("다시 확인이 아직 끝나지 않았다고 하면 확인 중이고, 그 뒤 더는 승인될 수 없다고 하면 실패이며 새 결제 시작은 새 결제 번호를 받는다")
	@Test
	void resolve_whenNotFinishedThenNotApprovable_failsLater() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		gateway.answerLookup(lookupNotFinished(fixture.paymentNumber(), UNIT_PRICE));
		resolve(fixture);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);

		gateway.answerLookup(lookupNotApprovable(fixture.paymentNumber(), UNIT_PRICE, "결제 시간이 만료되었습니다"));
		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.PG_DECLINED);
		assertThat(start(fixture).paymentNumber()).isNotEqualTo(fixture.paymentNumber());
	}

	@DisplayName("이유 없는 거절로 확인 중인 시도는 번호·금액이 같고 끝나지 않았다는 답에 확인 중이고, 더는 승인될 수 없다는 답에 실패한다")
	@Test
	void resolve_whenRejectedWithoutReason_followsLaterNotApprovable() {
		Fixture fixture = unknownAttempt(true, null, REQUESTED_AT);
		gateway.answerLookup(lookupNotFinished(fixture.paymentNumber(), UNIT_PRICE));
		resolve(fixture);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);

		gateway.answerLookup(lookupNotApprovable(fixture.paymentNumber(), UNIT_PRICE, null));
		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.FAILED);
	}

	@DisplayName("다시 확인이 승인 전이라고 하면 확인 중이다")
	@Test
	void resolve_whenAwaitingApproval_staysPending() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		gateway.answerLookup(lookupAwaitingApproval(fixture.paymentNumber(), UNIT_PRICE));

		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);
	}

	@DisplayName("이유 없는 거절로 확인 중인 시도는 승인 전이라는 답의 금액이 보낸 것과 다르면 결제 키가 어긋난 실패로 끝난다")
	@Test
	void resolve_whenRejectedWithoutReasonAndAwaitingApprovalAmountDiffers_fails() {
		Fixture fixture = unknownAttempt(true, null, REQUESTED_AT);
		gateway.answerLookup(lookupAwaitingApproval(fixture.paymentNumber(), UNIT_PRICE + 1_000));

		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.PAYMENT_KEY_MISMATCH);
	}

	@DisplayName("이유를 밝힌 판단할 수 없는 답 뒤 대사의 다시 확인이 더는 승인될 수 없다고 하면 실패와 그 문구가, 승인됐다고 하면 완료가 된다")
	@Test
	void reconcile_whenUndeterminedWithReason_followsLookupAnswer() {
		Fixture failing = unknownAttempt(false, "일시적인 오류가 발생했습니다", LocalDateTime.now().minusMinutes(5));
		Fixture approving = unknownAttempt(false, "일시적인 오류가 발생했습니다", LocalDateTime.now().minusMinutes(5));
		gateway.answerLookup(key -> key.equals(failing.key())
			? lookupNotApprovable(failing.paymentNumber(), UNIT_PRICE, null)
			: lookupApproved(approving.paymentNumber(), approving.key(), UNIT_PRICE, PgMethod.CARD, false));

		reconcilePaymentUseCase.reconcile();

		PaymentView failed = get(failing);
		assertThat(failed.status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(failed.failureReason()).isEqualTo("일시적인 오류가 발생했습니다");
		assertThat(get(approving).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
	}

	@DisplayName("510자 실패 문구도 잘리지 않고 거절 사유로 커밋된다")
	@Test
	void resolve_whenFailureMessageIs510Chars_storesItWhole() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		String message = "가".repeat(510);
		gateway.answerLookup(lookupNotApprovable(fixture.paymentNumber(), UNIT_PRICE, message));

		resolve(fixture);

		assertThat(reload(fixture).getFailureReason()).isEqualTo(message);
	}

	// ── 그런 결제 없음의 10분 경계 ────────────────────────────────

	@DisplayName("그런 결제가 없다는 답은 승인 요청 10분 전·정확히 10분에 보낸 다시 확인이면 확인 중이고, 10분이 지나 보낸 것이면 실패다")
	@Test
	void resolve_whenNotFound_failsOnlyAfterTenMinutes() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		gateway.answerLookup(PgLookupResult.notFound());

		now.set(REQUESTED_AT.plusMinutes(9));
		resolve(fixture);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);

		now.set(REQUESTED_AT.plusMinutes(10));
		resolve(fixture);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);

		now.set(REQUESTED_AT.plusMinutes(10).plusSeconds(1));
		resolve(fixture);
		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(reload(fixture).getCloseCode()).isEqualTo(PaymentCloseCode.PG_PAYMENT_NOT_FOUND);
		assertThat(start(fixture).paymentNumber()).isNotEqualTo(fixture.paymentNumber());
	}

	@DisplayName("10분 전에 보낸 다시 확인의 없다는 답을 10분이 지나 처리해도 확인 중이다")
	@Test
	void resolve_whenNotFoundSentBeforeButHandledAfterTenMinutes_staysPending() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		now.set(REQUESTED_AT.plusMinutes(9));
		gateway.answerLookup(key -> {
			now.set(REQUESTED_AT.plusMinutes(11));
			return PgLookupResult.notFound();
		});

		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.PENDING);
	}

	@DisplayName("응답이 끊긴 승인, 판단할 수 없는 답, 이유 없는 거절 모두 10분 뒤 없다는 답에 실패하고 처음 답의 문구가 거절 사유로 보인다")
	@Test
	void resolve_whenNotFoundAfterTenMinutes_failsForEveryCause() {
		Fixture cut = unknownAttempt(false, null, REQUESTED_AT);
		Fixture undetermined = unknownAttempt(false, "결제 정보를 찾을 수 없습니다", REQUESTED_AT);
		Fixture withoutReason = unknownAttempt(true, null, REQUESTED_AT);
		gateway.answerLookup(PgLookupResult.notFound());
		now.set(REQUESTED_AT.plusMinutes(11));

		resolve(cut);
		resolve(undetermined);
		resolve(withoutReason);

		assertThat(get(cut).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(get(cut).failureReason()).isNull();
		assertThat(get(undetermined).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(get(undetermined).failureReason()).isEqualTo("결제 정보를 찾을 수 없습니다");
		assertThat(get(withoutReason).status()).isEqualTo(VisibleState.Status.FAILED);
	}

	@DisplayName("없다는 답 뒤라도 실패 전에 다시 확인이 승인됐다고 하면 완료, 더는 승인될 수 없다고 하면 실패가 된다")
	@Test
	void resolve_whenNotFoundThenAnotherAnswer_followsLaterAnswer() {
		Fixture approving = unknownAttempt(false, null, REQUESTED_AT);
		Fixture failing = unknownAttempt(false, null, REQUESTED_AT);
		now.set(REQUESTED_AT.plusMinutes(5));
		gateway.answerLookup(PgLookupResult.notFound());
		resolve(approving);
		resolve(failing);

		gateway.answerLookup(key -> key.equals(approving.key())
			? lookupApproved(approving.paymentNumber(), approving.key(), UNIT_PRICE, PgMethod.CARD, false)
			: lookupNotApprovable(failing.paymentNumber(), UNIT_PRICE, "만료"));
		resolve(approving);
		resolve(failing);

		assertThat(get(approving).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(get(failing).status()).isEqualTo(VisibleState.Status.FAILED);
	}

	// ── 승인 뒤 결제사에서 취소된 결제 ────────────────────────────

	@DisplayName("승인 뒤 취소됐다는 답이면 완료로 확정하고 운영자에게 한 번 알리며 환불은 만들지 않고, 같은 답을 다시 받으면 알리지 않는다")
	@Test
	void resolve_whenCanceledAfterApproval_completesAndNotifiesOnce() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		gateway.answerLookup(lookupApproved(fixture.paymentNumber(), fixture.key(), UNIT_PRICE, PgMethod.CARD, true));

		resolve(fixture);
		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(orderPersistence.getOrderStatusById(fixture.order().getId())).isEqualTo(OrderStatus.PAID);
		assertThat(refundPersistence.findAll()).isEmpty();
		then(notificationPort).should(times(1))
			.notifyManualReviewRequired(eq(fixture.order().getId()), eq(fixture.paymentNumber()), any());
	}

	@DisplayName("다른 결제 번호의 취소된 승인으로 그 시도를 완료로 바꾸면 그 시도에 대해 한 번 알린다")
	@Test
	void resolve_whenOtherAttemptsCanceledApprovalRevealed_notifiesForThatAttempt() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		Fixture other = unknownAttempt(false, null, REQUESTED_AT);
		gateway.answerLookup(lookupApproved(other.paymentNumber(), other.key(), UNIT_PRICE, PgMethod.CARD, true));

		resolve(fixture);
		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.FAILED);
		assertThat(get(other).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(refundPersistence.findAll()).isEmpty();
		then(notificationPort).should(times(1))
			.notifyManualReviewRequired(eq(other.order().getId()), eq(other.paymentNumber()), any());
		then(notificationPort).should(never())
			.notifyManualReviewRequired(eq(fixture.order().getId()), any(), any());
	}

	@DisplayName("드러난 승인의 결제 번호에 맞는 시도가 없으면 이 시도는 실패하고 운영자에게 한 번 알린다")
	@Test
	void resolve_whenRevealedNumberHasNoAttempt_failsAndNotifiesOnce() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		gateway.answerLookup(lookupApproved("PAY-nobody", fixture.key(), UNIT_PRICE, PgMethod.CARD, false));

		resolve(fixture);
		resolve(fixture);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.FAILED);
		then(notificationPort).should(times(1))
			.notifyManualReviewRequired(eq(fixture.order().getId()), eq(fixture.paymentNumber()), any());
	}

	// ── 확정 트랜잭션의 경계 ─────────────────────────────────────

	@DisplayName("승인 확정에 다른 주문을 넘기면 아무것도 바꾸지 않고 거부한다")
	@Test
	void complete_whenOrderDoesNotOwnAttempt_changesNothing() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		Fixture stranger = unknownAttempt(false, null, REQUESTED_AT);
		Payment attempt = reload(fixture);

		assertThatThrownBy(() -> paymentApprovalService.complete(
			attempt.getId(), stranger.order().getId(), approvalOf(attempt, UNIT_PRICE, "tx-1")))
			.isInstanceOf(IllegalStateException.class);

		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(orderPersistence.getOrderStatusById(fixture.order().getId())).isEqualTo(OrderStatus.INIT);
		assertThat(orderPersistence.getOrderStatusById(stranger.order().getId())).isEqualTo(OrderStatus.INIT);
	}

	@DisplayName("드러난 승인 확정에 그 시도의 주문이 아닌 주문을 넘기면 이 시도도 실패시키지 않고 거부한다")
	@Test
	void completeOtherAndFail_whenOrderDoesNotOwnOther_changesNothing() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		Fixture other = unknownAttempt(false, null, REQUESTED_AT);
		Payment revealed = reload(other);

		assertThatThrownBy(() -> paymentApprovalService.completeOtherAndFail(
			revealed.getId(), fixture.order().getId(), fixture.paymentId(), approvalOf(revealed, UNIT_PRICE, "tx-1")))
			.isInstanceOf(IllegalStateException.class);

		assertThat(reload(fixture).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
		assertThat(reload(other).getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
	}

	@DisplayName("64자 결제 번호와 200자 결제 키의 승인으로 실패한 시도의 종결 기록이 잘리지 않고 커밋된다")
	@Test
	void completeOtherAndFail_withLongestNumberAndKey_storesDetailWhole() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		String number = "N".repeat(64);
		String key = "k".repeat(200);

		paymentApprovalService.completeOtherAndFail(null, null, fixture.paymentId(),
			PgApproval.of(number, key, (long)UNIT_PRICE, PgMethod.CARD, "tx-1"));

		Payment failed = reload(fixture);
		assertThat(failed.getStatus()).isEqualTo(PaymentStatus.FAILED);
		assertThat(failed.getCloseDetail()).contains(number).contains(key);
	}

	@DisplayName("이미 받은 승인 답을 넘기면 조회하지 않고 다시 확인한 답과 같이 판정해 확정한다")
	@Test
	void apply_whenApprovalAnswerIsReused_reachesSameResultAsLookup() {
		Fixture fixture = unknownAttempt(false, null, REQUESTED_AT);
		Payment attempt = reload(fixture);

		resolveLookupUseCase.apply(attempt.getId(),
			PgLookupAnswer.approved(approvalOf(attempt, UNIT_PRICE, "tx-1"), null, false), REQUESTED_AT);

		assertThat(get(fixture).status()).isEqualTo(VisibleState.Status.SUCCEEDED);
		assertThat(gateway.lookupCalls()).isZero();
	}

	// ── 픽스처 ───────────────────────────────────────────────────

	private void resolve(Fixture fixture) {
		resolveLookupUseCase.resolve(fixture.paymentId(), fixture.key(), PgCallSource.BATCH);
	}

	private PaymentView get(Fixture fixture) {
		return getPaymentUseCase.get(fixture.member().getId(), fixture.paymentNumber());
	}

	private PaymentView start(Fixture fixture) {
		return startPaymentUseCase.start(new StartPaymentCommand(
			fixture.member().getId(), fixture.order().getId(), PaymentPg.TOSSPAYMENTS, "idem-" + (++uniqueSuffix)));
	}

	private Payment reload(Fixture fixture) {
		return paymentPersistence.findById(fixture.paymentId()).orElseThrow();
	}

	/** 결제사를 부르기 직전까지 간 시도 */
	private Fixture inProgressAttempt(LocalDateTime requestedAt) {
		Member member = memberPersistence.save(
			Member.createUser(MemberEmail.from("resolve-" + (++uniqueSuffix) + "@example.com"), "password123", MemberUsername.from("resolve-user")));
		Product product = productPersistence.save(
			Product.create("상품-" + (++uniqueSuffix), UNIT_PRICE, null, null, ProductStatus.ON_SALE));
		Order order = directOrder(member.getId(), line(product.getId(), 1, UNIT_PRICE));
		Order saved = orderPersistence.saveAndFlush(order);
		PaymentView started = startPaymentUseCase.start(new StartPaymentCommand(
			member.getId(), saved.getId(), PaymentPg.TOSSPAYMENTS, "idem-" + (++uniqueSuffix)));
		Long paymentId = paymentPersistence.findByPaymentNumber(started.paymentNumber()).orElseThrow().getId();
		String key = "pg-key-" + (++uniqueSuffix);
		paymentService.markInProgress(paymentId, key, requestedAt);
		return new Fixture(member, saved, paymentId, started.paymentNumber(), key);
	}

	/** 승인 답으로 결과를 모르게 된 시도 */
	private Fixture unknownAttempt(boolean rejectedWithoutReason, String failureReason, LocalDateTime requestedAt) {
		Fixture fixture = inProgressAttempt(requestedAt);
		paymentService.markUnknown(fixture.paymentId(), rejectedWithoutReason, failureReason);
		return fixture;
	}

	private record Fixture(Member member, Order order, Long paymentId, String paymentNumber, String key) {
	}
}
