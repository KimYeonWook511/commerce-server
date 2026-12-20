package com.commerce.order.presentation.http;

import static com.commerce.payment.application.port.FakePaymentGateway.approveNoAnswer;
import static com.commerce.payment.application.port.FakePaymentGateway.approved;
import static com.commerce.payment.application.port.FakePaymentGateway.declined;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupApproved;
import static com.commerce.payment.application.port.FakePaymentGateway.lookupNotApprovable;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

import com.commerce.cart.infrastructure.persistence.support.CartPersistenceTestSupport;
import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.order.application.service.ExpireOrderService;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.infrastructure.persistence.support.OutboxPersistenceTestSupport;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.application.usecase.DispatchRefundUseCase;
import com.commerce.payment.application.usecase.HandOverOverdueRefundUseCase;
import com.commerce.payment.application.usecase.ReconcilePaymentUseCase;
import com.commerce.payment.application.usecase.ReconcileRefundUseCase;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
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
 * 주문 내역 목록과 주문 상세를 실제 애플리케이션과 DB 위에서 HTTP로 보낸다. 결제 시도의 상태는 테스트용 결제사의 승인
 * 답과 결제 키 조회 답으로 만들고, 환불의 완료와 운영자 환불 대상은 환불 배치와 운영자 환불을 직접 불러 만든다. 시계는
 * 실제 시각에 테스트가 옮긴 만큼을 더해 결제 기한을 넘긴다.
 *
 * <p>"보이지 않는다"는 목록을 끝까지 읽어도 없고 주문 상세가 없는 주문과 같은 응답이라는 뜻이다.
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
	StockPersistenceTestSupport.class,
	CartPersistenceTestSupport.class,
	OutboxPersistenceTestSupport.class
})
class OrderHistoryApiIntegrationTest {

	private static final String TOKEN_PREFIX = "member-";
	private static final String ADMIN_TOKEN = "admin";
	private static final int APPLE_PRICE = 10_000;
	private static final int PEAR_PRICE = 3_000;
	private static final int STOCK = 100;
	/** 결제 기한 60분을 넘기는 시간 */
	private static final Duration PAST_DEADLINE = Duration.ofMinutes(61);
	/** 환불 배치 차례 사이의 쉼보다 조금 긴 시간 */
	private static final Duration ROUND_DELAY = Duration.ofSeconds(11);

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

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
	private PgAuthFailureAlert pgAuthFailureAlert;

	@Autowired
	private ExpireOrderService expireOrderService;

	@Autowired
	private ReconcilePaymentUseCase reconcilePaymentUseCase;

	@Autowired
	private DispatchRefundUseCase dispatchRefundUseCase;

	@Autowired
	private ReconcileRefundUseCase reconcileRefundUseCase;

	@Autowired
	private HandOverOverdueRefundUseCase handOverOverdueRefundUseCase;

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

	@Autowired
	private CartPersistenceTestSupport cartPersistence;

	@Autowired
	private OutboxPersistenceTestSupport outboxPersistence;

