package com.commerce.order.presentation.http;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.domain.Order;
import com.commerce.order.domain.OrderFixture;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.FakePaymentGateway.FakePgCancel;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.HandOverOverdueRefundUseCase;
import com.commerce.payment.application.usecase.NotifyRefundUseCase;
import com.commerce.payment.application.usecase.ReconcileRefundUseCase;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.PgCallLogPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.Stock;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 취소 응답에서 결제사 결과를 받지 못한 환불이 발송 배치와 환불 대사로 끝나는지를 취소 API로 본다. 환불 상태는 같은
 * 취소 멱등 키로 다시 보낸 취소의 응답으로, 결제사 상점관리자의 취소 내역은 테스트용 결제사가 쌓은 취소 내역으로
 * 확인한다.
 *
 * <p>시계는 실제 시각에 테스트가 옮긴 만큼을 더한다. 배치는 차례 간격대로 직접 부른다. 기준 주문은 1만원 사과 3개와
 * 2만원 배 1개로 5만원을 결제한 주문이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	OrderPersistenceTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class,
	PgCallLogPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class OrderCancelRecoveryApiIntegrationTest {

	private static final int APPLE_UNIT_PRICE = 10_000;
	private static final int PEAR_UNIT_PRICE = 20_000;
	private static final int APPLE_QUANTITY = 3;
	private static final long APPROVED_AMOUNT = 50_000;
	private static final String TOKEN_PREFIX = "member-";
	private static final String ADMIN_TOKEN = "admin";
	/** 배치 차례 사이의 쉼 */
	private static final Duration ROUND_DELAY = Duration.ofSeconds(10);

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private ReconcileRefundUseCase reconcileRefundUseCase;

	@Autowired
	private HandOverOverdueRefundUseCase handOverOverdueRefundUseCase;

	@Autowired
	private NotifyRefundUseCase notifyRefundUseCase;

	@Autowired
	private PgAuthFailureAlert pgAuthFailureAlert;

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
	private TokenValidator tokenValidator;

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

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	private FakePaymentGateway pg;
	private FakePgCallGuard circuit;
	private final AtomicReference<Duration> clockOffset = new AtomicReference<>(Duration.ZERO);

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		circuit = FakePgCallGuard.delegatedFrom(pgCallGuard);
		clockOffset.set(Duration.ZERO);
		willAnswer(invocation -> Instant.now().plus(clockOffset.get())).given(clock).instant();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
		pgAuthFailureAlert.onAuthPassed();
		willAnswer(invocation -> {
			String token = invocation.getArgument(0);
			return ADMIN_TOKEN.equals(token)
				? new AuthenticationContext(1L, Role.ROLE_ADMIN)
				: new AuthenticationContext(Long.parseLong(token.substring(TOKEN_PREFIX.length())), Role.ROLE_USER);
		}).given(tokenValidator).validate(anyString());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence, stockPersistence
		);
	}

	@DisplayName("결제사 취소가 결제사에 닿기 전에 끊기면 진행 중으로 답하고, 대사가 같은 키로 다시 보내 완료되며 결제사 취소는 하나다")
	@Test
	void cancel_whenRequestLostBeforePg_completesByReconcileWithOneCancel() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.lostBeforeArrival());

		JsonNode first = accepted(base, "lost-before", null);
		assertThat(first.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(pgCancels(base)).isEmpty();

		pg.answerCancel(CancelReply.process());
		rounds(1);

		assertThat(accepted(base, "lost-before", null).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::amount).isEqualTo((long)APPROVED_AMOUNT);
	}

	@DisplayName("결제사가 전액 취소를 처리한 뒤 응답이 끊기면 진행 중으로 답하고, 대사가 조회로 완료하며 다시 보내지 않는다")
	@Test
	void cancel_whenAnswerLostAfterPgProcessed_completesByLookupWithoutResending() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.processThenLoseAnswer());

		assertThat(accepted(base, "lost-after", null).get("refundStatus").asText()).isEqualTo("PENDING");

		rounds(1);

		assertThat(accepted(base, "lost-after", null).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("결제사가 이미 취소된 결제라고 답하면 그 답만으로 완료되지 않고, 이 환불의 취소가 성립해 있으면 대사가 완료한다")
	@Test
	void cancel_whenPgSaysAlreadyCanceledButThisRefundCanceled_completesByLookup() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(request -> {
			pg.addPgCancel(request.pgPaymentKey(), request.refundKey(), true, request.amount());
			return CancelReply.answer(FakePaymentGateway.cancelError("ALREADY_CANCELED_PAYMENT",
				PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED), false));
		});

		assertThat(accepted(base, "already-canceled", null).get("refundStatus").asText()).isEqualTo("PENDING");

		rounds(1);

		assertThat(accepted(base, "already-canceled", null).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("결제사에서 취소될 수 없는 결제면 진행 중으로 답하고 수량이 취소되고 재고가 돌아오며, 그 차례에 넘어가 거절 이유와 결제사 문구가 실린 알림이 가고 목록에 결제사 거절과 결제사 문구로 보이며, 배치가 1시간 넘게 돌아도 새 취소가 없다")
	@Test
	void cancel_whenPgCannotCancel_staysPendingWithoutNewCancelForAnHour() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("EXCEED_MAX_REFUND_DUE",
			"환불 가능한 기간이 초과했습니다.", PgCancelAnswer.notCancelable(RefundReviewCode.CANCEL_DEADLINE_EXPIRED),
			false)));

		JsonNode first = accepted(base, "cannot-cancel", items(line(base.appleItemId(), 1)));

		assertThat(first.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(orderPersistence.getCancelledQuantity(base.appleItemId())).isEqualTo(1);
		await().atMost(Duration.ofSeconds(5))
			.untilAsserted(() -> assertThat(stockOf(base.appleProductId())).isEqualTo(1));
		Refund refund = singleRefund();
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		JsonNode listed = reviewRefund(refund.getId());
		assertThat(listed.get("orderId").asLong()).isEqualTo(base.orderId());
		assertThat(listed.get("refundedAmount").asLong()).isEqualTo(APPLE_UNIT_PRICE);
		assertThat(listed.get("reviewReason").asText()).isEqualTo("PG_REJECTED");
		assertThat(listed.get("rejectReason").asText()).isEqualTo("환불 가능한 기간이 초과했습니다.");

		notifyRefundUseCase.notifyStalled();
		then(notificationPort).should().notifyManualReviewRequired(eq(base.orderId()), anyString(),
			argThat(reason -> reason.contains("운영자 환불") && reason.contains("환불 번호: " + refund.getId())
				&& reason.contains("이유: PG_REJECTED") && reason.contains("환불 거절 사유: 환불 가능한 기간이 초과했습니다.")));

		roundsFor(Duration.ofMinutes(61));

		assertThat(accepted(base, "cannot-cancel", items(line(base.appleItemId(), 1))).get("refundStatus").asText())
			.isEqualTo("PENDING");
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(base)).isEmpty();
		assertThat(reviewRefund(refund.getId()).get("reviewReason").asText()).isEqualTo("PG_REJECTED");
	}

	@DisplayName("상점관리자에서 먼저 전액 취소된 결제의 주문을 취소하면 진행 중이고 배치가 돌아도 그대로이며 목록에 보이고 새 결제사 취소가 없다")
	@Test
	void cancel_whenPgAlreadyFullyCanceledByOperator_staysPendingWithoutNewCancel() throws Exception {
		BaseOrder base = baseOrder();
		pg.addPgCancel(base.pgPaymentKey(), null, true, APPROVED_AMOUNT);

		assertThat(accepted(base, "operator-canceled", null).get("refundStatus").asText()).isEqualTo("PENDING");

		roundsFor(Duration.ofMinutes(61));

		assertThat(accepted(base, "operator-canceled", null).get("refundStatus").asText()).isEqualTo("PENDING");
		Refund refund = singleRefund();
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED);
		JsonNode listed = reviewRefund(refund.getId());
		assertThat(listed.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(listed.get("rejectReason").isNull()).isTrue();
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::refundKey).isNull();
	}

	@DisplayName("같은 금액의 부분취소 두 건 중 앞 건의 응답만 끊겨도 앞 환불은 뒤 환불의 취소로 완료되지 않고, 차례마다 완료 금액 합이 결제사 취소 금액 합 이하이며 결국 둘 다 완료된다")
	@Test
	void cancel_whenEarlierOfTwoEqualPartialsLost_neverCompletesByOthersCancel() throws Exception {
		BaseOrder base = baseOrder();
		AtomicInteger calls = new AtomicInteger();
		pg.answerCancel(request -> calls.incrementAndGet() == 1
			? CancelReply.lostBeforeArrival() : CancelReply.process());

		JsonNode first = accepted(base, "equal-1", items(line(base.appleItemId(), 1)));
		JsonNode second = accepted(base, "equal-2", items(line(base.appleItemId(), 1)));

		assertThat(first.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(second.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertSucceededWithinPgCanceled(base);
		for (int round = 0; round < 3; round++) {
			rounds(1);
			assertSucceededWithinPgCanceled(base);
		}

		assertThat(accepted(base, "equal-1", items(line(base.appleItemId(), 1))).get("refundStatus").asText())
			.isEqualTo("SUCCEEDED");
		assertThat(accepted(base, "equal-2", items(line(base.appleItemId(), 1))).get("refundStatus").asText())
			.isEqualTo("SUCCEEDED");
		assertThat(pgCancels(base)).hasSize(2);
		assertThat(refundPersistence.findAll()).extracting(Refund::getPgTransactionId).doesNotHaveDuplicates();
	}

	@DisplayName("취소를 받아들인 뒤 결제사로 보내지 못한 채 끝나도 발송 배치가 보내 완료하고 결제사 취소는 하나다")
	@Test
	void cancel_whenAcceptedButNotSent_completesByDispatch() throws Exception {
		BaseOrder base = baseOrder();
		circuit.open();

		assertThat(accepted(base, "not-sent", null).get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(singleRefund().getStatus()).isEqualTo(RefundStatus.READY);

		rounds(1);

		assertThat(accepted(base, "not-sent", null).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("다시 보낸 취소에 결제사가 앞 요청이 처리 중이라고 답해도 같은 키로 이어 가 완료되고 결제사 취소는 하나다")
	@Test
	void cancel_whenResentCancelIsInFlight_completesWithSameKey() throws Exception {
		BaseOrder base = baseOrder();
		AtomicInteger calls = new AtomicInteger();
		pg.answerCancel(request -> switch (calls.incrementAndGet()) {
			case 1 -> CancelReply.lostBeforeArrival();
			case 2 -> CancelReply.transientAnswer(FakePaymentGateway.cancelError("IDEMPOTENT_REQUEST_PROCESSING",
				PgCancelAnswer.undetermined(RefundPendingAnswer.IN_FLIGHT), false));
			default -> CancelReply.process();
		});

		assertThat(accepted(base, "in-flight", null).get("refundStatus").asText()).isEqualTo("PENDING");
		rounds(1);
		assertThat(singleRefund().getPendingAnswer()).isEqualTo(RefundPendingAnswer.IN_FLIGHT);
		// 한 번 집은 환불은 30초 간격이 지나야 다시 집힌다.
		clockOffset.updateAndGet(offset -> offset.plusSeconds(21));
		rounds(1);

		assertThat(accepted(base, "in-flight", null).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		Refund refund = singleRefund();
		assertThat(pg.cancelRequests()).hasSize(3).extracting(PgCancelRequest::pgIdempotencyKey)
			.containsOnly(refund.getRefundKey() + "-0");
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("결제사가 답하지 않는 동안 배치가 여러 차례 돌아도 진행 중이고 취소 수량과 재고가 그대로이며, 열린 지 1시간이 되면 운영자 환불 대상으로 넘어가 다음 통지 차례에 운영자에게 알려지고 목록에 완료되지 않음으로 보이며, 결제사가 회복돼도 새 취소가 없다")
	@Test
	void cancel_whenPgSilentForAnHour_handsOverAndAlertsOperator() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.lostBeforeArrival());
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true));

		assertThat(accepted(base, "silent", items(line(base.appleItemId(), 1))).get("refundStatus").asText())
			.isEqualTo("PENDING");
		await().atMost(Duration.ofSeconds(5))
			.untilAsserted(() -> assertThat(stockOf(base.appleProductId())).isEqualTo(1));

		roundsFor(Duration.ofMinutes(58));

		assertThat(singleRefund().getStatus()).isNotEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(accepted(base, "silent", items(line(base.appleItemId(), 1))).get("refundStatus").asText())
			.isEqualTo("PENDING");
		assertThat(orderPersistence.getCancelledQuantity(base.appleItemId())).isEqualTo(1);
		assertThat(stockOf(base.appleProductId())).isEqualTo(1);
		assertThat(pg.refundLookupCalls()).isGreaterThan(1);

		roundsFor(Duration.ofMinutes(3));

		Refund refund = singleRefund();
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		assertThat(accepted(base, "silent", items(line(base.appleItemId(), 1))).get("refundStatus").asText())
			.isEqualTo("PENDING");
		assertThat(orderPersistence.getCancelledQuantity(base.appleItemId())).isEqualTo(1);
		assertThat(stockOf(base.appleProductId())).isEqualTo(1);
		assertThat(pgCancels(base)).isEmpty();

		notifyRefundUseCase.notifyStalled();
		then(notificationPort).should().notifyManualReviewRequired(eq(base.orderId()), anyString(),
			argThat(reason -> reason.contains("운영자 환불") && reason.contains("환불 번호: " + refund.getId())
				&& reason.contains("이유: NOT_COMPLETED") && !reason.contains("상점관리자")));
		JsonNode listed = reviewRefund(refund.getId());
		assertThat(listed.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(listed.get("rejectReason").isNull()).isTrue();

		int cancelCalls = pg.cancelCalls();
		pg.answerCancel(CancelReply.process());
		pg.answerRefundLookup((PgRefundLookupResult)null);
		roundsFor(Duration.ofMinutes(61));

		assertThat(pg.cancelCalls()).isEqualTo(cancelCalls);
		assertThat(pgCancels(base)).isEmpty();
		assertThat(reviewRefund(refund.getId()).get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
	}

	@DisplayName("받아들이지 않음 결제 시도의 환불도 결제사가 답하지 않으면 1시간에 넘어가 목록에 완료되지 않음으로 보이고, 결제사가 회복돼도 새 취소가 없다")
	@Test
	void systemRefund_whenPgSilentForAnHour_listedAsNotCompletedWithoutNewCancel() throws Exception {
		RejectedAttempt rejected = rejectedAttempt();
		pg.answerCancel(CancelReply.lostBeforeArrival());
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true));

		roundsFor(Duration.ofMinutes(61));

		Refund refund = singleRefund();
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(refund.getReviewCode()).isEqualTo(RefundReviewCode.UNSETTLED_TOO_LONG);
		JsonNode listed = reviewRefund(refund.getId());
		assertThat(listed.get("orderId").asLong()).isEqualTo(rejected.orderId());
		assertThat(listed.get("paymentNumber").asText()).isEqualTo(rejected.paymentNumber());
		assertThat(listed.get("refundedAmount").asLong()).isEqualTo(APPROVED_AMOUNT);
		assertThat(listed.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(listed.get("rejectReason").isNull()).isTrue();

		int cancelCalls = pg.cancelCalls();
		pg.answerCancel(CancelReply.process());
		pg.answerRefundLookup((PgRefundLookupResult)null);
		roundsFor(Duration.ofMinutes(61));

		assertThat(pg.cancelCalls()).isEqualTo(cancelCalls);
		assertThat(pg.pgCancels(rejected.pgPaymentKey())).isEmpty();
		assertThat(reviewRefund(refund.getId()).get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
	}

	@DisplayName("결제사가 처리한 뒤 응답이 끊기고 조회도 실패해 1시간에 운영자 환불 대상으로 넘어가면, 조회가 살아나도 배치는 그 환불을 집지 않고 결제사를 부르지 않는다")
	@Test
	void cancel_whenPgProcessedButSilentUntilHandOver_batchesNeitherPickNorCallPg() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.processThenLoseAnswer());
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true));

		assertThat(accepted(base, "handed-over", null).get("refundStatus").asText()).isEqualTo("PENDING");
		roundsFor(Duration.ofMinutes(61));
		Refund handedOver = singleRefund();
		assertThat(handedOver.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		int lookupCalls = pg.refundLookupCalls();
		int cancelCalls = pg.cancelCalls();

		pg.answerRefundLookup((PgRefundLookupResult)null);
		roundsFor(Duration.ofMinutes(61));

		assertThat(accepted(base, "handed-over", null).get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(singleRefund().getVersion()).isEqualTo(handedOver.getVersion());
		assertThat(pg.refundLookupCalls()).isEqualTo(lookupCalls);
		assertThat(pg.cancelCalls()).isEqualTo(cancelCalls);
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("대사를 거치지 않고 열린 지 55분 직전에 발송 배치가 보낸 취소가 응답이 끊긴 채 1시간에 넘어가면, 그 뒤 배치는 그 환불을 집지 않고 결제사를 부르지 않는다")
	@Test
	void cancel_whenDispatchedJustBeforeSendStopAndHandedOver_batchesNeitherPickNorCallPg() throws Exception {
		BaseOrder base = baseOrder();
		circuit.open();
		assertThat(accepted(base, "late-dispatch", null).get("refundStatus").asText()).isEqualTo("PENDING");
		pg.answerCancel(CancelReply.processThenLoseAnswer());

		clockOffset.set(Duration.ofMinutes(54).plusSeconds(50));
		dispatchRefundUseCase.dispatch();
		assertThat(singleRefund().getStatus()).isEqualTo(RefundStatus.UNKNOWN);
		clockOffset.set(Duration.ofHours(1).plusSeconds(1));
		handOverOverdueRefundUseCase.handOver();
		Refund handedOver = singleRefund();
		assertThat(handedOver.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);

		roundsFor(Duration.ofMinutes(30));

		assertThat(accepted(base, "late-dispatch", null).get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(singleRefund().getVersion()).isEqualTo(handedOver.getVersion());
		assertThat(pg.refundLookupCalls()).isZero();
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(base)).hasSize(1);
	}

	// ── 헬퍼 ──

	/** 차례 간격만큼 시계를 옮기고 세 환불 배치를 한 차례씩 부른다 */
	private void rounds(int count) {
		for (int i = 0; i < count; i++) {
			clockOffset.updateAndGet(offset -> offset.plus(ROUND_DELAY).plusSeconds(1));
			dispatchRefundUseCase.dispatch();
			reconcileRefundUseCase.reconcile();
			handOverOverdueRefundUseCase.handOver();
		}
	}

	private void roundsFor(Duration duration) {
		rounds((int)(duration.toSeconds() / (ROUND_DELAY.toSeconds() + 1)) + 1);
	}

	private void assertSucceededWithinPgCanceled(BaseOrder base) {
		long succeeded = refundPersistence.findAll().stream()
			.filter(refund -> refund.getStatus() == RefundStatus.SUCCEEDED)
			.mapToLong(Refund::getAmount)
			.sum();
		long pgCanceled = pgCancels(base).stream().filter(FakePgCancel::done).mapToLong(FakePgCancel::amount).sum();
		assertThat((long)succeeded).isLessThanOrEqualTo(pgCanceled);
	}

	private Refund singleRefund() {
		List<Refund> refunds = refundPersistence.findAll();
		assertThat(refunds).hasSize(1);
		return refunds.get(0);
	}

	private static String items(String... lines) {
		return "{\"items\": [" + String.join(", ", lines) + "]}";
	}

	private static String line(Long orderItemId, int quantity) {
		return "{\"orderItemId\": " + orderItemId + ", \"quantity\": " + quantity + "}";
	}

	private JsonNode accepted(BaseOrder base, String idempotencyKey, String body) throws Exception {
		MockHttpServletRequestBuilder request = post("/orders/" + base.orderId() + "/cancel")
			.header("Authorization", "Bearer " + TOKEN_PREFIX + base.memberId())
			.header("Idempotency-Key", idempotencyKey);
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		var response = mockMvc.perform(request).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
		JsonNode json = objectMapper.readTree(response.getContentAsString());
		assertThat(json.get("code").asText()).isEqualTo("SUCCESS");
		return json.get("data");
	}

	/** 운영자 환불 대상 목록 1쪽에서 그 환불의 줄. 목록에 없으면 실패한다 */
	private JsonNode reviewRefund(Long refundId) throws Exception {
		var response = mockMvc.perform(get("/admin/refunds").header("Authorization", "Bearer " + ADMIN_TOKEN))
			.andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
		JsonNode refunds = objectMapper.readTree(response.getContentAsString()).get("data").get("refunds");
		return StreamSupport.stream(refunds.spliterator(), false)
			.filter(row -> row.get("refundId").asLong() == refundId)
			.findFirst()
			.orElseThrow(() -> new AssertionError("목록에 환불이 없다 refundId=" + refundId));
	}

	private List<FakePgCancel> pgCancels(BaseOrder base) {
		return pg.pgCancels(base.pgPaymentKey());
	}

	private int stockOf(Long productId) {
		return stockPersistence.findByProductId(productId).orElseThrow().getQuantity();
	}

	/** 사과 3개·배 1개를 카드로 결제한 주문. 두 상품의 재고는 0이다 */
	private BaseOrder baseOrder() {
		int suffix = ++uniqueSuffix;
		Long memberId = memberPersistence.save(member()).getId();
		Product apple = productPersistence.save(product(APPLE_UNIT_PRICE));
		Product pear = productPersistence.save(product(PEAR_UNIT_PRICE));
		stockPersistence.save(Stock.create(apple.getId(), 0));
		stockPersistence.save(Stock.create(pear.getId(), 0));

		Order order = directOrder(memberId,
			OrderFixture.line(apple.getId(), APPLE_QUANTITY, APPLE_UNIT_PRICE),
			OrderFixture.line(pear.getId(), 1, PEAR_UNIT_PRICE));
		order.completePayment();
		Order savedOrder = orderPersistence.saveAndFlush(order);

		String pgPaymentKey = "pg-payment-recovery-" + suffix;
		Payment payment = Payment.start(savedOrder.getId(), memberId, PaymentPg.TOSSPAYMENTS,
			"PK-recovery-" + suffix, "idem-recovery-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(PgApproval.of(
			payment.getPaymentNumber(), pgPaymentKey, APPROVED_AMOUNT, PgMethod.CARD, "pg-tx-recovery-" + suffix));
		paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		return new BaseOrder(memberId, savedOrder.getId(), pgPaymentKey, apple.getId(),
			savedOrder.getOrderItems().get(0).getId());
	}

	/**
	 * 결제 전 주문의 결제 시도에 승인이 늦게 드러나 받아들이지 않은 시도. 그 승인 금액 전부의 시스템 환불이 접수돼 있다.
	 */
	private RejectedAttempt rejectedAttempt() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-payment-rejected-" + suffix;
		Long memberId = memberPersistence.save(member()).getId();
		Long orderId = orderPersistence.saveAndFlush(
			directOrder(memberId, OrderFixture.line(1L, 1, Math.toIntExact(APPROVED_AMOUNT)))).getId();
		Payment payment = paymentPersistence.save(Payment.start(orderId, memberId,
			PaymentPg.TOSSPAYMENTS, "PK-rejected-" + suffix, "idem-rejected-" + suffix, APPROVED_AMOUNT));
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		Optional<Refund> refund = payment.reject(PaymentCloseCode.ATTEMPT_NOT_PENDING, PgApproval.of(
			payment.getPaymentNumber(), pgPaymentKey, APPROVED_AMOUNT, PgMethod.CARD, "pg-tx-rejected-" + suffix));
		paymentPersistence.save(payment);
		refundPersistence.save(refund.orElseThrow());
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);
		return new RejectedAttempt(orderId, payment.getPaymentNumber(), pgPaymentKey);
	}

	private Member member() {
		return Member.createUser(
			MemberEmail.from("recovery-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com"),
			"password123", MemberUsername.from("u-" + UUID.randomUUID().toString().substring(0, 5)));
	}

	private Product product(int price) {
		return Product.create("상품-" + UUID.randomUUID().toString().substring(0, 6),
			price, null, null, ProductStatus.ON_SALE);
	}

	record RejectedAttempt(Long orderId, String paymentNumber, String pgPaymentKey) {
	}

	record BaseOrder(Long memberId, Long orderId, String pgPaymentKey, Long appleProductId, Long appleItemId) {
	}
}
