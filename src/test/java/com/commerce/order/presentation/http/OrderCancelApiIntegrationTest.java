package com.commerce.order.presentation.http;

import static com.commerce.order.domain.OrderFixture.directOrder;
import static com.commerce.payment.domain.PgApprovalFixture.approvalOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
import com.commerce.order.domain.OrderStatus;
import com.commerce.order.infrastructure.persistence.support.OrderPersistenceTestSupport;
import com.commerce.outbox.stock.application.port.StockRestoreAlertPort;
import com.commerce.payment.application.port.FakePaymentGateway;
import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.FakePaymentGateway.FakePgCancel;
import com.commerce.payment.application.port.FakePgCallGuard;
import com.commerce.payment.application.port.NotificationPort;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.application.port.PgCallGuard;
import com.commerce.payment.application.support.PgAuthFailureAlert;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentCloseCode;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;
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
 * 취소 API를 실제 DB 위에서 HTTP로 보내 계약의 판정 순서·오류 코드·응답 값을 본다. 거부된 요청이 주문·재고·환불을
 * 바꾸지 않는지는 그 커밋 경계를 지나야 드러나므로 대역으로 대신하지 않는다.
 *
 * <p>기준 주문은 1만원 사과 3개와 2만원 배 1개로 5만원을 결제한 주문이고 두 상품의 재고는 0이다. 결제사는 테스트용
 * 결제사가 맡고, 결제사 상점관리자의 취소 내역은 그 결제사가 쌓은 취소 내역으로 본다.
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
class OrderCancelApiIntegrationTest {

	private static final int APPLE_UNIT_PRICE = 10_000;
	private static final int PEAR_UNIT_PRICE = 20_000;
	private static final int APPLE_QUANTITY = 3;
	private static final long APPROVED_AMOUNT = 50_000;
	private static final String TOKEN_PREFIX = "member-";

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

	@Autowired
	private PgAuthFailureAlert pgAuthFailureAlert;

	private FakePaymentGateway pg;

	private FakePgCallGuard circuit;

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

	private static int uniqueSuffix = 0;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUpPg() {
		pg = FakePaymentGateway.delegatedFrom(paymentGatewayPort);
		circuit = FakePgCallGuard.delegatedFrom(pgCallGuard);
		// 앞 테스트가 남긴 인증 실패 이어짐을 끝낸다.
		pgAuthFailureAlert.onAuthPassed();
	}

	@BeforeEach
	void authenticateByToken() {
		// 토큰 "member-<회원 번호>"를 그 회원의 로그인으로 받는다.
		willAnswer(invocation -> new AuthenticationContext(
			Long.parseLong(invocation.<String>getArgument(0).substring(TOKEN_PREFIX.length())), Role.ROLE_USER))
			.given(tokenValidator).validate(anyString());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(
			pgCallLogPersistence, refundPersistence, paymentPersistence,
			memberPersistence, productPersistence, orderPersistence, stockPersistence
		);
	}

	// ── 받아들인 취소 ─────────────────────────────────────────────

	@DisplayName("카드로 결제한 주문을 품목을 고르지 않고 취소하면 환불 완료와 승인 금액 전부를 받고 결제사에서 전액 취소돼 있다")
	@Test
	void cancel_whenCardOrderFullyCanceled_answersSucceededAndPgCanceledAll() throws Exception {
		BaseOrder base = baseOrder();

		JsonNode data = accepted(base.memberId(), base.orderId(), "full-card", null);

		assertFullyRefunded(base, data);
	}

	@DisplayName("간편결제로 결제한 주문을 품목을 고르지 않고 취소해도 환불 완료와 승인 금액 전부를 받고 결제사에서 전액 취소돼 있다")
	@Test
	void cancel_whenEasyPayOrderFullyCanceled_answersSucceededAndPgCanceledAll() throws Exception {
		BaseOrder base = baseOrderFor(memberPersistence.save(member()).getId(), true, false, PgMethod.EASY_PAY);

		JsonNode data = accepted(base.memberId(), base.orderId(), "full-easy-pay", null);

		assertFullyRefunded(base, data);
	}

