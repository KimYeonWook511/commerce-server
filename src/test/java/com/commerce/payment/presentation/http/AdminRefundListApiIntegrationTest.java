package com.commerce.payment.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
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
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgApproval;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundReason;
import com.commerce.payment.domain.RefundRequester;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundStatus;
import com.commerce.payment.infrastructure.persistence.support.PaymentPersistenceTestSupport;
import com.commerce.payment.infrastructure.persistence.support.RefundPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 운영자 환불 대상 목록을 실제 애플리케이션과 데이터베이스 위에서 본다. 환불 행은 결제를 거치지 않고 열어 원하는
 * 상태와 열린 때로 바로 고친다. 목록은 결제에서 주문 번호와 결제 번호만 읽는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	PaymentPersistenceTestSupport.class,
	RefundPersistenceTestSupport.class
})
class AdminRefundListApiIntegrationTest {

	private static final long AMOUNT = 10_000;
	private static final String ADMIN_TOKEN = "admin";
	private static final String MEMBER_TOKEN = "member";
	private static final Set<String> ROW_FIELDS = Set.of(
		"refundId", "orderId", "paymentNumber", "refundedAmount", "openedAt", "reviewReason", "rejectReason");

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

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
	void setUp() {
		willAnswer(invocation -> switch (invocation.<String>getArgument(0)) {
			case ADMIN_TOKEN -> new AuthenticationContext(1L, Role.ROLE_ADMIN);
			case MEMBER_TOKEN -> new AuthenticationContext(2L, Role.ROLE_USER);
			default -> invocation.callRealMethod();
		}).given(tokenValidator).validate(anyString());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(refundPersistence, paymentPersistence);
	}

	@DisplayName("운영자 환불 대상만 열린 순서로 20개씩 보이고, 진행 중·완료 환불은 없으며, 줄마다 계약의 필드만 있고 구매자 이름·이메일이 없다")
	@Test
	void getReviewRefunds_whenMixedWithOtherStatuses_listsOnlyReviewRefundsInOpenedOrder() throws Exception {
		List<Payment> payments = List.of(savePayment(), savePayment(), savePayment());
		LocalDateTime base = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).minusDays(1);
		List<Integer> openOrder = new ArrayList<>();
		for (int i = 0; i < 21; i++) {
			openOrder.add(i);
		}
		// 식별자 순과 열린 순서가 어긋나게 섞어 연다.
		Collections.shuffle(openOrder, new Random(7));
		Map<Integer, Long> idByOpenedRank = new TreeMap<>();
		for (int rank : openOrder) {
			Refund refund = openRefund(payments.get(rank % payments.size()));
			refundPersistence.overrideManualReview(refund.getId(), RefundReviewCode.UNSETTLED_TOO_LONG);
			// 마지막 둘은 같은 때에 열려 식별자 순으로 놓인다.
			refundPersistence.moveCreatedAt(refund.getId(), base.plusMinutes(Math.min(rank, 19)));
			idByOpenedRank.put(rank, refund.getId());
		}
		List<Long> expectedOrder = new ArrayList<>(idByOpenedRank.values());
		List<Long> tied = new ArrayList<>(expectedOrder.subList(19, 21));
		Collections.sort(tied);
		expectedOrder.set(19, tied.get(0));
		expectedOrder.set(20, tied.get(1));
		List<Long> otherIds = new ArrayList<>();
		for (RefundStatus status : List.of(RefundStatus.READY, RefundStatus.IN_PROGRESS, RefundStatus.UNKNOWN)) {
			Refund refund = openRefund(payments.get(0));
			refundPersistence.overrideStatus(refund.getId(), status);
			refundPersistence.moveCreatedAt(refund.getId(), base.minusHours(2));
			otherIds.add(refund.getId());
		}
		Refund completedAfterReview = openRefund(payments.get(1));
		refundPersistence.overrideCompletedByPg(completedAfterReview.getId(), "pg-tx-done",
			RefundReviewCode.UNSETTLED_TOO_LONG);
		refundPersistence.moveCreatedAt(completedAfterReview.getId(), base.minusHours(2));
		otherIds.add(completedAfterReview.getId());

