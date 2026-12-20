package com.commerce.payment.presentation.http;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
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
import com.commerce.order.domain.OrderLine;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.FakePaymentGateway.FakePgCancel;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.service.PgCallLogService;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.HandOverOverdueRefundUseCase;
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
 * 운영자 환불을 실제 애플리케이션과 데이터베이스 위에서 본다. 결제사 상점관리자의 취소 내역은 테스트용 결제사가 쌓은 취소
 * 내역으로, 상점관리자에서 직접 한 취소는 사유가 서버의 표시로 시작하지 않는 취소로 흉내 낸다.
 *
 * <p>운영자 환불 대상은 두 길로 만든다. 결제사 장애나 거절로 넘어가는 경우는 취소 API와 환불 배치를 차례대로 불러 실제로
 * 넘기고, 그 밖에는 결제사에 보내지 않고 접수한 환불 행을 운영자 환불 대상으로 바로 고친다. 시계는 실제 시각에 테스트가
 * 옮긴 만큼을 더한다. 기준 주문은 1만원 사과 3개와 2만원 배 1개로 5만원을 결제한 주문이다.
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
class AdminRefundRetryApiIntegrationTest {

	private static final int APPLE_UNIT_PRICE = 10_000;
	private static final int PEAR_UNIT_PRICE = 20_000;
	private static final int APPLE_QUANTITY = 3;
	private static final long APPROVED_AMOUNT = 50_000;
	private static final long LARGE_TOTAL = 2_970_000_000L;
	private static final String TOKEN_PREFIX = "member-";
	private static final String ADMIN_TOKEN = "admin";
	/** 배치 차례 사이의 쉼 */
	private static final Duration ROUND_DELAY = Duration.ofSeconds(10);
	/** 결제사가 처리하지 않았다고 답한 뒤 새 키를 쓰기까지 기다리는 시간보다 조금 긴 시간 */
	private static final Duration PAST_SEND_GRACE = Duration.ofSeconds(91);
	/** 운영자 환불이 멈춘 것으로 보기까지의 시간보다 조금 긴 시간 */
	private static final Duration PAST_RETRY_STALE = Duration.ofSeconds(61);
	private static final String OTHER_REFUND_KEY = "RF-ffffffffffffffffffffffffffffffff";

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