	@DisplayName("한 주문을 두 번에 나눠 취소하면 두 환불 금액 합과 결제사 취소 금액 합이 승인 금액과 같고 주문이 취소가 된다")
	@Test
	void cancel_whenCanceledInTwoParts_sumsMatchApprovedAmount() throws Exception {
		BaseOrder base = baseOrder();

		JsonNode first = accepted(base.memberId(), base.orderId(), "two-part-1", items(line(base.appleItemId(), 2)));
		JsonNode second = accepted(base.memberId(), base.orderId(), "two-part-2", null);

		assertThat(first.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(second.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(first.get("refundedAmount").asInt() + second.get("refundedAmount").asInt())
			.isEqualTo(APPROVED_AMOUNT);
		assertThat(second.get("remainingAmount").asInt()).isZero();
		assertThat(second.get("status").asText()).isEqualTo("CANCELED");
		assertThat(pgCanceledAmount(base)).isEqualTo(APPROVED_AMOUNT);
	}

	@DisplayName("취소가 받아들여지면 상품 재고가 취소 수량만큼 늘고, 더 기다려도 한 번만 늘어난 그대로다")
	@Test
	void cancel_whenAccepted_restoresStockOnlyOnce() throws Exception {
		BaseOrder base = baseOrder();

		accepted(base.memberId(), base.orderId(), "stock-once", items(line(base.appleItemId(), 2)));

		await().atMost(Duration.ofSeconds(5))
			.untilAsserted(() -> assertThat(stockOf(base.appleProductId())).isEqualTo(2));
		await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(2))
			.untilAsserted(() -> assertThat(stockOf(base.appleProductId())).isEqualTo(2));
		assertThat(stockOf(base.pearProductId())).isZero();
	}

	@DisplayName("승인 서킷이 열려 있으면 결제사를 부르지 않고 진행 중으로 답하며 환불은 보내지 않은 채로 남는다")
	@Test
	void cancel_whenCircuitOpen_answersPendingWithoutCallingPg() throws Exception {
		BaseOrder base = baseOrder();
		circuit.open();

		JsonNode data = accepted(base.memberId(), base.orderId(), "circuit-open", null);

		assertThat(data.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(data.get("status").asText()).isEqualTo("CANCELED");
		assertThat(pg.cancelCalls()).isZero();
		assertThat(refundPersistence.findAll()).singleElement()
			.extracting(Refund::getStatus).isEqualTo(RefundStatus.READY);
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("결제사가 인증 실패로 답하면 진행 중으로 답하고 운영자에게 인증 실패를 알린다")
	@Test
	void cancel_whenPgAuthFails_answersPendingAndAlertsOperator() throws Exception {
		BaseOrder base = baseOrder();
		pg.answerCancel(CancelReply.answer(FakePaymentGateway.cancelError("UNAUTHORIZED_KEY",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), true)));

		JsonNode data = accepted(base.memberId(), base.orderId(), "auth-failure", null);

		assertThat(data.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(pgCancels(base)).isEmpty();
		then(notificationPort).should().notifyPgAuthFailure(eq("UNAUTHORIZED_KEY"), any());
		assertThat(circuit.outstanding()).isZero();
	}

	@DisplayName("품목 하나의 일부 수량을 취소하면 단가 곱하기 수량을 돌려주고 나머지를 더 취소할 수 있으며 주문은 결제 완료로 남는다")
	@Test
	void cancel_whenPartOfOneItem_answersThatValueAndKeepsOrderPaid() throws Exception {
		BaseOrder base = baseOrder();

		JsonNode data = accepted(base.memberId(), base.orderId(), "partial-1", items(line(base.appleItemId(), 2)));

		assertThat(data.get("refundedAmount").asInt()).isEqualTo(2 * APPLE_UNIT_PRICE);
		assertThat(data.get("remainingAmount").asInt()).isEqualTo(APPROVED_AMOUNT - 2 * APPLE_UNIT_PRICE);
		assertThat(data.get("status").asText()).isEqualTo("PAID");
		assertThat(data.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(pgCanceledAmount(base)).isEqualTo(2 * APPLE_UNIT_PRICE);
	}

	@DisplayName("부분취소한 주문을 품목을 고르지 않고 취소하면 남은 수량만 취소되고 환불 금액이 앞 응답의 더 취소할 수 있는 금액과 같다")
	@Test
	void cancel_whenNotSelectedAfterPartial_cancelsOnlyRemaining() throws Exception {
		BaseOrder base = baseOrder();
		JsonNode partial = accepted(base.memberId(), base.orderId(), "rest-1", items(line(base.appleItemId(), 1)));

		JsonNode rest = accepted(base.memberId(), base.orderId(), "rest-2", null);

		assertThat(rest.get("refundedAmount").asInt()).isEqualTo(partial.get("remainingAmount").asInt());
		assertThat(rest.get("remainingAmount").asInt()).isZero();
		assertThat(rest.get("status").asText()).isEqualTo("CANCELED");
		assertThat(orderPersistence.getCancelledQuantity(base.appleItemId())).isEqualTo(APPLE_QUANTITY);
		assertThat(orderPersistence.getCancelledQuantity(base.pearItemId())).isEqualTo(1);
		assertThat(stockOf(base.appleProductId())).isEqualTo(APPLE_QUANTITY);
		assertThat(stockOf(base.pearProductId())).isEqualTo(1);
	}

	@DisplayName("진행 중인 환불이 있는 주문을 다시 부분취소하면 더 취소할 수 있는 금액에서 진행 중인 환불도 빠지고, 앞 환불은 진행 중으로 보인다")
	@Test
	void cancel_whenPendingRefundExists_subtractsItFromRemainingAndShowsItPending() throws Exception {
		BaseOrder base = baseOrder();
		// 앞 취소는 결제사에 닿지 않아 진행 중으로 남는다.
		pg.answerCancel(CancelReply.lostBeforeArrival());
		accepted(base.memberId(), base.orderId(), "pending-1", items(line(base.appleItemId(), 1)));
		pg.answerCancel(CancelReply.process());

		JsonNode second = accepted(base.memberId(), base.orderId(), "pending-2", items(line(base.pearItemId(), 1)));
		JsonNode firstAgain = accepted(base.memberId(), base.orderId(), "pending-1", items(line(base.appleItemId(), 1)));

		assertThat(second.get("remainingAmount").asInt())
			.isEqualTo(APPROVED_AMOUNT - APPLE_UNIT_PRICE - PEAR_UNIT_PRICE);
		assertThat(firstAgain.get("refundStatus").asText()).isEqualTo("PENDING");
		assertThat(firstAgain.get("refundedAmount").asInt()).isEqualTo(APPLE_UNIT_PRICE);
		assertThat(firstAgain.get("remainingAmount").asInt()).isEqualTo(second.get("remainingAmount").asInt());
	}

	@DisplayName("받아들이지 않음인 결제 시도가 있는 결제 완료 주문을 모두 취소하면 완료인 결제 시도의 승인 금액 전부를 돌려준다")
	@Test
	void cancel_whenRejectedAttemptAlsoExists_refundsOnlySucceededApprovedAmount() throws Exception {
		BaseOrder base = baseOrderFor(memberPersistence.save(member()).getId(), true, true);

		JsonNode data = accepted(base.memberId(), base.orderId(), "with-rejected", null);

		assertThat(data.get("refundedAmount").asInt()).isEqualTo(APPROVED_AMOUNT);
		assertThat(data.get("remainingAmount").asInt()).isZero();
		assertThat(data.get("status").asText()).isEqualTo("CANCELED");
		assertThat(paymentPersistence.findById(base.rejectedPaymentId()).orElseThrow().getRefundOpenedAmount())
			.isEqualTo(APPROVED_AMOUNT + 1_000);
	}

	// ── 취소 멱등 키 ─────────────────────────────────────────────

	@DisplayName("모두 취소된 주문에 처음과 같은 취소 멱등 키·품목·수량으로 다시 보내면 처음 환불 금액과 지금 상태를 받고 결제사 취소는 하나다")
	@Test
	void cancel_whenSameRequestRepeatedOnCanceledOrder_replaysResult() throws Exception {
		BaseOrder base = baseOrder();
		String body = items(line(base.appleItemId(), APPLE_QUANTITY), line(base.pearItemId(), 1));
		JsonNode first = accepted(base.memberId(), base.orderId(), "replay-1", body);

		JsonNode again = accepted(base.memberId(), base.orderId(), "replay-1",
			items(line(base.pearItemId(), 1), line(base.appleItemId(), APPLE_QUANTITY)));

		assertThat(again.get("refundedAmount").asInt()).isEqualTo(first.get("refundedAmount").asInt());
		assertThat(again.get("status").asText()).isEqualTo("CANCELED");
		assertThat(again.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(again.get("remainingAmount").asInt()).isZero();
		assertThat(refundPersistence.findAll()).hasSize(1);
		assertThat(pgCancels(base)).hasSize(1);
	}

	@DisplayName("받아들여진 취소의 취소 멱등 키로 다른 품목·수량을 보내면 거부되고 아무것도 바뀌지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("differentRequestsForSameKey")
	void cancel_whenSameKeyCarriesDifferentRequest_rejectsWithoutChange(
		String description, LineTemplate firstLines, LineTemplate secondLines) throws Exception {
		BaseOrder base = baseOrder();
		accepted(base.memberId(), base.orderId(), "conflict-1", firstLines.render(base));
		Snapshot before = snapshot(base);

		rejected(base.memberId(), base.orderId(), "conflict-1", secondLines.render(base),
			409, "CANCEL_IDEMPOTENCY_KEY_CONFLICT");

		assertThat(snapshot(base)).isEqualTo(before);
	}

	static Stream<Arguments> differentRequestsForSameKey() {
		LineTemplate oneApple = base -> items(line(base.appleItemId(), 1));
		LineTemplate allSelected = base -> items(line(base.appleItemId(), APPLE_QUANTITY), line(base.pearItemId(), 1));
		LineTemplate notSelected = base -> null;
		return Stream.of(
			Arguments.of("다른 품목", oneApple, (LineTemplate)base -> items(line(base.pearItemId(), 1))),
			Arguments.of("다른 수량", oneApple, (LineTemplate)base -> items(line(base.appleItemId(), 2))),
			Arguments.of("고른 뒤 고르지 않음", oneApple, notSelected),
			Arguments.of("고르지 않은 뒤 같은 줄을 모두 고름", notSelected, allSelected),
			Arguments.of("모두 고른 뒤 고르지 않음", allSelected, (LineTemplate)base -> "{\"items\": []}")
		);
	}

	@DisplayName("한 주문의 취소에 쓴 취소 멱등 키로 같은 회원의 다른 주문을 취소하면 거부되고 그 주문은 바뀌지 않는다")
	@Test
	void cancel_whenKeyUsedOnAnotherOrderOfSameMember_rejectsWithoutChange() throws Exception {
		BaseOrder first = baseOrder();
		BaseOrder second = baseOrderFor(first.memberId());
		accepted(first.memberId(), first.orderId(), "shared-1", null);
		Snapshot before = snapshot(second);

		rejected(second.memberId(), second.orderId(), "shared-1", null, 409, "CANCEL_IDEMPOTENCY_KEY_CONFLICT");

		assertThat(snapshot(second)).isEqualTo(before);
		assertThat(orderPersistence.getOrderStatusById(second.orderId())).isEqualTo(OrderStatus.PAID);
	}

	@DisplayName("거부된 취소 요청의 취소 멱등 키로 올바른 취소를 보내면 새 취소로 받아들여진다")
	@Test
	void cancel_whenRejectedKeyReusedForValidRequest_accepts() throws Exception {
		BaseOrder base = baseOrder();
		rejected(base.memberId(), base.orderId(), "retry-1", items(line(base.appleItemId(), APPLE_QUANTITY + 1)),
			409, "CANCEL_QUANTITY_EXCEEDED");

		JsonNode data = accepted(base.memberId(), base.orderId(), "retry-1", items(line(base.appleItemId(), 1)));

		assertThat(data.get("refundedAmount").asInt()).isEqualTo(APPLE_UNIT_PRICE);
		assertThat(refundPersistence.findAll()).hasSize(1);
	}

	@DisplayName("다른 회원이 쓴 것과 같은 취소 멱등 키로 내 주문을 취소하면 내 주문의 취소 결과를 받는다")
	@Test
	void cancel_whenOtherMemberUsedSameKey_answersOwnResult() throws Exception {
		BaseOrder others = baseOrder();
		accepted(others.memberId(), others.orderId(), "same-key-across-members", items(line(others.pearItemId(), 1)));
		BaseOrder mine = baseOrder();

		JsonNode data = accepted(mine.memberId(), mine.orderId(), "same-key-across-members",
			items(line(mine.appleItemId(), 1)));

		assertThat(data.get("orderId").asLong()).isEqualTo(mine.orderId());
		assertThat(data.get("refundedAmount").asInt()).isEqualTo(APPLE_UNIT_PRICE);
		assertThat(data.get("remainingAmount").asInt()).isEqualTo(APPROVED_AMOUNT - APPLE_UNIT_PRICE);
		assertThat(refundPersistence.findAll()).hasSize(2);
	}

	@DisplayName("같은 취소를 새 취소 멱등 키로 다시 보내면 다른 취소로 받되, 남은 수량을 넘는 취소는 거부되고 아무것도 바뀌지 않는다")
	@Test
	void cancel_whenSameRequestSentWithNewKey_acceptsAsAnotherCancelUntilRemainingRunsOut() throws Exception {
		BaseOrder base = baseOrder();
		String twoApples = items(line(base.appleItemId(), 2));
		accepted(base.memberId(), base.orderId(), "new-key-1", twoApples);
		JsonNode oneApple = accepted(base.memberId(), base.orderId(), "new-key-2", items(line(base.appleItemId(), 1)));
		Snapshot before = snapshot(base);

		rejected(base.memberId(), base.orderId(), "new-key-3", twoApples, 409, "CANCEL_QUANTITY_EXCEEDED");

		assertThat(snapshot(base)).isEqualTo(before);
		assertThat(oneApple.get("remainingAmount").asInt()).isEqualTo(PEAR_UNIT_PRICE);
		assertThat(refundPersistence.findAll()).extracting(Refund::getAmount).containsExactlyInAnyOrder(
			2L * APPLE_UNIT_PRICE, (long)APPLE_UNIT_PRICE);
		assertThat(paymentPersistence.findById(base.paymentId()).orElseThrow().getRefundOpenedAmount())
			.isLessThanOrEqualTo(APPROVED_AMOUNT);
	}

	// ── 거부 ─────────────────────────────────────────────

	@DisplayName("같은 품목 두 줄, 없는 품목, 수량 0, 남은 수량 초과는 거부되고 아무것도 바뀌지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidLines")
	void cancel_whenLinesInvalid_rejectsWithoutChange(
		String description, LineTemplate lines, int httpStatus, String code) throws Exception {
		BaseOrder base = baseOrder();
		accepted(base.memberId(), base.orderId(), "lines-0", items(line(base.appleItemId(), 1)));
		Snapshot before = snapshot(base);

		rejected(base.memberId(), base.orderId(), "lines-1", lines.render(base), httpStatus, code);

		assertThat(snapshot(base)).isEqualTo(before);
	}

	static Stream<Arguments> invalidLines() {
		return Stream.of(
			Arguments.of("같은 품목 두 줄",
				(LineTemplate)base -> items(line(base.pearItemId(), 1), line(base.pearItemId(), 1)),
				400, "CANCEL_ITEMS_INVALID"),
			Arguments.of("그 주문에 없는 품목",
				(LineTemplate)base -> items(line(base.otherOrderItemId(), 1)), 400, "CANCEL_ITEMS_INVALID"),
			Arguments.of("수량 0",
				(LineTemplate)base -> items(line(base.pearItemId(), 0)), 400, "CANCEL_ITEMS_INVALID"),
			Arguments.of("수량 음수",
				(LineTemplate)base -> items(line(base.pearItemId(), -1)), 400, "CANCEL_ITEMS_INVALID"),
			Arguments.of("남은 수량 초과",
				(LineTemplate)base -> items(line(base.appleItemId(), APPLE_QUANTITY)), 409, "CANCEL_QUANTITY_EXCEEDED"),
			Arguments.of("남은 수량 초과와 수량 0이 함께",
				(LineTemplate)base -> items(line(base.appleItemId(), APPLE_QUANTITY), line(base.pearItemId(), 0)),
				400, "CANCEL_ITEMS_INVALID")
		);
	}

	@DisplayName("결제 전 주문을 취소하면 거부되고 아무것도 바뀌지 않는다")
	@Test
	void cancel_whenOrderNotPaid_rejectsWithoutChange() throws Exception {
		Member member = memberPersistence.save(member());
		Product product = productPersistence.save(product(APPLE_UNIT_PRICE));
		stockPersistence.save(Stock.create(product.getId(), 0));
		Order order = directOrder(member.getId(), OrderFixture.line(product.getId(), 1, APPLE_UNIT_PRICE));
		Order saved = orderPersistence.saveAndFlush(order);

		rejected(member.getId(), saved.getId(), "init-1", null, 409, "ORDER_NOT_CANCELLABLE");

		assertThat(orderPersistence.getOrderStatusById(saved.getId())).isEqualTo(OrderStatus.INIT);
		assertThat(stockOf(product.getId())).isZero();
		assertThat(refundPersistence.findAll()).isEmpty();
		assertThat(pg.cancelCalls()).isZero();
	}

	@DisplayName("모두 취소된 주문을 새 취소 멱등 키로 다시 취소하면 거부되고 새 환불이 생기지 않는다")
	@Test
	void cancel_whenCanceledOrderGetsNewKey_rejects() throws Exception {
		BaseOrder base = baseOrder();
		accepted(base.memberId(), base.orderId(), "done-1", null);
		Snapshot before = snapshot(base);

		rejected(base.memberId(), base.orderId(), "done-2", null, 409, "ORDER_NOT_CANCELLABLE");

		assertThat(snapshot(base)).isEqualTo(before);
	}

	@DisplayName("모두 취소된 주문에 새 결제 시작을 보내면 다시 주문해야 한다는 거부를 받는다")
	@Test
	void startPayment_whenOrderFullyCanceled_rejectsAsNotPayable() throws Exception {
		BaseOrder base = baseOrder();
		accepted(base.memberId(), base.orderId(), "before-restart", null);
		int cancelCallsBefore = pg.cancelCalls();

		JsonNode body = perform(post("/payments")
			.header("Authorization", "Bearer " + TOKEN_PREFIX + base.memberId())
			.header("Idempotency-Key", "restart-" + base.orderId())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"orderId\": " + base.orderId() + ", \"provider\": \"TOSSPAYMENTS\"}"), 409);

		assertThat(body.get("code").asText()).isEqualTo("ORDER_NOT_PAYABLE");
		assertThat(pg.cancelCalls()).isEqualTo(cancelCallsBefore);
		assertThat(pg.approveCalls()).isZero();
	}

	@DisplayName("로그인하지 않고 취소를 보내면 로그인 필요 응답을 받고 아무것도 바뀌지 않는다")
	@Test
	void cancel_whenNotLoggedIn_answersUnauthorizedWithoutChange() throws Exception {
		BaseOrder base = baseOrder();
		Snapshot before = snapshot(base);

		JsonNode body = perform(post("/orders/" + base.orderId() + "/cancel")
			.header("Idempotency-Key", "anonymous-1"), 401);

		assertThat(body.get("code").asText()).isEqualTo("UNAUTHORIZED");
		assertThat(snapshot(base)).isEqualTo(before);
	}

	@DisplayName("남의 결제 완료·결제 전·취소된 주문을 무엇을 실어 보내도 없는 주문과 같은 응답을 받고 그 주문은 바뀌지 않는다")
	@ParameterizedTest(name = "{0} 주문, {1}")
	@MethodSource("strangerRequests")
	void cancel_whenOrderBelongsToAnotherMember_answersNotFoundWithoutChange(
		OrderStatus ownerOrderStatus, String description, LineTemplate lines, boolean ownersKey) throws Exception {
		boolean paid = ownerOrderStatus != OrderStatus.INIT;
		BaseOrder owner = baseOrderFor(memberPersistence.save(member()).getId(), paid, false);
		if (ownerOrderStatus == OrderStatus.CANCELED) {
			accepted(owner.memberId(), owner.orderId(), "owner-key", null);
		} else if (ownerOrderStatus == OrderStatus.PAID) {
			accepted(owner.memberId(), owner.orderId(), "owner-key", items(line(owner.appleItemId(), 1)));
		}
		Member stranger = memberPersistence.save(member());
		Snapshot before = snapshot(owner);

		JsonNode body = rejected(stranger.getId(), owner.orderId(), ownersKey ? "owner-key" : "stranger-key",
			lines.render(owner), 404, "ORDER_NOT_FOUND");

		assertThat(body.get("data").isNull()).isTrue();
		assertThat(snapshot(owner)).isEqualTo(before);
	}

	static Stream<Arguments> strangerRequests() {
		LineTemplate notSelected = base -> null;
		LineTemplate missingItem = base -> items(line(base.otherOrderItemId(), 1));
		LineTemplate exceeding = base -> items(line(base.appleItemId(), APPLE_QUANTITY + 1));
		LineTemplate zeroQuantity = base -> items(line(base.appleItemId(), 0));
		return Stream.of(OrderStatus.PAID, OrderStatus.INIT, OrderStatus.CANCELED)
			.flatMap(status -> Stream.of(
				Arguments.of(status, "주인의 취소 멱등 키", notSelected, true),
				Arguments.of(status, "그 주문에 없는 품목", missingItem, false),
				Arguments.of(status, "남은 수량보다 많은 수량", exceeding, false),
				Arguments.of(status, "수량 0", zeroQuantity, false)
			));
	}

	// ── 입력 제약 ─────────────────────────────────────────────

	@DisplayName("입력 제약을 어기면 그 코드로 답하고 아무것도 바뀌지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("inputConstraintViolations")
	void cancel_whenInputConstraintBroken_answersContractCodeWithoutChange(
		String description, String orderIdPath, String idempotencyKey, LineTemplate lines, String code)
		throws Exception {
		BaseOrder base = baseOrder();
		Snapshot before = snapshot(base);

		MockHttpServletRequestBuilder request = post("/orders/" + orderIdPath.replace("{order}",
			String.valueOf(base.orderId())) + "/cancel")
			.header("Authorization", "Bearer " + TOKEN_PREFIX + base.memberId());
		if (idempotencyKey != null) {
			request.header("Idempotency-Key", idempotencyKey);
		}
		String body = lines.render(base);
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		JsonNode response = perform(request, 400);

		assertThat(response.get("code").asText()).isEqualTo(code);
		assertThat(snapshot(base)).isEqualTo(before);
	}

	static Stream<Arguments> inputConstraintViolations() {
		LineTemplate none = base -> null;
		return Stream.of(
			Arguments.of("Idempotency-Key 없음", "{order}", null, none, "INVALID_REQUEST"),
			Arguments.of("Idempotency-Key 빈 값", "{order}", "", none, "INVALID_REQUEST"),
			Arguments.of("Idempotency-Key 65자", "{order}", "k".repeat(65), none, "INVALID_REQUEST"),
			Arguments.of("주문 번호 0", "0", "input-1", none, "INVALID_REQUEST"),
			Arguments.of("주문 번호가 숫자가 아님", "abc", "input-1", none, "INVALID_REQUEST"),
			Arguments.of("품목 번호 없음", "{order}", "input-1",
				(LineTemplate)base -> "{\"items\": [{\"quantity\": 1}]}", "INVALID_REQUEST"),
			Arguments.of("품목 번호 0", "{order}", "input-1",
				(LineTemplate)base -> items(line(0L, 1)), "INVALID_REQUEST"),
			Arguments.of("품목 번호 음수", "{order}", "input-1",
				(LineTemplate)base -> items(line(-1L, 1)), "INVALID_REQUEST"),
			Arguments.of("수량 없음", "{order}", "input-1",
				(LineTemplate)base -> "{\"items\": [{\"orderItemId\": " + base.appleItemId() + "}]}",
				"INVALID_REQUEST"),
			Arguments.of("수량이 정수가 아님", "{order}", "input-1",
				(LineTemplate)base -> "{\"items\": [{\"orderItemId\": " + base.appleItemId() + ", \"quantity\": 1.5}]}",
				"INVALID_REQUEST"),
			Arguments.of("수량 0", "{order}", "input-1",
				(LineTemplate)base -> items(line(base.appleItemId(), 0)), "CANCEL_ITEMS_INVALID")
		);
	}

	// ── 헬퍼 ──

	@FunctionalInterface
	interface LineTemplate {
		/** 본문을 싣지 않으면 null */
		String render(BaseOrder base);
	}

	private static String items(String... lines) {
		return "{\"items\": [" + String.join(", ", lines) + "]}";
	}

	private static String line(Long orderItemId, int quantity) {
		return "{\"orderItemId\": " + orderItemId + ", \"quantity\": " + quantity + "}";
	}

	private JsonNode accepted(Long memberId, Long orderId, String idempotencyKey, String body) throws Exception {
		JsonNode response = perform(cancelRequest(memberId, orderId, idempotencyKey, body), 200);
		assertThat(response.get("code").asText()).isEqualTo("SUCCESS");
		return response.get("data");
	}

	private JsonNode rejected(Long memberId, Long orderId, String idempotencyKey, String body,
		int httpStatus, String code) throws Exception {
		JsonNode response = perform(cancelRequest(memberId, orderId, idempotencyKey, body), httpStatus);
		assertThat(response.get("code").asText()).isEqualTo(code);
		return response;
	}

	private MockHttpServletRequestBuilder cancelRequest(Long memberId, Long orderId, String idempotencyKey,
		String body) {
		MockHttpServletRequestBuilder request = post("/orders/" + orderId + "/cancel")
			.header("Authorization", "Bearer " + TOKEN_PREFIX + memberId)
			.header("Idempotency-Key", idempotencyKey);
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		return request;
	}

	private JsonNode perform(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
		var response = mockMvc.perform(request).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
		return objectMapper.readTree(response.getContentAsString());
	}

	private void assertFullyRefunded(BaseOrder base, JsonNode data) {
		assertThat(data.get("refundStatus").asText()).isEqualTo("SUCCEEDED");
		assertThat(data.get("refundedAmount").asInt()).isEqualTo(APPROVED_AMOUNT);
		assertThat(data.get("remainingAmount").asInt()).isZero();
		assertThat(data.get("status").asText()).isEqualTo("CANCELED");
		assertThat(pgCancels(base)).singleElement().satisfies(cancel -> {
			assertThat(cancel.done()).isTrue();
			assertThat(cancel.amount()).isEqualTo(APPROVED_AMOUNT);
		});
	}

	private List<FakePgCancel> pgCancels(BaseOrder base) {
		return base.pgPaymentKey() == null ? List.of() : pg.pgCancels(base.pgPaymentKey());
	}

	private long pgCanceledAmount(BaseOrder base) {
		return pgCancels(base).stream().filter(FakePgCancel::done).mapToLong(FakePgCancel::amount).sum();
	}

	/** 거부된 요청이 바꾸지 않아야 하는 것. 결제사 취소 내역도 그대로여야 한다 */
	private record Snapshot(
		OrderStatus orderStatus, int appleCancelled, int pearCancelled, int appleStock, int pearStock,
		int refundCount, long refundOpenedAmount, List<FakePgCancel> pgCancels) {
	}

	private Snapshot snapshot(BaseOrder base) {
		return new Snapshot(
			orderPersistence.getOrderStatusById(base.orderId()),
			orderPersistence.getCancelledQuantity(base.appleItemId()),
			orderPersistence.getCancelledQuantity(base.pearItemId()),
			stockOf(base.appleProductId()),
			stockOf(base.pearProductId()),
			refundPersistence.findAll().size(),
			base.paymentId() == null
				? 0L : paymentPersistence.findById(base.paymentId()).orElseThrow().getRefundOpenedAmount(),
			pgCancels(base));
	}

	private int stockOf(Long productId) {
		return stockPersistence.findByProductId(productId).orElseThrow().getQuantity();
	}

	private BaseOrder baseOrder() {
		return baseOrderFor(memberPersistence.save(member()).getId());
	}

	private BaseOrder baseOrderFor(Long memberId) {
		return baseOrderFor(memberId, true, false);
	}

	private BaseOrder baseOrderFor(Long memberId, boolean paid, boolean withRejectedAttempt) {
		return baseOrderFor(memberId, paid, withRejectedAttempt, PgMethod.CARD);
	}

	/**
	 * @param paid               결제 완료 주문으로 만들지. 아니면 결제 전 주문이고 결제가 없다
	 * @param withRejectedAttempt 완료 결제 앞에 승인 금액보다 1천원 많이 승인돼 받아들이지 않은 결제 시도를 둘지
	 * @param method              완료 결제의 결제 수단
	 */
	private BaseOrder baseOrderFor(Long memberId, boolean paid, boolean withRejectedAttempt, PgMethod method) {
		int suffix = ++uniqueSuffix;
		Product apple = productPersistence.save(product(APPLE_UNIT_PRICE));
		Product pear = productPersistence.save(product(PEAR_UNIT_PRICE));
		stockPersistence.save(Stock.create(apple.getId(), 0));
		stockPersistence.save(Stock.create(pear.getId(), 0));

		Order order = directOrder(memberId,
			OrderFixture.line(apple.getId(), APPLE_QUANTITY, APPLE_UNIT_PRICE),
			OrderFixture.line(pear.getId(), 1, PEAR_UNIT_PRICE));
		if (paid) {
			order.completePayment();
		}
		Order savedOrder = orderPersistence.saveAndFlush(order);

		// 그 주문에 없는 품목 번호로 쓸 다른 주문의 품목. 한 회원에게 결제 전 주문은 하나라 취소된 주문으로 둔다.
		Order other = directOrder(memberId, OrderFixture.line(apple.getId(), 1, APPLE_UNIT_PRICE));
		other.cancelBeforePayment();
		Order savedOther = orderPersistence.saveAndFlush(other);

		Long rejectedPaymentId = null;
		if (withRejectedAttempt) {
			Payment rejected = Payment.start(savedOrder.getId(), memberId, PaymentPg.TOSSPAYMENTS,
				"PK-api-rejected-" + suffix, "idem-api-rejected-" + suffix, APPROVED_AMOUNT);
			rejected.markInProgress("pg-payment-api-rejected-" + suffix, LocalDateTime.now());
			Payment inProgress = paymentPersistence.save(rejected);
			Refund rejectionRefund = inProgress.reject(PaymentCloseCode.AMOUNT_MISMATCH,
				approvalOf(inProgress, APPROVED_AMOUNT + 1_000, "pg-tx-api-rejected-" + suffix)).orElseThrow();
			rejectedPaymentId = paymentPersistence.save(inProgress).getId();
			refundPersistence.save(rejectionRefund);
		}

		Long paymentId = null;
		String pgPaymentKey = null;
		if (paid) {
			pgPaymentKey = "pg-payment-api-" + suffix;
			Payment payment = Payment.start(savedOrder.getId(), memberId, PaymentPg.TOSSPAYMENTS,
				"PK-api-" + suffix, "idem-api-" + suffix, APPROVED_AMOUNT);
			payment.markInProgress(pgPaymentKey, LocalDateTime.now());
			payment.succeed(PgApproval.of(
				payment.getPaymentNumber(), pgPaymentKey, APPROVED_AMOUNT, method, "pg-tx-api-" + suffix));
			paymentId = paymentPersistence.save(payment).getId();
			pg.registerPayment(pgPaymentKey, APPROVED_AMOUNT);
		}

		return new BaseOrder(memberId, savedOrder.getId(), paymentId, pgPaymentKey, rejectedPaymentId,
			apple.getId(), pear.getId(),
			savedOrder.getOrderItems().get(0).getId(), savedOrder.getOrderItems().get(1).getId(),
			savedOther.getOrderItems().get(0).getId());
	}

	private Member member() {
		return Member.createUser(
			MemberEmail.from("cancel-api-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com"),
			"password123", MemberUsername.from("u-" + UUID.randomUUID().toString().substring(0, 5)));
	}

	private Product product(int price) {
		return Product.create("상품-" + UUID.randomUUID().toString().substring(0, 6),
			price, null, null, ProductStatus.ON_SALE);
	}

	record BaseOrder(
		Long memberId, Long orderId, Long paymentId, String pgPaymentKey, Long rejectedPaymentId,
		Long appleProductId, Long pearProductId, Long appleItemId, Long pearItemId, Long otherOrderItemId) {
	}
}