		JsonNode first = list("1");
		JsonNode second = list("2");

		assertThat(first.get("totalCount").asLong()).isEqualTo(21);
		assertThat(first.get("totalPages").asInt()).isEqualTo(2);
		assertThat(refundIds(first)).containsExactlyElementsOf(expectedOrder.subList(0, 20));
		assertThat(second.get("totalCount").asLong()).isEqualTo(21);
		assertThat(second.get("totalPages").asInt()).isEqualTo(2);
		assertThat(refundIds(second)).containsExactlyElementsOf(expectedOrder.subList(20, 21));
		assertThat(refundIds(first)).doesNotContainAnyElementsOf(otherIds);
		for (JsonNode row : first.get("refunds")) {
			assertThat(fieldNames(row)).isEqualTo(ROW_FIELDS);
			assertThat(row.get("refundedAmount").asLong()).isEqualTo(AMOUNT);
			assertThat(row.get("reviewReason").asText()).isEqualTo("NOT_COMPLETED");
			assertThat(row.get("rejectReason").isNull()).isTrue();
		}
		JsonNode firstRow = first.get("refunds").get(0);
		Payment firstPayment = payments.get(0);
		assertThat(firstRow.get("orderId").asLong()).isEqualTo(firstPayment.getOrderId());
		assertThat(firstRow.get("paymentNumber").asText()).isEqualTo(firstPayment.getPaymentNumber());
		assertThat(LocalDateTime.parse(firstRow.get("openedAt").asText())).isEqualTo(base);
		then(paymentGatewayPort).shouldHaveNoInteractions();
	}

	@DisplayName("페이지 번호를 주지 않으면 1쪽이고, 환불이 없는 쪽은 빈 목록이다")
	@Test
	void getReviewRefunds_whenPageMissingOrBeyondLast_returnsFirstOrEmpty() throws Exception {
		Payment payment = savePayment();
		Refund refund = openRefund(payment);
		refundPersistence.overrideManualReview(refund.getId(), RefundReviewCode.UNSETTLED_TOO_LONG);

		JsonNode withoutPage = list(null);
		JsonNode beyond = list("3");

		assertThat(refundIds(withoutPage)).containsExactly(refund.getId());
		assertThat(beyond.get("totalCount").asLong()).isEqualTo(1);
		assertThat(beyond.get("totalPages").asInt()).isEqualTo(1);
		assertThat(beyond.get("refunds")).isEmpty();
	}

	@DisplayName("이유는 까닭마다 NOT_COMPLETED·PG_REJECTED 중 하나이고, 환불 거절 사유를 남기지 않은 이미 넘어가 있던 행은 결제사 거절이어도 환불 거절 사유가 null이다")
	@Test
	void getReviewRefunds_showsReasonFromReviewCodeAndNullRejectReasonForExistingRows() throws Exception {
		Payment payment = savePayment();
		Map<RefundReviewCode, Long> idByCode = new EnumMap<>(RefundReviewCode.class);
		for (RefundReviewCode code : RefundReviewCode.values()) {
			Refund refund = openRefund(payment);
			refundPersistence.overrideManualReview(refund.getId(), code);
			idByCode.put(code, refund.getId());
		}
		Refund rejectedWithMessage = openRefund(payment);
		refundPersistence.overrideManualReview(rejectedWithMessage.getId(), RefundReviewCode.PG_REFUND_REJECTED,
			"환불이 거절되었습니다.");

		JsonNode page = list("1");

		Map<Long, JsonNode> rowById = new HashMap<>();
		page.get("refunds").forEach(row -> rowById.put(row.get("refundId").asLong(), row));
		assertThat(rowById).hasSize(RefundReviewCode.values().length + 1);
		idByCode.forEach((code, id) -> {
			assertThat(rowById.get(id).get("reviewReason").asText()).as(code.name())
				.isEqualTo(code.reason().name()).isIn("NOT_COMPLETED", "PG_REJECTED");
			assertThat(rowById.get(id).get("rejectReason").isNull()).as(code.name()).isTrue();
		});
		JsonNode withMessage = rowById.get(rejectedWithMessage.getId());
		assertThat(withMessage.get("reviewReason").asText()).isEqualTo("PG_REJECTED");
		assertThat(withMessage.get("rejectReason").asText()).isEqualTo("환불이 거절되었습니다.");
	}

	@DisplayName("페이지 번호가 0·음수·숫자가 아니면 INVALID_REQUEST다")
	@Test
	void getReviewRefunds_whenPageInvalid_returnsInvalidRequest() throws Exception {
		for (String page : List.of("0", "-1", "abc")) {
			MockHttpServletResponse response = perform(ADMIN_TOKEN, page);

			assertThat(response.getStatus()).as(page).isEqualTo(400);
			assertThat(code(response)).as(page).isEqualTo("INVALID_REQUEST");
		}
	}

	@DisplayName("로그인하지 않으면 UNAUTHORIZED, 운영자가 아니면 FORBIDDEN이고 잘못된 페이지 번호여도 같으며 결제사를 부르지 않는다")
	@Test
	void getReviewRefunds_whenNotAdmin_rejectsBeforeReadingPage() throws Exception {
		Payment payment = savePayment();
		Refund refund = openRefund(payment);
		refundPersistence.overrideManualReview(refund.getId(), RefundReviewCode.UNSETTLED_TOO_LONG);

		for (String page : List.of("1", "0", "abc")) {
			MockHttpServletResponse anonymous = perform(null, page);
			MockHttpServletResponse member = perform(MEMBER_TOKEN, page);

			assertThat(anonymous.getStatus()).as(page).isEqualTo(401);
			assertThat(code(anonymous)).as(page).isEqualTo("UNAUTHORIZED");
			assertThat(member.getStatus()).as(page).isEqualTo(403);
			assertThat(code(member)).as(page).isEqualTo("FORBIDDEN");
			assertThat(member.getContentAsString()).doesNotContain(payment.getPaymentNumber());
		}
		then(paymentGatewayPort).shouldHaveNoInteractions();
	}

	// ── 헬퍼 ──

	private JsonNode list(String page) throws Exception {
		MockHttpServletResponse response = perform(ADMIN_TOKEN, page);
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
		JsonNode json = objectMapper.readTree(response.getContentAsString());
		assertThat(json.get("code").asText()).isEqualTo("SUCCESS");
		return json.get("data");
	}

	private MockHttpServletResponse perform(String token, String page) throws Exception {
		MockHttpServletRequestBuilder request = get("/admin/refunds");
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		if (page != null) {
			request.param("page", page);
		}
		return mockMvc.perform(request).andReturn().getResponse();
	}

	private String code(MockHttpServletResponse response) throws Exception {
		return objectMapper.readTree(response.getContentAsString()).get("code").asText();
	}

	private static List<Long> refundIds(JsonNode page) {
		return StreamSupport.stream(page.get("refunds").spliterator(), false)
			.map(row -> row.get("refundId").asLong())
			.toList();
	}

	private static Set<String> fieldNames(JsonNode row) {
		Set<String> names = new HashSet<>();
		row.fieldNames().forEachRemaining(names::add);
		return names;
	}

	private Payment savePayment() {
		int suffix = ++uniqueSuffix;
		Payment payment = Payment.start(
			300L + suffix, 400L + suffix, PaymentPg.TOSSPAYMENTS, "PK-list-" + suffix, "idem-list-" + suffix, AMOUNT);
		payment.markInProgress("pg-payment-list-" + suffix, LocalDateTime.now());
		payment.succeed(PgApproval.of(
			payment.getPaymentNumber(), "pg-payment-list-" + suffix, AMOUNT, PgMethod.CARD, "pg-tx-list-" + suffix));
		return paymentPersistence.save(payment);
	}

	/** 그 결제의 환불 행. 한도와 상관없이 여러 건을 쌓으려고 결제를 거치지 않고 연다 */
	private Refund openRefund(Payment payment) {
		String key = UUID.randomUUID().toString().replace("-", "");
		return refundPersistence.save(Refund.open(payment.getId(), payment.getMemberId(), "RF-" + key,
			RefundRequester.MEMBER, "list-" + key, AMOUNT, RefundReason.ORDER_CANCELED));
	}
}