	@MockitoSpyBean
	private PgCallLogService pgCallLogService;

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
			if (ADMIN_TOKEN.equals(token)) {
				return new AuthenticationContext(1L, Role.ROLE_ADMIN);
			}
			if (token.startsWith(TOKEN_PREFIX)) {
				return new AuthenticationContext(Long.parseLong(token.substring(TOKEN_PREFIX.length())), Role.ROLE_USER);
			}
			return invocation.callRealMethod();
		}).given(tokenValidator).validate(anyString());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence, stockPersistence
		);
	}

	@DisplayName("결제사에서 취소가 성립했지만 응답이 끊긴 채 넘어간 환불을 운영자 환불하면 취소를 보내지 않고 완료되고, 같은 취소 멱등 키의 취소와 다음 주문 상세 조회도 완료를 보인다")
	@Test
	void retry_whenPgCanceledButAnswerLostUntilHandOver_succeedsWithoutNewCancel() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.processThenLoseAnswer());
		pg.answerRefundLookup(unansweredLookup());
		assertThat(accepted(base, "lost-after", null).get("refundStatus").asText()).isEqualTo("PENDING");
		roundsFor(Duration.ofMinutes(61));
		Refund handedOver = refundOf(base);
		assertThat(handedOver.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		JsonNode refundBefore = orderCancelRefund(base);
		assertThat(refundBefore.get("status").asText()).isEqualTo("PENDING");
		assertThat(refundBefore.get("amount").asInt()).isEqualTo(APPROVED_AMOUNT);
		pg.answerRefundLookup((PgRefundLookupResult)null);

		JsonNode result = retry(handedOver.getId());

		assertThat(result.get("refundId").asLong()).isEqualTo(handedOver.getId());
		assertThat(result.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(result.get("reviewReason").isNull()).isTrue();
		assertThat(result.get("rejectReason").isNull()).isTrue();
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::amount).isEqualTo((long)APPROVED_AMOUNT);
		assertThat(pg.refundLookupSources()).last().isEqualTo(PgCallSource.ADMIN_REQUEST);
		assertThat(listed(handedOver.getId())).isEmpty();
		assertThat(accepted(base, "lost-after", null).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		JsonNode refundAfter = orderCancelRefund(base);
		assertThat(refundAfter.get("status").asText()).isEqualTo("SUCCEEDED");
		assertThat(refundAfter.get("amount").asInt()).isEqualTo(APPROVED_AMOUNT);
	}

	@DisplayName("결제사 장애로 취소가 닿지 않은 채 넘어간 환불을 회복 뒤 운영자 환불하면 조회한 잔액을 실은 취소 하나로 완료되고 목록에서 빠지며, 되풀이해도 새 취소가 없다")
	@Test
	void retry_whenPgRecoveredAfterOutage_succeedsWithOneCancel() throws Exception {
		BaseOrder base = baseOrder();
		Refund handedOver = handOverAfterOutage(base, "outage", null);

		JsonNode result = retry(handedOver.getId());

		assertThat(result.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(result.get("reviewReason").isNull()).isTrue();
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::amount).isEqualTo((long)APPROVED_AMOUNT);
		List<PgCancelRequest> requests = pg.cancelRequests();
		assertThat(requests.get(0).refundableAmount()).isNull();
		PgCancelRequest adminRequest = requests.get(requests.size() - 1);
		assertThat(adminRequest.pgIdempotencyKey()).isEqualTo(handedOver.getRefundKey() + "-0");
		assertThat(adminRequest.refundableAmount()).isEqualTo((long)APPROVED_AMOUNT);
		assertThat(pg.cancelSources()).last().isEqualTo(PgCallSource.ADMIN_REQUEST);
		assertThat(listed(handedOver.getId())).isEmpty();
		assertThat(accepted(base, "outage", null).get("refundStatus").asText()).isEqualTo("SUCCEEDED");

		int cancelCalls = pg.cancelCalls();
		int lookupCalls = pg.refundLookupCalls();
		JsonNode again = retry(handedOver.getId());

		assertThat(again.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.cancelCalls()).isEqualTo(cancelCalls);
		assertThat(pg.refundLookupCalls()).isEqualTo(lookupCalls);
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("int 상한을 넘는 주문의 넘어간 환불은 목록에 그 금액 그대로 보이고, 운영자 환불이 그 금액과 조회한 잔액 그대로 취소를 보내 완료된다")
	@Test
	void retry_whenRefundAmountExceedsInt_listsAndSendsFullAmount() throws Exception {
		BaseOrder base = largeOrder();
		Refund handedOver = handOverAfterOutage(base, "large", null);

		JsonNode row = listed(handedOver.getId()).orElseThrow();
		JsonNode result = retry(handedOver.getId());

		assertThat(row.get("refundedAmount").asLong()).isEqualTo(LARGE_TOTAL);
		assertThat(result.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		PgCancelRequest adminRequest = pg.cancelRequests().getLast();
		assertThat(adminRequest.amount()).isEqualTo(LARGE_TOTAL);
		assertThat(adminRequest.refundableAmount()).isEqualTo(LARGE_TOTAL);
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::amount).isEqualTo(LARGE_TOTAL);
	}

	@DisplayName("결제사가 거절해 넘어간 환불을 거절이 풀린 뒤 운영자 환불하면 90초 안에는 보내지 않고 진행 중이며, 90초 뒤에는 새 키로 보내 완료된다")
	@Test
	void retry_whenRejectedThenUnblocked_waitsSendGraceThenSucceedsWithNewKey() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("REFUND_REJECTED", "환불이 거절되었습니다.",
			PgCancelAnswer.notCancelable(RefundReviewCode.PG_REFUND_REJECTED), false)));
		assertThat(accepted(base, "rejected", null).get("refundStatus").asText()).isEqualTo("PENDING");
		Refund rejected = refundOf(base);
		assertThat(rejected.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		pg.answerCancel(CancelReply.process());

		JsonNode tooSoon = retry(rejected.getId());

		assertThat(tooSoon.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(tooSoon.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(tooSoon.get("rejectReason").isNull()).isTrue();
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(base)).isEmpty();
		assertThat(listed(rejected.getId())).hasValueSatisfying(
			row -> assertThat(row.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED"));
		Refund waiting = refundOf(base);
		assertThat(waiting.getReviewCode()).isEqualTo(RefundReviewCode.RESEND_TOO_SOON);
		assertThat(waiting.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);

		clockOffset.updateAndGet(offset -> offset.plus(PAST_SEND_GRACE));
		JsonNode done = retry(rejected.getId());

		assertThat(done.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.cancelRequests()).last().extracting(PgCancelRequest::pgIdempotencyKey)
			.isEqualTo(rejected.getRefundKey() + "-1");
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::amount).isEqualTo((long)APPROVED_AMOUNT);
		assertThat(listed(rejected.getId())).isEmpty();
		assertThat(accepted(base, "rejected", null).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
	}

	@DisplayName("결제사가 문서에 있는 오류 코드로 답했는데 그 답을 잃은 채 넘어간 환불은 회복 뒤 첫 운영자 환불이 같은 키로 보내 진행 중이고, 90초 안에 다시 해도 진행 중이며, 그 뒤 새 키로 보내 완료된다")
	@Test
	void retry_whenErrorAnswerLostUntilHandOver_firstRetryPendingThenSucceeds() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("FAILED_REFUND_PROCESS",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), false)));
		AtomicBoolean loseAnswer = new AtomicBoolean(true);
		willAnswer(invocation -> {
			PgCancelResult answered = pg.cancel(invocation.getArgument(0), invocation.getArgument(1));
			return loseAnswer.getAndSet(false) ? FakePaymentGateway.cancelNoAnswer() : answered;
		}).given(paymentGatewayPort).cancel(any(), any());
		pg.answerRefundLookup(unansweredLookup());
		assertThat(accepted(base, "error-lost", null).get("refundStatus").asText()).isEqualTo("PENDING");
		roundsFor(Duration.ofMinutes(61));
		Refund handedOver = refundOf(base);
		assertThat(handedOver.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(handedOver.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
		pg.answerCancel(CancelReply.process());
		pg.answerRefundLookup((PgRefundLookupResult)null);

		JsonNode first = retry(handedOver.getId());

		assertThat(first.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(first.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(pg.cancelRequests()).last().extracting(PgCancelRequest::pgIdempotencyKey)
			.isEqualTo(handedOver.getRefundKey() + "-0");
		assertThat(pgCancels(base)).isEmpty();
		assertThat(listed(handedOver.getId())).isPresent();
		assertThat(refundOf(base).getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);

		int cancelCalls = pg.cancelCalls();
		JsonNode second = retry(handedOver.getId());

		assertThat(second.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(pg.cancelCalls()).isEqualTo(cancelCalls);
		assertThat(pgCancels(base)).isEmpty();

		clockOffset.updateAndGet(offset -> offset.plus(PAST_SEND_GRACE));
		JsonNode third = retry(handedOver.getId());

		assertThat(third.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.cancelRequests()).last().extracting(PgCancelRequest::pgIdempotencyKey)
			.isEqualTo(handedOver.getRefundKey() + "-1");
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::amount).isEqualTo((long)APPROVED_AMOUNT);
		assertThat(listed(handedOver.getId())).isEmpty();
	}

	@DisplayName("받아들이지 않음 결제 시도의 환불도 결제사 장애로 넘어간 뒤 회복해 운영자 환불하면 승인 금액 전부의 취소 하나로 완료되고 목록에서 빠진다")
	@Test
	void retry_whenSystemRefundHandedOverAfterOutage_succeedsWithOneCancel() throws Exception {
		RejectedAttempt rejected = rejectedAttempt();
		pg.answerCancel(CancelReply.lostBeforeArrival());
		pg.answerRefundLookup(unansweredLookup());
		roundsFor(Duration.ofMinutes(61));
		Refund handedOver = refundPersistence.findAll().stream()
			.filter(refund -> refund.getPaymentId().equals(rejected.paymentId()))
			.findFirst().orElseThrow();
		assertThat(handedOver.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		assertThat(listed(handedOver.getId())).isPresent();
		pg.answerCancel(CancelReply.process());
		pg.answerRefundLookup((PgRefundLookupResult)null);

		JsonNode result = retry(handedOver.getId());

		assertThat(result.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.pgCancels(rejected.pgPaymentKey())).singleElement()
			.extracting(FakePgCancel::amount).isEqualTo((long)APPROVED_AMOUNT);
		assertThat(listed(handedOver.getId())).isEmpty();
	}

	@DisplayName("운영자 환불에 결제사가 답하지 않으면 진행 중과 완료되지 않음, 거절하면 진행 중과 결제사 거절·환불 거절 사유를 받고, 목록에 같은 이유로 남으며 다음 운영자 환불 전까지 배치가 결제사를 부르지 않는다")
	@Test
	void retry_whenPgSilentOrRejecting_staysPendingAndBatchesDoNotCallPg() throws Exception {
		BaseOrder base = baseOrder();
		Refund handedOver = handOverAfterOutage(base, "retry-silent", null);
		pg.answerCancel(CancelReply.lostBeforeArrival());

		JsonNode silent = retry(handedOver.getId());

		assertThat(silent.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(silent.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(silent.get("rejectReason").isNull()).isTrue();
		assertThat(listed(handedOver.getId())).hasValueSatisfying(
			row -> assertThat(row.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED"));
		Refund afterSilent = refundOf(base);
		assertThat(afterSilent.getReviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_UNDETERMINED);
		assertThat(afterSilent.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
		assertNoPgCallsDuring(Duration.ofMinutes(61));
		assertThat(pgCancels(base)).isEmpty();

		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("EXCEED_MAX_REFUND_DUE",
			"환불 가능한 기간이 초과했습니다.", PgCancelAnswer.notCancelable(RefundReviewCode.CANCEL_DEADLINE_EXPIRED),
			false)));

		JsonNode rejecting = retry(handedOver.getId());

		assertThat(rejecting.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(rejecting.get("reviewReason").asText()).isEqualTo("PG_REJECTED");
		assertThat(rejecting.get("rejectReason").asText()).isEqualTo("환불 가능한 기간이 초과했습니다.");
		assertThat(listed(handedOver.getId())).hasValueSatisfying(row -> {
			assertThat(row.get("reviewReason").asText()).isEqualTo("PG_REJECTED");
			assertThat(row.get("rejectReason").asText()).isEqualTo("환불 가능한 기간이 초과했습니다.");
		});
		Refund afterRejecting = refundOf(base);
		assertThat(afterRejecting.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
		assertThat(afterRejecting.getReviewDetail()).isEqualTo("EXCEED_MAX_REFUND_DUE");
		assertNoPgCallsDuring(Duration.ofMinutes(61));
		assertThat(pgCancels(base)).isEmpty();
	}

	@DisplayName("아직 서버가 진행하는 환불은 REFUND_NOT_RETRYABLE이고, 그 환불과 결제사 취소 내역이 그대로다")
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = RefundStatus.class, names = {"READY", "IN_PROGRESS", "UNKNOWN"})
	void retry_whenStillInServerFlow_rejectsAsNotRetryable(RefundStatus status) throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = acceptedWithoutSend(base);
		refundPersistence.overrideStatus(refund.getId(), status);
		Refund before = refundOf(base);

		MockHttpServletResponse response = perform(ADMIN_TOKEN, String.valueOf(refund.getId()));

		assertThat(response.getStatus()).isEqualTo(409);
		assertThat(code(response)).isEqualTo("REFUND_NOT_RETRYABLE");
		assertUnchanged(before, base);
	}

	@DisplayName("없는 환불은 REFUND_NOT_FOUND, 환불 번호가 0·음수·숫자가 아니면 INVALID_REQUEST이고 결제사를 부르지 않는다")
	@Test
	void retry_whenMissingOrInvalidRefundId_rejectsWithoutPgCall() throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, RefundReviewCode.UNSETTLED_TOO_LONG);
		Refund before = refundOf(base);

		MockHttpServletResponse missing = perform(ADMIN_TOKEN, String.valueOf(refund.getId() + 1_000));

		assertThat(missing.getStatus()).isEqualTo(404);
		assertThat(code(missing)).isEqualTo("REFUND_NOT_FOUND");
		for (String refundId : List.of("0", "-1", "abc")) {
			MockHttpServletResponse invalid = perform(ADMIN_TOKEN, refundId);

			assertThat(invalid.getStatus()).as(refundId).isEqualTo(400);
			assertThat(code(invalid)).as(refundId).isEqualTo("INVALID_REQUEST");
		}
		assertUnchanged(before, base);
	}

	@DisplayName("로그인하지 않으면 UNAUTHORIZED, 운영자가 아니면 FORBIDDEN이고 없는 환불·잘못된 환불 번호여도 같으며 결제사를 부르지 않는다")
	@Test
	void retry_whenNotSignedInOrNotAdmin_rejectsWithoutPgCall() throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, RefundReviewCode.UNSETTLED_TOO_LONG);
		Refund before = refundOf(base);

		for (String refundId : List.of(String.valueOf(refund.getId()), String.valueOf(refund.getId() + 1_000), "0",
			"abc")) {
			MockHttpServletResponse anonymous = perform(null, refundId);
			MockHttpServletResponse member = perform(TOKEN_PREFIX + base.memberId(), refundId);

			assertThat(anonymous.getStatus()).as(refundId).isEqualTo(401);
			assertThat(code(anonymous)).as(refundId).isEqualTo("UNAUTHORIZED");
			assertThat(member.getStatus()).as(refundId).isEqualTo(403);
			assertThat(code(member)).as(refundId).isEqualTo("FORBIDDEN");
		}
		assertUnchanged(before, base);
	}

	@DisplayName("상점관리자에서 먼저 전액 취소된 결제의 환불을 운영자 환불해도 진행 중이고 새 결제사 취소가 없다")
	@Test
	void retry_whenPgAlreadyFullyCanceledByMerchant_staysPendingWithoutCancel() throws Exception {
		BaseOrder base = baseOrder();
		pg.addPgCancel(base.pgPaymentKey(), null, true, APPROVED_AMOUNT);
		assertThat(accepted(base, "merchant-full", null).get("refundStatus").asText()).isEqualTo("PENDING");
		roundsFor(Duration.ofMinutes(2));
		Refund reviewed = refundOf(base);
		assertThat(reviewed.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		int cancelCalls = pg.cancelCalls();

		JsonNode result = retry(reviewed.getId());

		assertThat(result.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(result.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(pg.cancelCalls()).isEqualTo(cancelCalls);
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::refundKey).isNull();
		assertThat(refundOf(base).getReviewCode()).isEqualTo(RefundReviewCode.FOREIGN_CANCEL_EXISTS);
		assertThat(listed(reviewed.getId())).isPresent();
	}

	@DisplayName("상점관리자에서 일부가 직접 취소된 결제의 넘어간 환불을 운영자 환불하면 진행 중과 완료되지 않음이고 결제사를 취소하지 않으며 목록에 남는다")
	@Test
	void retry_whenPartlyCanceledByMerchant_staysPendingWithoutCancel() throws Exception {
		BaseOrder base = baseOrder();
		Refund handedOver = handOverAfterOutage(base, "merchant-part", items(line(base.appleItemId(), 1)));
		pg.addPgCancel(base.pgPaymentKey(), null, true, 5_000);
		int cancelCalls = pg.cancelCalls();

		JsonNode result = retry(handedOver.getId());

		assertThat(result.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(result.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(pg.cancelCalls()).isEqualTo(cancelCalls);
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::refundKey).isNull();
		assertThat(listed(handedOver.getId())).hasValueSatisfying(
			row -> assertThat(row.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED"));
	}

	@DisplayName("운영자 환불이 집은 뒤 결제사를 부르기 전에 멈췄으면 1분 안의 운영자 환불은 결제사를 부르지 않고 진행 중이며, 1분 뒤에는 완료되고 결제사 취소는 하나다")
	@Test
	void retry_whenStoppedAfterClaim_isBusyForOneMinuteThenCompletes() throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, RefundReviewCode.UNSETTLED_TOO_LONG);
		LocalDateTime stoppedAt = now().minusSeconds(10);
		refundPersistence.overrideRetryStartedAt(refund.getId(), stoppedAt);

		JsonNode busy = retry(refund.getId());

		assertThat(busy.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(busy.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(pg.refundLookupCalls()).isZero();
		assertThat(pg.cancelCalls()).isZero();

		clockOffset.updateAndGet(offset -> offset.plus(PAST_RETRY_STALE));
		JsonNode done = retry(refund.getId());

		assertThat(done.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.cancelRequests()).singleElement().extracting(PgCancelRequest::pgIdempotencyKey)
			.isEqualTo(refund.getRefundKey() + "-0");
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("운영자 환불이 보내기 직전 확인을 커밋한 뒤 답을 반영하기 전에 멈췄으면 1분 안에는 결제사를 부르지 않고, 1분 뒤에는 완료되며 결제사가 앞 요청을 처리했든 안 했든 그 환불의 취소는 하나다")
	@ParameterizedTest(name = "결제사가 앞 요청을 처리함={0}")
	@ValueSource(booleans = {true, false})
	void retry_whenStoppedAfterSendCheck_isBusyForOneMinuteThenCompletesWithOneCancel(boolean pgProcessed)
		throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, RefundReviewCode.UNSETTLED_TOO_LONG);
		LocalDateTime stoppedAt = now().minusSeconds(10);
		refundPersistence.moveLastRequestedAt(refund.getId(), stoppedAt);
		refundPersistence.overridePendingAnswer(refund.getId(), RefundPendingAnswer.NO_ANSWER);
		refundPersistence.overrideRetryStartedAt(refund.getId(), stoppedAt);
		if (pgProcessed) {
			pg.addPgCancel(base.pgPaymentKey(), refund.getRefundKey(), true, refund.getAmount());
		}

		JsonNode busy = retry(refund.getId());

		assertThat(busy.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(pg.refundLookupCalls()).isZero();
		assertThat(pg.cancelCalls()).isZero();

		clockOffset.updateAndGet(offset -> offset.plus(PAST_RETRY_STALE));
		JsonNode done = retry(refund.getId());

		assertThat(done.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::refundKey)
			.isEqualTo(refund.getRefundKey());
		List<String> sentKeys = pg.cancelRequests().stream().map(PgCancelRequest::pgIdempotencyKey).toList();
		assertThat(sentKeys).isEqualTo(pgProcessed ? List.of() : List.of(refund.getRefundKey() + "-0"));
	}

	@DisplayName("결제사 거절이었던 환불을 운영자 환불했는데 조회가 답을 받지 못하거나 인증에 실패하면 보내지 않고 완료되지 않음이 되고 환불 거절 사유가 비워지며, 마지막 답의 뜻은 거절로 남는다")
	@Test
	void retry_whenLookupUnansweredOrAuthFailed_staysPendingWithoutSend() throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, RefundReviewCode.PG_REFUND_REJECTED);
		refundPersistence.overrideManualReview(refund.getId(), RefundReviewCode.PG_REFUND_REJECTED, "환불이 거절되었습니다.");
		refundPersistence.moveLastRequestedAt(refund.getId(), now().minusHours(2));
		refundPersistence.overridePendingAnswer(refund.getId(), RefundPendingAnswer.REJECTED);
		pg.answerRefundLookup(unansweredLookup());

		JsonNode unanswered = retry(refund.getId());

		assertThat(unanswered.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(unanswered.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(unanswered.get("rejectReason").isNull()).isTrue();
		Refund afterUnanswered = refundOf(base);
		assertThat(afterUnanswered.getReviewCode()).isEqualTo(RefundReviewCode.PG_LOOKUP_UNANSWERED);
		assertThat(afterUnanswered.getPendingAnswer()).isEqualTo(RefundPendingAnswer.REJECTED);
		assertThat(afterUnanswered.getRetryStartedAt()).isNull();

		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), "UNAUTHORIZED_KEY", true, false));

		JsonNode authFailed = retry(refund.getId());

		assertThat(authFailed.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(authFailed.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		then(notificationPort).should().notifyPgAuthFailure(eq("UNAUTHORIZED_KEY"), any());
		assertThat(pg.cancelCalls()).isZero();
		assertThat(pgCancels(base)).isEmpty();
	}

	@DisplayName("조회에 이 환불 표시가 붙은 취소가 끝나지 않았거나 금액이 다르면 보내지 않고 진행 중과 완료되지 않음이다")
	@Test
	void retry_whenMarkedCancelNotDoneOrAmountDiffers_staysPendingWithoutSend() throws Exception {
		BaseOrder notDoneBase = baseOrder();
		Refund notDone = reviewRefundOf(notDoneBase, RefundReviewCode.UNSETTLED_TOO_LONG);
		pg.addPgCancel(notDoneBase.pgPaymentKey(), notDone.getRefundKey(), false, notDone.getAmount());
		BaseOrder mismatchBase = baseOrder();
		Refund mismatch = reviewRefundOf(mismatchBase, RefundReviewCode.UNSETTLED_TOO_LONG);
		pg.addPgCancel(mismatchBase.pgPaymentKey(), mismatch.getRefundKey(), true, mismatch.getAmount() - 1);

		JsonNode notDoneResult = retry(notDone.getId());
		JsonNode mismatchResult = retry(mismatch.getId());

		assertThat(notDoneResult.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(notDoneResult.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(refundOf(notDoneBase).getReviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_NOT_DONE);
		assertThat(mismatchResult.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(mismatchResult.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(refundOf(mismatchBase).getReviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH);
		assertThat(pg.cancelCalls()).isZero();
	}

	@DisplayName("이미 넘어가 있던 행은 마이그레이션이 채운 마지막 답의 뜻대로, 결제사가 처리하지 않았다고 답한 행은 새 키로, 답을 모르는 행은 같은 키로 보내 완료된다")
	@Test
	void retry_whenRowsAlreadyReviewed_sendsKeyByFilledAnswer() throws Exception {
		BaseOrder deadline = baseOrder();
		Refund deadlineRefund = reviewedLongAgo(deadline, RefundReviewCode.CANCEL_DEADLINE_EXPIRED,
			RefundPendingAnswer.REJECTED);
		BaseOrder exceeded = baseOrder();
		Refund exceededRefund = reviewedLongAgo(exceeded, RefundReviewCode.REFUNDABLE_AMOUNT_EXCEEDED,
			RefundPendingAnswer.CLAIMED_CANCELED);
		BaseOrder unsettled = baseOrder();
		Refund unsettledRefund = reviewedLongAgo(unsettled, RefundReviewCode.UNSETTLED_TOO_LONG, null);
		assertThat(listed(deadlineRefund.getId())).hasValueSatisfying(row -> {
			assertThat(row.get("reviewReason").asText()).isEqualTo("PG_REJECTED");
			assertThat(row.get("rejectReason").isNull()).isTrue();
		});

		assertThat(retry(deadlineRefund.getId()).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(retry(exceededRefund.getId()).get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(retry(unsettledRefund.getId()).get("refundStatus").asText()).isEqualTo("SUCCEEDED");

		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::pgIdempotencyKey).containsExactly(
			deadlineRefund.getRefundKey() + "-1",
			exceededRefund.getRefundKey() + "-1",
			unsettledRefund.getRefundKey() + "-0");
		assertThat(pgCancels(deadline)).hasSize(1);
		assertThat(pgCancels(exceeded)).hasSize(1);
		assertThat(pgCancels(unsettled)).hasSize(1);
	}

	@DisplayName("운영자 환불이 받은 금액이 다르다는 답과 앞 요청이 처리 중이라는 답은 완료되지 않음이고, 마지막 답의 뜻이 그 답대로 남는다")
	@Test
	void retry_whenAnsweredAmountMismatchOrInFlight_keepsAnswerMeaning() throws Exception {
		BaseOrder mismatchBase = baseOrder();
		Refund mismatch = reviewRefundOf(mismatchBase, RefundReviewCode.UNSETTLED_TOO_LONG);
		BaseOrder inFlightBase = baseOrder();
		Refund inFlight = reviewRefundOf(inFlightBase, RefundReviewCode.UNSETTLED_TOO_LONG);
		pg.answerCancel(request -> request.refundKey().equals(mismatch.getRefundKey())
			? CancelReply.answer(FakePaymentGateway.cancelAnswered(PgCancelAnswer.amountMismatch()))
			: CancelReply.transientAnswer(FakePaymentGateway.cancelError("IDEMPOTENT_REQUEST_PROCESSING",
				PgCancelAnswer.undetermined(RefundPendingAnswer.IN_FLIGHT), false)));

		JsonNode mismatchResult = retry(mismatch.getId());
		JsonNode inFlightResult = retry(inFlight.getId());

		assertThat(mismatchResult.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(mismatchResult.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		Refund afterMismatch = refundOf(mismatchBase);
		assertThat(afterMismatch.getReviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH);
		assertThat(afterMismatch.getPendingAnswer()).isEqualTo(RefundPendingAnswer.ANSWER_MISMATCH);
		assertThat(inFlightResult.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(inFlightResult.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		Refund afterInFlight = refundOf(inFlightBase);
		assertThat(afterInFlight.getReviewCode()).isEqualTo(RefundReviewCode.PG_CANCEL_UNDETERMINED);
		assertThat(afterInFlight.getPendingAnswer()).isEqualTo(RefundPendingAnswer.IN_FLIGHT);
		assertThat(afterInFlight.getRetryStartedAt()).isNull();
	}

	@DisplayName("승인 서킷이 열려 있어도 운영자 환불은 운영자 요청 출처로 결제사를 조회하고 취소한다")
	@Test
	void retry_whenApprovalCircuitOpen_stillCallsPg() throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, RefundReviewCode.UNSETTLED_TOO_LONG);
		circuit.open();

		JsonNode result = retry(refund.getId());

		assertThat(result.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.refundLookupSources()).containsExactly(PgCallSource.ADMIN_REQUEST);
		assertThat(pg.cancelSources()).containsExactly(PgCallSource.ADMIN_REQUEST);
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("조회한 뒤 보내기 전에 상점관리자 취소가 끼어들면 결제사가 잔액이 다르다고 거절해 이 환불의 취소가 없고 진행 중이며, 다음 운영자 환불은 서버가 보내지 않은 취소를 보고 보내지 않는다")
	@Test
	void retry_whenMerchantCancelInterleaves_isRejectedAndNextRetryDoesNotSend() throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, items(line(base.appleItemId(), 1)), RefundReviewCode.UNSETTLED_TOO_LONG);
		pg.beforeNextCancel(() -> pg.addPgCancel(base.pgPaymentKey(), null, true, 1_000));

		JsonNode first = retry(refund.getId());

		assertThat(first.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(first.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(pg.cancelRequests()).singleElement().extracting(PgCancelRequest::refundableAmount)
			.isEqualTo((long)APPROVED_AMOUNT);
		assertThat(pgCancels(base)).singleElement().extracting(FakePgCancel::refundKey).isNull();
		assertThat(refundOf(base).getPendingAnswer()).isEqualTo(RefundPendingAnswer.CLAIMED_CANCELED);
		assertThat(listed(refund.getId())).isPresent();

		clockOffset.updateAndGet(offset -> offset.plus(PAST_SEND_GRACE));
		JsonNode next = retry(refund.getId());

		assertThat(next.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(next.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(refundOf(base).getReviewCode()).isEqualTo(RefundReviewCode.FOREIGN_CANCEL_EXISTS);
		assertThat(pg.cancelCalls()).isEqualTo(1);
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("조회한 뒤 보내기 전에 같은 결제의 다른 환불을 서버가 보낸 취소가 끼어들면 거절돼 진행 중이고, 90초 안에는 보내지 않으며 90초 뒤에는 새 키와 새 잔액으로 보내 완료된다")
	@Test
	void retry_whenServerCancelOfOtherRefundInterleaves_resendsWithNewKeyAfterGrace() throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, items(line(base.appleItemId(), 1)), RefundReviewCode.UNSETTLED_TOO_LONG);
		pg.beforeNextCancel(() -> pg.addPgCancel(base.pgPaymentKey(), OTHER_REFUND_KEY, true, APPLE_UNIT_PRICE));

		JsonNode first = retry(refund.getId());

		assertThat(first.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(first.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(pgCancels(base)).extracting(FakePgCancel::refundKey).containsExactly(OTHER_REFUND_KEY);

		JsonNode tooSoon = retry(refund.getId());

		assertThat(tooSoon.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(pg.cancelCalls()).isEqualTo(1);

		clockOffset.updateAndGet(offset -> offset.plus(PAST_SEND_GRACE));
		JsonNode done = retry(refund.getId());

		assertThat(done.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pg.cancelRequests()).extracting(PgCancelRequest::pgIdempotencyKey, PgCancelRequest::refundableAmount)
			.containsExactly(
				tuple(refund.getRefundKey() + "-0", (long)APPROVED_AMOUNT),
				tuple(refund.getRefundKey() + "-1",
					(long)(APPROVED_AMOUNT - APPLE_UNIT_PRICE)));
		assertThat(pgCancels(base)).extracting(FakePgCancel::refundKey)
			.containsExactly(OTHER_REFUND_KEY, refund.getRefundKey());
	}

	@DisplayName("보내기 직전 확인 뒤 호출 기록을 남기지 못하면 결제사를 부르지 않고 집기를 놓아 진행 중을 돌려준다")
	@Test
	void retry_whenCallLogFails_releasesWithoutCallingPg() throws Exception {
		BaseOrder base = baseOrder();
		Refund refund = reviewRefundOf(base, RefundReviewCode.UNSETTLED_TOO_LONG);
		willThrow(new IllegalStateException("호출 기록 실패"))
			.given(pgCallLogService).startRefundCall(any(), any(), any(), any());

		JsonNode result = retry(refund.getId());

		assertThat(result.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(result.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
		assertThat(pg.cancelCalls()).isZero();
		Refund after = refundOf(base);
		assertThat(after.getRetryStartedAt()).isNull();
		assertThat(after.getPendingAnswer()).isEqualTo(RefundPendingAnswer.NO_ANSWER);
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

	/** 그 시간 동안 배치를 돌려도 결제사 조회와 취소가 늘지 않는다 */
	private void assertNoPgCallsDuring(Duration duration) {
		int lookupCalls = pg.refundLookupCalls();
		int cancelCalls = pg.cancelCalls();
		roundsFor(duration);
		assertThat(pg.refundLookupCalls()).isEqualTo(lookupCalls);
		assertThat(pg.cancelCalls()).isEqualTo(cancelCalls);
	}

	/** 결제사가 답하지 않는 동안 1시간이 지나 운영자 환불 대상으로 넘어간 환불. 돌려줄 때는 결제사가 회복돼 있다 */
	private Refund handOverAfterOutage(BaseOrder base, String idempotencyKey, String body) throws Exception {
		pg.answerCancel(CancelReply.lostBeforeArrival());
		pg.answerRefundLookup(unansweredLookup());
		assertThat(accepted(base, idempotencyKey, body).get("refundStatus").asText()).isEqualTo("PENDING");
		roundsFor(Duration.ofMinutes(61));
		Refund refund = refundOf(base);
		assertThat(refund.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);
		pg.answerCancel(CancelReply.process());
		pg.answerRefundLookup((PgRefundLookupResult)null);
		return refund;
	}

	/** 결제사에 보내지 않고 접수한 환불. 서킷이 막아 회원 취소 흐름이 보내지 않는다 */
	private Refund acceptedWithoutSend(BaseOrder base, String body) throws Exception {
		circuit.open();
		accepted(base, "not-sent-" + base.orderId(), body);
		circuit.close();
		return refundOf(base);
	}

	private Refund acceptedWithoutSend(BaseOrder base) throws Exception {
		return acceptedWithoutSend(base, null);
	}

	/** 결제사에 보낸 적 없는 운영자 환불 대상 */
	private Refund reviewRefundOf(BaseOrder base, String body, RefundReviewCode reviewCode) throws Exception {
		Refund refund = acceptedWithoutSend(base, body);
		refundPersistence.overrideManualReview(refund.getId(), reviewCode);
		return refundOf(base);
	}

	private Refund reviewRefundOf(BaseOrder base, RefundReviewCode reviewCode) throws Exception {
		return reviewRefundOf(base, null, reviewCode);
	}

	/** 오래전에 보낸 뒤 넘어가 있던 운영자 환불 대상 */
	private Refund reviewedLongAgo(BaseOrder base, RefundReviewCode reviewCode, RefundPendingAnswer pendingAnswer)
		throws Exception {
		Refund refund = reviewRefundOf(base, reviewCode);
		refundPersistence.moveLastRequestedAt(refund.getId(), now().minusHours(2));
		refundPersistence.overridePendingAnswer(refund.getId(), pendingAnswer);
		return refundOf(base);
	}

	private void assertUnchanged(Refund before, BaseOrder base) {
		Refund after = refundOf(base);
		assertThat(after.getVersion()).isEqualTo(before.getVersion());
		assertThat(after.getStatus()).isEqualTo(before.getStatus());
		assertThat(after.getRetryStartedAt()).isNull();
		assertThat(pg.refundLookupCalls()).isZero();
		assertThat(pg.cancelCalls()).isZero();
		assertThat(pgCancels(base)).isEmpty();
	}

	private static PgRefundLookupResult unansweredLookup() {
		return new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true);
	}

	private LocalDateTime now() {
		return LocalDateTime.now(clock);
	}

	private JsonNode retry(Long refundId) throws Exception {
		MockHttpServletResponse response = perform(ADMIN_TOKEN, String.valueOf(refundId));
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
		JsonNode json = objectMapper.readTree(response.getContentAsString());
		assertThat(json.get("code").asText()).isEqualTo("SUCCESS");
		return json.get("data");
	}

	private MockHttpServletResponse perform(String token, String refundId) throws Exception {
		MockHttpServletRequestBuilder request = post("/admin/refunds/" + refundId + "/retry");
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return mockMvc.perform(request).andReturn().getResponse();
	}

	private String code(MockHttpServletResponse response) throws Exception {
		return objectMapper.readTree(response.getContentAsString()).get("code").asText();
	}

	/** 운영자 환불 대상 목록 1쪽에서 그 환불의 줄 */
	private Optional<JsonNode> listed(Long refundId) throws Exception {
		MockHttpServletResponse response = mockMvc.perform(
			get("/admin/refunds").header("Authorization", "Bearer " + ADMIN_TOKEN)).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
		JsonNode refunds = objectMapper.readTree(response.getContentAsString()).get("data").get("refunds");
		return StreamSupport.stream(refunds.spliterator(), false)
			.filter(row -> row.get("refundId").asLong() == refundId)
			.findFirst();
	}

	private JsonNode accepted(BaseOrder base, String idempotencyKey, String body) throws Exception {
		MockHttpServletRequestBuilder request = post("/orders/" + base.orderId() + "/cancel")
			.header("Authorization", "Bearer " + TOKEN_PREFIX + base.memberId())
			.header("Idempotency-Key", idempotencyKey);
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
		JsonNode json = objectMapper.readTree(response.getContentAsString());
		assertThat(json.get("code").asText()).isEqualTo("SUCCESS");
		return json.get("data");
	}

	/** 주문 상세의 취소 환불 */
	private JsonNode orderCancelRefund(BaseOrder base) throws Exception {
		MockHttpServletResponse response = mockMvc.perform(get("/orders/" + base.orderId())
			.header("Authorization", "Bearer " + TOKEN_PREFIX + base.memberId())).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
		return objectMapper.readTree(response.getContentAsString()).get("data").get("cancelRefund");
	}

	private static String items(String... lines) {
		return "{\"items\": [" + String.join(", ", lines) + "]}";
	}

	private static String line(Long orderItemId, int quantity) {
		return "{\"orderItemId\": " + orderItemId + ", \"quantity\": " + quantity + "}";
	}

	private Refund refundOf(BaseOrder base) {
		List<Refund> refunds = refundPersistence.findAll().stream()
			.filter(refund -> refund.getPaymentId().equals(base.paymentId()))
			.toList();
		assertThat(refunds).hasSize(1);
		return refunds.get(0);
	}

	private List<FakePgCancel> pgCancels(BaseOrder base) {
		return pg.pgCancels(base.pgPaymentKey());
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

		String pgPaymentKey = "pg-payment-retry-" + suffix;
		Payment payment = Payment.start(savedOrder.getId(), memberId, PaymentPg.TOSSPAYMENTS,
			"PK-retry-" + suffix, "idem-retry-" + suffix, APPROVED_AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(PgApproval.of(
			payment.getPaymentNumber(), pgPaymentKey, APPROVED_AMOUNT, PgMethod.CARD, "pg-tx-retry-" + suffix));
		Payment savedPayment = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);

		return new BaseOrder(memberId, savedOrder.getId(), savedPayment.getId(), pgPaymentKey,
			savedOrder.getOrderItems().get(0).getId());
	}

	/** 1,000만 원짜리 상품 세 종류를 99개씩 카드로 결제한 주문. 주문 금액이 int 상한을 넘고 재고는 0이다 */
	private BaseOrder largeOrder() {
		int suffix = ++uniqueSuffix;
		Long memberId = memberPersistence.save(member()).getId();
		List<OrderLine> lines = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			Product product = productPersistence.save(product(10_000_000));
			stockPersistence.save(Stock.create(product.getId(), 0));
			lines.add(OrderFixture.line(product.getId(), 99, 10_000_000));
		}
		Order order = directOrder(memberId, lines.toArray(OrderLine[]::new));
		order.completePayment();
		Order savedOrder = orderPersistence.saveAndFlush(order);

		String pgPaymentKey = "pg-payment-retry-large-" + suffix;
		Payment payment = Payment.start(savedOrder.getId(), memberId, PaymentPg.TOSSPAYMENTS,
			"PK-retry-large-" + suffix, "idem-retry-large-" + suffix, LARGE_TOTAL);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		payment.succeed(PgApproval.of(
			payment.getPaymentNumber(), pgPaymentKey, LARGE_TOTAL, PgMethod.CARD, "pg-tx-retry-large-" + suffix));
		Payment savedPayment = paymentPersistence.save(payment);
		pg.registerPayment(pgPaymentKey, LARGE_TOTAL);

		return new BaseOrder(memberId, savedOrder.getId(), savedPayment.getId(), pgPaymentKey,
			savedOrder.getOrderItems().get(0).getId());
	}

	/**
	 * 결제 전 주문의 결제 시도에 승인이 늦게 드러나 받아들이지 않은 시도. 그 승인 금액 전부의 시스템 환불이 접수돼 있다.
	 */
	private RejectedAttempt rejectedAttempt() {
		int suffix = ++uniqueSuffix;
		String pgPaymentKey = "pg-payment-retry-rejected-" + suffix;
		Long memberId = memberPersistence.save(member()).getId();
		Long orderId = orderPersistence.saveAndFlush(
			directOrder(memberId, OrderFixture.line(1L, 1, Math.toIntExact(APPROVED_AMOUNT)))).getId();
		Payment payment = paymentPersistence.save(Payment.start(orderId, memberId,
			PaymentPg.TOSSPAYMENTS, "PK-retry-rejected-" + suffix, "idem-retry-rejected-" + suffix, APPROVED_AMOUNT));
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		Optional<Refund> refund = payment.reject(PaymentCloseCode.ATTEMPT_NOT_PENDING, PgApproval.of(
			payment.getPaymentNumber(), pgPaymentKey, APPROVED_AMOUNT, PgMethod.CARD, "pg-tx-retry-rejected-" + suffix));
		paymentPersistence.save(payment);
		refundPersistence.save(refund.orElseThrow());
		pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);
		return new RejectedAttempt(payment.getId(), pgPaymentKey);
	}

	private Member member() {
		return Member.createUser(
			MemberEmail.from("retry-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com"),
			"password123", MemberUsername.from("u-" + UUID.randomUUID().toString().substring(0, 5)));
	}

	private Product product(int price) {
		return Product.create("상품-" + UUID.randomUUID().toString().substring(0, 6),
			price, null, null, ProductStatus.ON_SALE);
	}

	record RejectedAttempt(Long paymentId, String pgPaymentKey) {
	}

	record BaseOrder(Long memberId, Long orderId, Long paymentId, String pgPaymentKey, Long appleItemId) {
	}
}