	private FakePaymentGateway pg;
	private FakePgCallGuard circuit;
	private final AtomicReference<Duration> clockOffset = new AtomicReference<>(Duration.ZERO);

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
		// 토큰 "member-<회원 번호>"를 그 회원의 로그인으로, "admin"을 운영자 로그인으로 받는다.
		willAnswer(invocation -> {
			String token = invocation.getArgument(0);
			if (ADMIN_TOKEN.equals(token)) {
				return new AuthenticationContext(1L, Role.ROLE_ADMIN);
			}
			return new AuthenticationContext(
				Long.parseLong(token.substring(TOKEN_PREFIX.length())), Role.ROLE_USER);
		}).given(tokenValidator).validate(anyString());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence, cartPersistence,
			memberPersistence, productPersistence, orderPersistence, stockPersistence, outboxPersistence
		);
	}

	// ── 결제 완료와 응답 필드 ─────────────────────────────────────

	@DisplayName("결제가 완료된 주문은 결제 완료로 보이고 주문 번호, 시간대가 붙은 주문한 때, 첫 품목의 상품 이름, 품목 수, 주문 금액이 있다")
	@Test
	void list_whenPaid_showsPaidWithOrderFields() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		Long pear = product("배", PEAR_PRICE);
		long orderId = order(memberId, APPLE_PRICE * 2 + PEAR_PRICE, item(apple, 2), item(pear, 1));
		pay(memberId, orderId);

		JsonNode entry = onlyEntry(memberId);

		assertThat(entry.get("orderId").asLong()).isEqualTo(orderId);
		assertThat(entry.get("historyStatus").asText()).isEqualTo("PAID");
		assertThat(entry.get("productName").asText()).isEqualTo("사과");
		assertThat(entry.get("itemCount").asInt()).isEqualTo(2);
		assertThat(entry.get("totalPrice").asLong()).isEqualTo(APPLE_PRICE * 2 + PEAR_PRICE);
		OffsetDateTime orderedAt = OffsetDateTime.parse(entry.get("orderedAt").asText());
		LocalDateTime createdAt = orderPersistence.findById(orderId).orElseThrow().getCreatedAt();
		assertThat(orderedAt.toLocalDateTime()).isEqualTo(createdAt.truncatedTo(ChronoUnit.SECONDS));
		assertThat(orderedAt.getOffset()).isEqualTo(ZoneId.systemDefault().getRules().getOffset(createdAt));
		assertThat(entry.get("cancelRefund").isNull()).isTrue();
		assertThat(entry.get("rejectedRefund").isNull()).isTrue();
		assertSameAsDetail(memberId, entry);
	}

	// ── 보이지 않는 주문 ─────────────────────────────────────────

	@DisplayName("결제를 시작하지 않았거나 결제 대기·실패·중단 시도뿐인 주문은 그대로일 때도, 주문 만료나 기존 주문 포기로 취소된 뒤에도 보이지 않는다")
	@ParameterizedTest(name = "{0}, {1}")
	@CsvSource({
		"결제 시작 안 함, 그대로", "결제 시작 안 함, 주문 만료", "결제 시작 안 함, 기존 주문 포기",
		"결제 대기, 그대로", "결제 대기, 주문 만료", "결제 대기, 기존 주문 포기",
		"실패, 그대로", "실패, 주문 만료", "실패, 기존 주문 포기",
		"중단, 그대로", "중단, 주문 만료", "중단, 기존 주문 포기"
	})
	void list_whenNoVisibleAttempt_hidesOrder(String attempt, String ending) throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		switch (attempt) {
			case "결제 대기" -> start(memberId, orderId);
			case "실패" -> declinedAttempt(memberId, orderId);
			case "중단" -> abortedAttempt(memberId, orderId);
			default -> {
			}
		}
		switch (ending) {
			case "주문 만료" -> expire(orderId);
			case "기존 주문 포기" -> abandon(memberId, orderId);
			default -> {
			}
		}

		assertHidden(memberId, orderId);
	}

	// ── 확인 중 ──────────────────────────────────────────────────

	@DisplayName("확인 중인 시도가 있으면 앞에 실패·중단·받아들이지 않음 시도가 있어도 확인 중이다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"실패", "중단", "받아들이지 않음"})
	void list_whenPendingAfterEndedAttempt_showsPending(String earlier) throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		switch (earlier) {
			case "실패" -> declinedAttempt(memberId, orderId);
			case "중단" -> abortedAttempt(memberId, orderId);
			default -> rejectedAttempt(memberId, orderId);
		}
		pendingAttempt(memberId, orderId);

		JsonNode entry = onlyEntry(memberId);

		assertThat(entry.get("historyStatus").asText()).isEqualTo("PENDING");
		assertSameAsDetail(memberId, entry);
	}

	@DisplayName("확인 중인 시도가 있으면 결제 기한이 지났어도 확인 중이다")
	@Test
	void list_whenPendingPastDeadline_showsPending() throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		pendingAttempt(memberId, orderId);
		clockOffset.updateAndGet(offset -> offset.plus(PAST_DEADLINE));

		JsonNode entry = onlyEntry(memberId);

		assertThat(entry.get("historyStatus").asText()).isEqualTo("PENDING");
		assertSameAsDetail(memberId, entry);
	}

	@DisplayName("확인 중이던 결제가 완료로 확정되면 결제 완료, 받아들이지 않음으로 확정되면 결제 불성립이다")
	@ParameterizedTest(name = "{0}")
	@CsvSource({"CARD, PAID", "OTHER, REJECTED"})
	void list_whenPendingResolvedByLookup_followsResult(PgMethod method, String expected) throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		String paymentNumber = pendingAttempt(memberId, orderId);

		resolveByLookup(lookupApproved(paymentNumber, pgPaymentKey(paymentNumber), APPLE_PRICE, method, false));

		JsonNode entry = onlyEntry(memberId);
		assertThat(entry.get("historyStatus").asText()).isEqualTo(expected);
		assertSameAsDetail(memberId, entry);
	}

	@DisplayName("확인 중이던 결제가 실패로 확정되면 받아들이지 않음 시도가 없을 때 보이지 않고, 있을 때 결제 불성립이다")
	@ParameterizedTest(name = "앞의 받아들이지 않음 시도 {0}")
	@ValueSource(booleans = {false, true})
	void list_whenPendingFailsByLookup_hidesOrShowsRejected(boolean withRejected) throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		if (withRejected) {
			rejectedAttempt(memberId, orderId);
		}
		String paymentNumber = pendingAttempt(memberId, orderId);

		resolveByLookup(lookupNotApprovable(paymentNumber, APPLE_PRICE, "결제 만료"));

		if (withRejected) {
			assertThat(onlyEntry(memberId).get("historyStatus").asText()).isEqualTo("REJECTED");
		} else {
			assertHidden(memberId, orderId);
		}
	}

	// ── 취소 ─────────────────────────────────────────────────────

	@DisplayName("일부 취소 응답 뒤 결제 완료로 남고 취소된 수량이 늘며, 남은 수량을 모두 취소하면 전부 취소다")
	@Test
	void list_whenPartlyThenFullyCancelled_showsPaidThenCanceled() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		Long pear = product("배", PEAR_PRICE);
		long orderId = order(memberId, APPLE_PRICE * 2 + PEAR_PRICE, item(apple, 2), item(pear, 1));
		pay(memberId, orderId);
		List<Long> itemIds = orderPersistence.findItemIds(orderId);

		cancel(memberId, orderId, items(line(itemIds.get(0), 1)));
		JsonNode partly = detail(memberId, orderId);
		cancel(memberId, orderId, items(line(itemIds.get(0), 1), line(itemIds.get(1), 1)));
		JsonNode fully = detail(memberId, orderId);

		assertThat(partly.get("historyStatus").asText()).isEqualTo("PAID");
		assertThat(partly.get("items").get(0).get("cancelledQuantity").asInt()).isEqualTo(1);
		assertThat(partly.get("items").get(1).get("cancelledQuantity").asInt()).isZero();
		assertThat(partly.get("cancelRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE);
		assertThat(onlyEntry(memberId).get("historyStatus").asText()).isEqualTo("CANCELED");
		assertThat(fully.get("historyStatus").asText()).isEqualTo("CANCELED");
		assertThat(fully.get("items").get(0).get("cancelledQuantity").asInt()).isEqualTo(2);
		assertThat(fully.get("items").get(1).get("cancelledQuantity").asInt()).isEqualTo(1);
		assertThat(fully.get("cancelRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE * 2 + PEAR_PRICE);
	}

	@DisplayName("품목을 싣지 않은 취소 응답 뒤 목록과 주문 상세가 전부 취소이고 모든 품목이 취소돼 있다")
	@Test
	void list_whenCancelledWithoutItems_showsCanceled() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		Long pear = product("배", PEAR_PRICE);
		long orderId = order(memberId, APPLE_PRICE * 2 + PEAR_PRICE, item(apple, 2), item(pear, 1));
		pay(memberId, orderId);

		cancel(memberId, orderId, null);

		JsonNode entry = onlyEntry(memberId);
		JsonNode detail = assertSameAsDetail(memberId, entry);
		assertThat(entry.get("historyStatus").asText()).isEqualTo("CANCELED");
		assertThat(entry.get("cancelRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE * 2 + PEAR_PRICE);
		assertThat(entry.get("cancelRefund").get("status").asText()).isEqualTo("SUCCEEDED");
		assertThat(detail.get("items")).allSatisfy(
			item -> assertThat(item.get("cancelledQuantity").asInt()).isEqualTo(item.get("quantity").asInt()));
	}

	@DisplayName("int 상한을 넘는 주문은 목록과 주문 상세의 주문 금액이 그 합계이고, 모두 취소한 뒤 취소 환불 금액도 그 합계다")
	@Test
	void list_whenTotalExceedsInt_showsFullAmounts() throws Exception {
		Long memberId = member();
		Long first = product("첫째", 10_000_000);
		Long second = product("둘째", 10_000_000);
		Long third = product("셋째", 10_000_000);
		long orderId = order(memberId, 2_970_000_000L, item(first, 99), item(second, 99), item(third, 99));
		pay(memberId, orderId);

		JsonNode paid = onlyEntry(memberId);
		assertSameAsDetail(memberId, paid);
		cancel(memberId, orderId, null);
		JsonNode canceled = onlyEntry(memberId);
		assertSameAsDetail(memberId, canceled);

		assertThat(paid.get("totalPrice").asLong()).isEqualTo(2_970_000_000L);
		assertThat(canceled.get("totalPrice").asLong()).isEqualTo(2_970_000_000L);
		assertThat(canceled.get("cancelRefund").get("amount").asLong()).isEqualTo(2_970_000_000L);
		assertThat(canceled.get("cancelRefund").get("status").asText()).isEqualTo("SUCCEEDED");
	}

	// ── 결제 불성립 ──────────────────────────────────────────────

	@DisplayName("받아들이지 않음 시도가 있고 완료·확인 중이 없으면 뒤 시도가 어떻게 끝났든, 주문이 취소됐든 결제 불성립이다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"그대로", "뒤 시도 실패", "뒤 시도 중단", "뒤 시도 결제 대기", "주문 만료", "기존 주문 포기"})
	void list_whenRejectedWithoutPaidOrPending_showsRejected(String after) throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		rejectedAttempt(memberId, orderId);
		switch (after) {
			case "뒤 시도 실패" -> declinedAttempt(memberId, orderId);
			case "뒤 시도 중단" -> abortedAttempt(memberId, orderId);
			case "뒤 시도 결제 대기" -> start(memberId, orderId);
			case "주문 만료" -> expire(orderId);
			case "기존 주문 포기" -> abandon(memberId, orderId);
			default -> {
			}
		}

		JsonNode entry = onlyEntry(memberId);

		assertThat(entry.get("historyStatus").asText()).isEqualTo("REJECTED");
		assertThat(entry.get("rejectedRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE);
		assertThat(entry.get("cancelRefund").isNull()).isTrue();
		assertSameAsDetail(memberId, entry);
	}

	@DisplayName("실패·중단으로 끝나 보이지 않던 시도에서 승인이 드러나 받아들이지 않음이 되면 결제 불성립이고 불성립 환불이 그 승인 금액이다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"실패", "중단"})
	void list_whenApprovalRevealedOnEndedAttempt_showsRejected(String ended) throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		String endedNumber = "실패".equals(ended)
			? declinedAttempt(memberId, orderId)
			: abortedAttempt(memberId, orderId);
		pendingAttempt(memberId, orderId);
		assertThat(onlyEntry(memberId).get("historyStatus").asText()).isEqualTo("PENDING");

		resolveByLookup(lookupApproved(endedNumber, "pk-" + endedNumber, APPLE_PRICE, PgMethod.CARD, false));

		JsonNode entry = onlyEntry(memberId);
		assertThat(entry.get("historyStatus").asText()).isEqualTo("REJECTED");
		assertThat(entry.get("rejectedRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE);
		assertThat(entry.get("rejectedRefund").get("status").asText()).isEqualTo("PENDING");
		assertSameAsDetail(memberId, entry);
	}

	// ── 환불 요약 ────────────────────────────────────────────────

	@DisplayName("일부 취소를 두 번 하면 취소 환불이 두 환불 금액의 합이고, 하나만 완료면 진행 중, 둘 다 완료면 완료다. 취소하지 않은 주문에는 취소 환불이 없다")
	@Test
	void list_whenTwoPartialCancels_summarizesCancelRefund() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		Long pear = product("배", PEAR_PRICE);
		long orderId = order(memberId, APPLE_PRICE * 2 + PEAR_PRICE, item(apple, 2), item(pear, 1));
		pay(memberId, orderId);
		assertThat(onlyEntry(memberId).get("cancelRefund").isNull()).isTrue();
		List<Long> itemIds = orderPersistence.findItemIds(orderId);

		cancel(memberId, orderId, items(line(itemIds.get(0), 1)));
		// 결제사에 보내지 못하게 막아 두 번째 환불은 접수만 된다.
		circuit.open();
		cancel(memberId, orderId, items(line(itemIds.get(1), 1)));
		circuit.close();
		JsonNode oneDone = onlyEntry(memberId);
		rounds(1);
		JsonNode bothDone = onlyEntry(memberId);

		assertThat(oneDone.get("historyStatus").asText()).isEqualTo("PAID");
		assertThat(oneDone.get("cancelRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE + PEAR_PRICE);
		assertThat(oneDone.get("cancelRefund").get("status").asText()).isEqualTo("PENDING");
		assertThat(bothDone.get("cancelRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE + PEAR_PRICE);
		assertThat(bothDone.get("cancelRefund").get("status").asText()).isEqualTo("SUCCEEDED");
		assertSameAsDetail(memberId, bothDone);
	}

	@DisplayName("시도 둘이 받아들이지 않음이 되면 불성립 환불이 두 승인 금액의 합이고 하나라도 완료가 아니면 진행 중, 모두 완료면 완료다")
	@Test
	void list_whenTwoRejectedAttempts_summarizesRejectedRefund() throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		rejectedAttempt(memberId, orderId);
		rejectedAttempt(memberId, orderId);

		JsonNode pending = onlyEntry(memberId);
		rounds(1);
		JsonNode completed = onlyEntry(memberId);

		assertThat(pending.get("rejectedRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE * 2);
		assertThat(pending.get("rejectedRefund").get("status").asText()).isEqualTo("PENDING");
		assertThat(completed.get("rejectedRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE * 2);
		assertThat(completed.get("rejectedRefund").get("status").asText()).isEqualTo("SUCCEEDED");
		assertSameAsDetail(memberId, completed);
	}

	@DisplayName("받아들이지 않음 뒤 다시 결제해 완료하고 일부 취소하면 결제 완료이고 취소 환불과 불성립 환불이 따로 있다")
	@Test
	void list_whenRejectedThenPaidAndPartlyCancelled_keepsRefundsApart() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		long orderId = order(memberId, APPLE_PRICE * 2, item(apple, 2));
		rejectedAttempt(memberId, orderId);
		pay(memberId, orderId);

		cancel(memberId, orderId, items(line(orderPersistence.findItemIds(orderId).getFirst(), 1)));

		JsonNode entry = onlyEntry(memberId);
		assertThat(entry.get("historyStatus").asText()).isEqualTo("PAID");
		assertThat(entry.get("cancelRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE);
		assertThat(entry.get("rejectedRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE * 2);
		assertSameAsDetail(memberId, entry);
	}

	@DisplayName("받아들이지 않음 뒤 다시 결제한 시도가 확인 중이거나, 완료 뒤 모두 취소했어도 불성립 환불이 그대로 있다")
	@ParameterizedTest(name = "{0}")
	@CsvSource({"확인 중, PENDING", "모두 취소, CANCELED"})
	void list_whenRejectedThenRetried_keepsRejectedRefund(String retried, String expected) throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		rejectedAttempt(memberId, orderId);
		if ("확인 중".equals(retried)) {
			pendingAttempt(memberId, orderId);
		} else {
			pay(memberId, orderId);
			cancel(memberId, orderId, null);
		}

		JsonNode entry = onlyEntry(memberId);

		assertThat(entry.get("historyStatus").asText()).isEqualTo(expected);
		assertThat(entry.get("rejectedRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE);
		if ("모두 취소".equals(retried)) {
			assertThat(entry.get("cancelRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE);
		} else {
			assertThat(entry.get("cancelRefund").isNull()).isTrue();
		}
		assertSameAsDetail(memberId, entry);
	}

	@DisplayName("운영자 환불 대상인 환불이 든 취소 환불은 진행 중이고, 운영자 환불로 완료되면 다음 조회부터 완료다")
	@Test
	void list_whenRefundHandedOverThenRetried_showsPendingThenSucceeded() throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		pay(memberId, orderId);
		pg.answerCancel(CancelReply.lostBeforeArrival());
		pg.answerRefundLookup(new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true));
		cancel(memberId, orderId, null);
		roundsFor(Duration.ofMinutes(61));
		Refund handedOver = refundPersistence.findAll().getFirst();
		assertThat(handedOver.getStatus()).isEqualTo(RefundStatus.MANUAL_REVIEW);

		JsonNode beforeRetry = onlyEntry(memberId);
		pg.answerCancel(CancelReply.process());
		pg.answerRefundLookup((PgRefundLookupResult)null);
		retryRefund(handedOver.getId());
		JsonNode afterRetry = onlyEntry(memberId);

		assertThat(beforeRetry.get("cancelRefund").get("status").asText()).isEqualTo("PENDING");
		assertThat(afterRetry.get("cancelRefund").get("status").asText()).isEqualTo("SUCCEEDED");
		assertThat(afterRetry.get("cancelRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE);
		assertSameAsDetail(memberId, afterRetry);
	}

	// ── 상품 ─────────────────────────────────────────────────────

	@DisplayName("주문 뒤 상품 이름이 바뀌면 바뀐 이름이, 판매 중지·삭제되면 그 이름이 보이고 단가와 주문 금액은 주문할 때의 값이다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"이름 변경", "가격 변경", "판매 중지", "삭제"})
	void list_whenProductChangedAfterOrder_showsCurrentNameAndOrderedPrice(String change) throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		long orderId = order(memberId, APPLE_PRICE * 2, item(apple, 2));
		pay(memberId, orderId);
		Product product = productPersistence.findById(apple).orElseThrow();
		switch (change) {
			case "이름 변경" -> product.update("새 사과", APPLE_PRICE, null, null, ProductStatus.ON_SALE);
			case "가격 변경" -> product.update("사과", APPLE_PRICE * 3, null, null, ProductStatus.ON_SALE);
			case "판매 중지" -> product.update("사과", APPLE_PRICE, null, null, ProductStatus.STOPPED);
			default -> product.softDelete();
		}
		productPersistence.save(product);
		String expectedName = "이름 변경".equals(change) ? "새 사과" : "사과";

		JsonNode entry = onlyEntry(memberId);
		JsonNode detail = assertSameAsDetail(memberId, entry);

		assertThat(entry.get("productName").asText()).isEqualTo(expectedName);
		assertThat(entry.get("totalPrice").asLong()).isEqualTo(APPLE_PRICE * 2);
		assertThat(detail.get("items").get(0).get("productName").asText()).isEqualTo(expectedName);
		assertThat(detail.get("items").get(0).get("unitPrice").asLong()).isEqualTo(APPLE_PRICE);
	}

	// ── 남의 주문과 없는 주문 ────────────────────────────────────

	@DisplayName("다른 회원의 네 구분 주문, 자기의 보이지 않는 주문, 없는 주문 번호의 주문 상세는 모두 같은 응답이고 목록에 남의 주문이 없다")
	@Test
	void detail_whenOthersOrHiddenOrMissing_answersSameNotFound() throws Exception {
		Long owner = member();
		Long other = member();
		long ownPaid = appleOrder(owner);
		pay(owner, ownPaid);
		long canceled = appleOrder(other);
		pay(other, canceled);
		cancel(other, canceled, null);
		long paid = appleOrder(other);
		pay(other, paid);
		long rejected = appleOrder(other);
		rejectedAttempt(other, rejected);
		abandon(other, rejected);
		long pending = appleOrder(other);
		pendingAttempt(other, pending);
		long ownHidden = appleOrder(owner);
		start(owner, ownHidden);

		List<String> responses = new ArrayList<>();
		for (long orderId : List.of(canceled, paid, rejected, pending, ownHidden, pending + 1_000_000)) {
			MockHttpServletResponse response = response(get("/orders/" + orderId).header("Authorization", token(owner)));
			assertThat(response.getStatus()).isEqualTo(404);
			responses.add(response.getContentAsString());
		}

		assertThat(responses).containsOnly(responses.getFirst());
		assertThat(objectMapper.readTree(responses.getFirst()).get("code").asText()).isEqualTo("ORDER_NOT_FOUND");
		assertThat(allOrderIds(owner)).containsExactly(ownPaid);
		// 남의 주문 번호를 이어 볼 위치로 실어도 그보다 작은 자기 주문 가운데 보이는 것만 받는다.
		assertThat(orderIds(list(owner, pending, 20))).containsExactly(ownPaid);
	}

	// ── 응답 뒤 반영 ─────────────────────────────────────────────

	@DisplayName("승인 요청과 결제 상태 조회 응답을 받은 뒤의 목록과 주문 상세에 그 결과가 들어 있고, 앞 시도가 받아들이지 않음이어도 뒤 시도가 완료면 결제 완료다")
	@Test
	void list_afterApprovalResponses_reflectsEachResult() throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);

		pg.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.OTHER));
		JsonNode rejectedAnswer = approve(memberId, start(memberId, orderId));
		JsonNode afterRejected = onlyEntry(memberId);
		pg.answerApproval(approveNoAnswer());
		JsonNode pendingAnswer = approve(memberId, start(memberId, orderId));
		JsonNode afterPending = onlyEntry(memberId);
		JsonNode lookedUp = payment(memberId, pendingAnswer.get("paymentNumber").asText());
		JsonNode afterLookup = onlyEntry(memberId);
		resolveByLookup(lookupApproved(pendingAnswer.get("paymentNumber").asText(),
			pgPaymentKey(pendingAnswer.get("paymentNumber").asText()), APPLE_PRICE, PgMethod.CARD, false));
		JsonNode afterPaid = onlyEntry(memberId);

		assertThat(rejectedAnswer.get("status").asText()).isEqualTo("REJECTED");
		assertThat(afterRejected.get("historyStatus").asText()).isEqualTo("REJECTED");
		assertThat(pendingAnswer.get("status").asText()).isEqualTo("PENDING");
		assertThat(afterPending.get("historyStatus").asText()).isEqualTo("PENDING");
		assertThat(lookedUp.get("status").asText()).isEqualTo("PENDING");
		assertThat(afterLookup.get("historyStatus").asText()).isEqualTo("PENDING");
		assertThat(afterPaid.get("historyStatus").asText()).isEqualTo("PAID");
		assertThat(afterPaid.get("rejectedRefund").get("amount").asLong()).isEqualTo(APPLE_PRICE);
		assertSameAsDetail(memberId, afterPaid);
	}

	@DisplayName("승인 요청이 완료로 답한 뒤의 목록과 주문 상세는 결제 완료다")
	@Test
	void list_afterSucceededApproval_showsPaid() throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);

		JsonNode answer = approve(memberId, start(memberId, orderId));

		assertThat(answer.get("status").asText()).isEqualTo("SUCCEEDED");
		assertThat(assertSameAsDetail(memberId, onlyEntry(memberId)).get("historyStatus").asText()).isEqualTo("PAID");
	}

	// ── 나눠 조회하기 ────────────────────────────────────────────

	@DisplayName("나눠 조회하는 동안 새 주문이 결제 완료되고 다른 주문이 보이지 않게 돼도 계속 보이던 주문은 한 번씩 늦게 만든 순서로 나온다")
	@Test
	void list_whenOrdersChangeBetweenPages_returnsStayingOrdersOnce() throws Exception {
		Long memberId = member();
		long first = paidAppleOrder(memberId);
		long second = paidAppleOrder(memberId);
		long third = paidAppleOrder(memberId);
		long fading = appleOrder(memberId);
		String pendingNumber = pendingAttempt(memberId, fading);

		JsonNode firstPage = list(memberId, null, 2);
		resolveByLookup(lookupNotApprovable(pendingNumber, APPLE_PRICE, "결제 만료"));
		abandon(memberId, fading);
		paidAppleOrder(memberId);
		List<Long> rest = new ArrayList<>();
		Long cursor = firstPage.get("nextCursor").asLong();
		while (cursor != null) {
			JsonNode page = list(memberId, cursor, 2);
			rest.addAll(orderIds(page));
			cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asLong();
		}

		assertThat(orderIds(firstPage)).containsExactly(fading, third);
		assertThat(rest).containsExactly(second, first);
	}

	@DisplayName("보이는 주문 사이에 보이지 않는 주문이 요청 개수보다 많이 끼어 있어도 더 있으면 요청한 개수만큼 오고, 보이는 주문이 없으면 빈 목록과 null 이어 볼 위치다")
	@Test
	void list_whenHiddenOrdersInBetween_fillsRequestedSize() throws Exception {
		Long memberId = member();
		long first = paidAppleOrder(memberId);
		hiddenOrders(memberId, 3);
		long second = paidAppleOrder(memberId);
		hiddenOrders(memberId, 3);
		long third = paidAppleOrder(memberId);
		hiddenOrders(memberId, 3);

		JsonNode firstPage = list(memberId, null, 2);
		JsonNode secondPage = list(memberId, firstPage.get("nextCursor").asLong(), 2);
		JsonNode empty = list(member(), null, 2);

		assertThat(orderIds(firstPage)).containsExactly(third, second);
		assertThat(firstPage.get("nextCursor").asLong()).isEqualTo(second);
		assertThat(orderIds(secondPage)).containsExactly(first);
		assertThat(secondPage.get("nextCursor").isNull()).isTrue();
		assertThat(empty.get("orders")).isEmpty();
		assertThat(empty.get("nextCursor").isNull()).isTrue();
	}

	@DisplayName("시도가 셋인 주문이 한 번만 나오고 응답에 결제 번호와 시도마다의 결과가 없다")
	@Test
	void list_whenManyAttempts_showsOrderOnceWithoutAttempts() throws Exception {
		Long memberId = member();
		long orderId = appleOrder(memberId);
		String firstRejected = rejectedAttempt(memberId, orderId);
		String secondRejected = rejectedAttempt(memberId, orderId);
		String paid = pay(memberId, orderId);

		MockHttpServletResponse listResponse = response(get("/orders").header("Authorization", token(memberId)));
		MockHttpServletResponse detailResponse =
			response(get("/orders/" + orderId).header("Authorization", token(memberId)));

		assertThat(orderIds(objectMapper.readTree(listResponse.getContentAsString()).get("data")))
			.containsExactly(orderId);
		for (MockHttpServletResponse response : List.of(listResponse, detailResponse)) {
			String body = response.getContentAsString();
			assertThat(body).doesNotContain(firstRejected, secondRejected, paid, "paymentNumber", "paymentStatus",
				"\"payment\"");
		}
	}

	@DisplayName("받아들이지 않음 시도가 둘인 주문과 결제 완료 주문을 두 개씩 조회하면 두 주문이 한 페이지에 오고 더 없다")
	@Test
	void list_whenMultiAttemptOrderOnPageBoundary_countsItOnce() throws Exception {
		Long memberId = member();
		long paid = paidAppleOrder(memberId);
		long rejected = appleOrder(memberId);
		rejectedAttempt(memberId, rejected);
		rejectedAttempt(memberId, rejected);

		JsonNode page = list(memberId, null, 2);

		assertThat(orderIds(page)).containsExactly(rejected, paid);
		assertThat(page.get("nextCursor").isNull()).isTrue();
	}

	// ── 품목 순서 ────────────────────────────────────────────────

	@DisplayName("주문 상세의 품목은 주문 생성에 실린 순서이고, 같은 주문 멱등 키로 순서를 바꿔 다시 보냈어도 처음 주문 생성의 순서다")
	@Test
	void detail_listsItemsInFirstCreationOrder() throws Exception {
		Long memberId = member();
		Long apple = product("사과", APPLE_PRICE);
		Long pear = product("배", PEAR_PRICE);
		Long grape = product("포도", 7_000);
		int amount = PEAR_PRICE * 3 + APPLE_PRICE + 7_000;
		long orderId = created(memberId, "items-order", body(amount, item(pear, 3), item(apple, 1), item(grape, 1)))
			.get("orderId").asLong();
		long replayed = created(memberId, "items-order", body(amount, item(grape, 1), item(apple, 1), item(pear, 3)))
			.get("orderId").asLong();
		pay(memberId, orderId);

		JsonNode entry = onlyEntry(memberId);
		JsonNode detail = assertSameAsDetail(memberId, entry);

		assertThat(replayed).isEqualTo(orderId);
		assertThat(entry.get("productName").asText()).isEqualTo("배");
		assertThat(detail.get("items")).extracting(item -> item.get("productId").asLong())
			.containsExactly(pear, apple, grape);
		assertThat(detail.get("items")).extracting(item -> item.get("orderItemId").asLong())
			.containsExactlyElementsOf(orderPersistence.findItemIds(orderId));
	}

	// ── 헬퍼: 단언 ───────────────────────────────────────────────

	/** 보이지 않는다: 목록을 끝까지 읽어도 없고 주문 상세가 없는 주문과 같은 응답이다 */
	private void assertHidden(Long memberId, long orderId) throws Exception {
		assertThat(allOrderIds(memberId)).doesNotContain(orderId);
		MockHttpServletResponse hidden = response(get("/orders/" + orderId).header("Authorization", token(memberId)));
		MockHttpServletResponse missing =
			response(get("/orders/" + (orderId + 1_000_000)).header("Authorization", token(memberId)));
		assertThat(hidden.getStatus()).isEqualTo(404);
		assertThat(hidden.getContentAsString()).isEqualTo(missing.getContentAsString());
		assertThat(objectMapper.readTree(hidden.getContentAsString()).get("code").asText()).isEqualTo("ORDER_NOT_FOUND");
	}

	/** 목록의 한 줄과 주문 상세가 같은 값을 담는지 보고 주문 상세를 돌려준다 */
	private JsonNode assertSameAsDetail(Long memberId, JsonNode entry) throws Exception {
		JsonNode detail = detail(memberId, entry.get("orderId").asLong());
		entry.fieldNames().forEachRemaining(
			field -> assertThat(detail.get(field)).as(field).isEqualTo(entry.get(field)));
		return detail;
	}

	// ── 헬퍼: 조회 ───────────────────────────────────────────────

	/** 목록에 보이는 단 하나의 주문 */
	private JsonNode onlyEntry(Long memberId) throws Exception {
		JsonNode orders = list(memberId, null, 20).get("orders");
		assertThat(orders).hasSize(1);
		return orders.get(0);
	}

	private JsonNode list(Long memberId, Long cursor, int size) throws Exception {
		MockHttpServletRequestBuilder request = get("/orders")
			.header("Authorization", token(memberId))
			.param("size", String.valueOf(size));
		if (cursor != null) {
			request.param("cursor", String.valueOf(cursor));
		}
		return ok(request);
	}

	/** 목록을 두 개씩 끝까지 읽은 주문 번호 */
	private List<Long> allOrderIds(Long memberId) throws Exception {
		List<Long> orderIds = new ArrayList<>();
		Long cursor = null;
		do {
			JsonNode page = list(memberId, cursor, 2);
			orderIds.addAll(orderIds(page));
			cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asLong();
		} while (cursor != null);
		return orderIds;
	}

	private static List<Long> orderIds(JsonNode page) {
		return StreamSupport.stream(page.get("orders").spliterator(), false)
			.map(entry -> entry.get("orderId").asLong())
			.toList();
	}

	private JsonNode detail(Long memberId, long orderId) throws Exception {
		return ok(get("/orders/" + orderId).header("Authorization", token(memberId)));
	}

	/** 결제 상태 조회 */
	private JsonNode payment(Long memberId, String paymentNumber) throws Exception {
		return ok(get("/payments/" + paymentNumber).header("Authorization", token(memberId)));
	}

	// ── 헬퍼: 주문과 결제 ────────────────────────────────────────

	private long appleOrder(Long memberId) throws Exception {
		return order(memberId, APPLE_PRICE, item(product("사과", APPLE_PRICE), 1));
	}

	private long paidAppleOrder(Long memberId) throws Exception {
		long orderId = appleOrder(memberId);
		pay(memberId, orderId);
		return orderId;
	}

	/** 실패 시도만 남기고 기존 주문 포기로 취소한 주문 */
	private void hiddenOrders(Long memberId, int count) throws Exception {
		for (int i = 0; i < count; i++) {
			long orderId = appleOrder(memberId);
			declinedAttempt(memberId, orderId);
			abandon(memberId, orderId);
		}
	}

	private long order(Long memberId, long expectedAmount, String... items) throws Exception {
		return created(memberId, "order-" + UUID.randomUUID(), body(expectedAmount, items)).get("orderId").asLong();
	}

	private JsonNode created(Long memberId, String idempotencyKey, String body) throws Exception {
		return perform(post("/orders")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", idempotencyKey)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body), 201).get("data");
	}

	/** 결제를 시작해 결제 대기인 시도를 만든다 */
	private JsonNode start(Long memberId, long orderId) throws Exception {
		return ok(post("/payments")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", "pay-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"orderId\": " + orderId + ", \"provider\": \"TOSSPAYMENTS\"}"));
	}

	/** 시작한 시도의 승인을 요청하고 답을 받는다. 결제 키는 결제 번호에서 만든다 */
	private JsonNode approve(Long memberId, JsonNode started) throws Exception {
		String paymentNumber = started.get("paymentNumber").asText();
		return ok(post("/payments/" + paymentNumber + "/approve")
			.header("Authorization", token(memberId))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"paymentKey\": \"" + pgPaymentKey(paymentNumber) + "\", \"amount\": "
				+ started.get("amount").asLong() + "}"));
	}

	/** 결제사의 승인 답을 정해 시도 하나를 끝내고, 다음 시도를 위해 기본 답인 카드 승인으로 되돌린다 */
	private String attemptAnswered(Long memberId, long orderId, Runnable answer) throws Exception {
		answer.run();
		JsonNode started = start(memberId, orderId);
		approve(memberId, started);
		pg.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.CARD));
		return started.get("paymentNumber").asText();
	}

	private String pay(Long memberId, long orderId) throws Exception {
		return attemptAnswered(memberId, orderId, () -> {
		});
	}

	private String declinedAttempt(Long memberId, long orderId) throws Exception {
		return attemptAnswered(memberId, orderId, () -> pg.answerApproval(declined("한도 초과")));
	}

	/** 승인됐지만 받아들이지 않는 결제수단이라 받아들이지 않음이 된 시도. 그 승인 금액의 환불이 접수된다 */
	private String rejectedAttempt(Long memberId, long orderId) throws Exception {
		return attemptAnswered(memberId, orderId, () -> pg.answerApproval((payment, amount) ->
			approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.OTHER)));
	}

	/** 승인 답을 받지 못해 결과를 모르는 시도 */
	private String pendingAttempt(Long memberId, long orderId) throws Exception {
		return attemptAnswered(memberId, orderId, () -> pg.answerApproval(approveNoAnswer()));
	}

	/** 결제 대기로 두었다가 새 결제 시작에 자리를 내주고 끝난 시도. 새 시도는 결제 대기로 남는다 */
	private String abortedAttempt(Long memberId, long orderId) throws Exception {
		String aborted = start(memberId, orderId).get("paymentNumber").asText();
		start(memberId, orderId);
		return aborted;
	}

	/** 확인 중인 시도를 대사가 결제 키로 조회해 그 답으로 확정한다 */
	private void resolveByLookup(PgLookupResult answer) {
		pg.answerLookup(answer);
		reconcilePaymentUseCase.reconcile();
	}

	private static String pgPaymentKey(String paymentNumber) {
		return "pk-" + paymentNumber;
	}

	private JsonNode cancel(Long memberId, long orderId, String body) throws Exception {
		MockHttpServletRequestBuilder request = post("/orders/" + orderId + "/cancel")
			.header("Authorization", token(memberId))
			.header("Idempotency-Key", "cancel-" + UUID.randomUUID());
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		return ok(request);
	}

	private void abandon(Long memberId, long orderId) throws Exception {
		ok(post("/orders/" + orderId + "/abandon").header("Authorization", token(memberId)));
	}

	/** 시계를 결제 기한 뒤로 옮겨 주문 만료로 취소한다 */
	private void expire(long orderId) {
		clockOffset.updateAndGet(offset -> offset.plus(PAST_DEADLINE));
		assertThat(expireOrderService.expireOrder(orderId, LocalDateTime.now(clock))).isTrue();
	}

	private void retryRefund(Long refundId) throws Exception {
		JsonNode result = ok(post("/admin/refunds/" + refundId + "/retry")
			.header("Authorization", "Bearer " + ADMIN_TOKEN));
		assertThat(result.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
	}

	/** 차례 간격만큼 시계를 옮기고 세 환불 배치를 한 차례씩 부른다 */
	private void rounds(int count) {
		for (int i = 0; i < count; i++) {
			clockOffset.updateAndGet(offset -> offset.plus(ROUND_DELAY));
			dispatchRefundUseCase.dispatch();
			reconcileRefundUseCase.reconcile();
			handOverOverdueRefundUseCase.handOver();
		}
	}

	private void roundsFor(Duration duration) {
		rounds((int)(duration.toSeconds() / ROUND_DELAY.toSeconds()) + 1);
	}

	private static String body(long expectedAmount, String... items) {
		return "{\"items\": [" + String.join(", ", items) + "], \"expectedAmount\": " + expectedAmount
			+ ", \"orderSource\": \"DIRECT\"}";
	}

	private static String item(Long productId, int quantity) {
		return "{\"productId\": " + productId + ", \"quantity\": " + quantity + "}";
	}

	private static String items(String... lines) {
		return "{\"items\": [" + String.join(", ", lines) + "]}";
	}

	private static String line(Long orderItemId, int quantity) {
		return "{\"orderItemId\": " + orderItemId + ", \"quantity\": " + quantity + "}";
	}

	// ── 헬퍼: HTTP ───────────────────────────────────────────────

	private JsonNode ok(MockHttpServletRequestBuilder request) throws Exception {
		JsonNode json = perform(request, 200);
		assertThat(json.get("code").asText()).isEqualTo("SUCCESS");
		return json.get("data");
	}

	private JsonNode perform(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
		MockHttpServletResponse response = response(request);
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
		return objectMapper.readTree(response.getContentAsString());
	}

	private MockHttpServletResponse response(MockHttpServletRequestBuilder request) throws Exception {
		MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		return response;
	}

	private static String token(Long memberId) {
		return "Bearer " + TOKEN_PREFIX + memberId;
	}

	private Long member() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		return memberPersistence.save(Member.createUser(
			MemberEmail.from("history-" + suffix + "@example.com"), "password123",
			MemberUsername.from("u-" + suffix.substring(0, 5)))).getId();
	}

	private Long product(String name, int price) {
		Long productId = productPersistence.save(Product.create(name, price, null, null, ProductStatus.ON_SALE)).getId();
		stockPersistence.save(Stock.create(productId, STOCK));
		return productId;
	}
}
