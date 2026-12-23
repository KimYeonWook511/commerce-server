package com.commerce.stock.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.domain.repository.StockHistoryRepository;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** 운영자의 재고 요청을 실제 애플리케이션과 DB 위에서 HTTP로 보내, 거부된 뒤 재고와 이력이 그대로인지까지 본다. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class AdminStockApiIntegrationTest {

	private static final String OPERATOR_A = "operator-a";
	private static final String OPERATOR_B = "operator-b";
	private static final String BUYER = "buyer";
	private static final String MISSING_PRODUCT = "9223372036854775807";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@MockitoSpyBean
	private StockHistoryRepository stockHistoryRepository;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	private long operatorAId;
	private long operatorBId;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		operatorAId = login(OPERATOR_A, "operatora", Role.ROLE_ADMIN);
		operatorBId = login(OPERATOR_B, "operatorb", Role.ROLE_ADMIN);
		login(BUYER, "buyer", Role.ROLE_USER);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(stockPersistence, productPersistence, memberPersistence);
	}

	// ── 재고 조회 ─────────────────────────────────────────────

	@DisplayName("재고가 7이면 7과 품절로 보이지 않음을, 한 번도 재고를 바꾸지 않은 상품은 0과 품절로 보임을 받는다")
	@Test
	void getStock_whenStockExistsOrNeverChanged_returnsQuantityAndSoldOut() throws Exception {
		assertStock(product(7), 7, false);
		assertStock(product(0), 0, true);
	}

	@DisplayName("재고가 있어도 판매 상태가 품절이면 품절로 보인다")
	@Test
	void getStock_whenStatusIsSoldOut_returnsSoldOut() throws Exception {
		assertStock(product("SOLD_OUT", 7), 7, true);
	}

	// ── 늘리기와 줄이기 ─────────────────────────────────────────────

	@DisplayName("입고로 늘리면 응답과 다음 조회가 바뀐 재고 수량이다. 한 번도 재고를 바꾸지 않은 상품도 0에서 늘어난다")
	@Test
	void increase_whenInbound_returnsAndShowsIncreasedStock() throws Exception {
		long product = product(5);
		long neverChanged = product(0);

		assertThat(accepted(increase(product, "key-1", "INBOUND", 10))).isEqualTo(15);
		assertStock(product, 15, false);
		assertThat(accepted(increase(neverChanged, "key-2", "INBOUND", 3))).isEqualTo(3);
		assertStock(neverChanged, 3, false);
	}

	@DisplayName("폐기로 줄이고, 모자라면 STOCK_NOT_ENOUGH로 거부되어 그대로며, 0이 되면 품절로 보이지만 판매 상태는 그대로다")
	@Test
	void decrease_whenDisposal_decreasesUntilZeroAndRejectsShortage() throws Exception {
		long product = product(15);

		assertThat(accepted(decrease(product, "key-1", "DISPOSAL", 4))).isEqualTo(11);
		assertRejectedWithoutChange(product, decrease(product, "key-2", "DISPOSAL", 12), 409, "STOCK_NOT_ENOUGH");
		assertStock(product, 11, false);

		assertThat(accepted(decrease(product, "key-3", "DISPOSAL", 11))).isZero();
		assertStock(product, 0, true);
		JsonNode detail = perform(OPERATOR_A, get("/admin/products/" + product), 200).get("data");
		assertThat(detail.get("status").asText()).isEqualTo("ON_SALE");
	}

	@DisplayName("한 번도 재고를 바꾸지 않은 상품을 줄이면 STOCK_NOT_ENOUGH이고 이력이 남지 않는다")
	@Test
	void decrease_whenNeverChanged_rejectsWithoutHistory() throws Exception {
		long product = product(0);

		assertRejectedWithoutChange(product, decrease(product, "key", "DISPOSAL", 1), 409, "STOCK_NOT_ENOUGH");
		assertThat(stockPersistence.findHistories(product)).isEmpty();
	}

	@DisplayName("재고 상한을 넘게 늘리면 STOCK_LIMIT_EXCEEDED로 거부되어 그대로고, 재고 상한까지는 늘어난다")
	@Test
	void increase_whenLimitExceeded_rejectsAndAcceptsUpToLimit() throws Exception {
		long product = product(999_995);

		assertRejectedWithoutChange(product, increase(product, "key", "INBOUND", 10), 409, "STOCK_LIMIT_EXCEEDED");
		assertThat(accepted(increase(product, "key", "INBOUND", 5))).isEqualTo(1_000_000);
		assertStock(product, 1_000_000, false);
	}

	@DisplayName("입력 제약을 어긴 늘리기·줄이기는 거부되고 재고와 이력이 그대로다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 0}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 10001}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 1.5}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 4294967297}",
		"{\"reason\": \"ORDER_CANCELED\", \"quantity\": 1}",
		"{\"reason\": \"UNKNOWN\", \"quantity\": 1}",
		"{\"quantity\": 1}",
		"{\"reason\": \"ADJUSTMENT\", \"quantity\": 1, \"memo\": 1}"
	})
	void change_whenValueBreaksRule_changesNothing(String body) throws Exception {
		long product = product(20_000);

		assertRejectedWithoutChange(product, change(product, "increase", "key", body), 400, "INVALID_REQUEST");
		assertRejectedWithoutChange(product, change(product, "decrease", "key", body), 400, "INVALID_REQUEST");
	}

	@DisplayName("늘리기에 폐기를, 줄이기에 입고를 싣거나 재고 멱등 키가 없으면 거부되고 재고와 이력이 그대로다")
	@Test
	void change_whenReasonNotForActionOrKeyMissing_changesNothing() throws Exception {
		long product = product(5);

		assertRejectedWithoutChange(product, increase(product, "key", "DISPOSAL", 1), 400, "INVALID_REQUEST");
		assertRejectedWithoutChange(product, decrease(product, "key", "INBOUND", 1), 400, "INVALID_REQUEST");
		assertRejectedWithoutChange(product, increase(product, null, "INBOUND", 1), 400, "INVALID_REQUEST");
	}

	@DisplayName("변경 수량 1과 10,000, 앞뒤 공백을 떼면 100자인 메모, 공백뿐인 메모, 두 동작의 조정은 받아들여지고 이력에 다듬은 메모가 남는다")
	@Test
	void change_whenValuesAtBoundary_acceptsAndRecordsNormalizedMemo() throws Exception {
		long product = product(0);
		String longestMemo = "가".repeat(100);

		assertThat(accepted(increase(product, "k".repeat(64), "ADJUSTMENT", 10_000, "  " + longestMemo + "  ")))
			.isEqualTo(10_000);
		assertThat(accepted(decrease(product, "key", "ADJUSTMENT", 1, "   "))).isEqualTo(9_999);

		JsonNode histories = histories(product, 1).get("histories");
		assertThat(histories.get(0).get("memo").isNull()).isTrue();
		assertThat(histories.get(1).get("memo").asText()).isEqualTo(longestMemo);
	}

	// ── 재고 멱등 키 ─────────────────────────────────────────────

	@DisplayName("같은 재고 멱등 키로 같은 입고를 다시 보내면 재고는 한 번만 늘고 두 응답이 같으며 이력은 하나다")
	@Test
	void increase_whenSameKeyRepeated_appliesOnce() throws Exception {
		long product = product(5);

		JsonNode first = perform(OPERATOR_A, increase(product, "key", "INBOUND", 10), 200);
		JsonNode second = perform(OPERATOR_A, increase(product, "key", "INBOUND", 10), 200);

		assertThat(second).isEqualTo(first);
		assertStock(product, 15, false);
		assertThat(stockPersistence.findHistories(product)).hasSize(1);
	}

	@DisplayName("다시 보낼 때까지 다른 재고 변경이 끼거나 상품이 삭제됐어도 처음의 바뀐 뒤 재고 수량을 받고 재고는 그대로다")
	@Test
	void change_whenRepeatedAfterOtherChangeOrDelete_returnsFirstResult() throws Exception {
		long product = product(5);
		assertThat(accepted(increase(product, "in", "INBOUND", 10))).isEqualTo(15);
		assertThat(accepted(decrease(product, "out", "DISPOSAL", 15))).isZero();

		assertThat(accepted(increase(product, "in", "INBOUND", 10))).isEqualTo(15);
		assertThat(accepted(decrease(product, "out", "DISPOSAL", 15))).isZero();
		assertStock(product, 0, true);

		deleteProduct(product);
		assertThat(accepted(increase(product, "in", "INBOUND", 10))).isEqualTo(15);
		assertThat(accepted(decrease(product, "out", "DISPOSAL", 15))).isZero();
		assertThat(storedQuantity(product)).isZero();
		assertThat(stockPersistence.findHistories(product)).hasSize(2);
	}

	@DisplayName("묶인 재고 멱등 키로 다른 상품·변경 수량·메모를 보내면 STOCK_IDEMPOTENCY_KEY_CONFLICT이고 재고가 그대로다. 메모의 앞뒤 공백만 다르면 처음 응답을 받는다")
	@Test
	void change_whenKeyBoundToOtherContent_rejects() throws Exception {
		long shirt = product(0);
		long pants = product(10);
		assertThat(accepted(increase(shirt, "key", "INBOUND", 100, "memo"))).isEqualTo(100);

		String conflict = "STOCK_IDEMPOTENCY_KEY_CONFLICT";
		assertRejectedWithoutChange(pants, decrease(pants, "key", "DISPOSAL", 5), 409, conflict);
		assertRejectedWithoutChange(shirt, increase(shirt, "key", "INBOUND", 50, "memo"), 409, conflict);
		assertRejectedWithoutChange(shirt, increase(shirt, "key", "INBOUND", 100, "other"), 409, conflict);
		assertRejectedWithoutChange(shirt, increase(shirt, "key", "INBOUND", 100), 409, conflict);

		assertThat(accepted(increase(shirt, "key", "INBOUND", 100, "  memo "))).isEqualTo(100);
		assertStock(shirt, 100, false);
	}

	@DisplayName("재고가 모자라 거부된 줄이기의 재고 멱등 키로 수량을 고쳐 보내면 받아들여진다")
	@Test
	void decrease_whenKeyWasRejected_acceptsCorrectedChange() throws Exception {
		long product = product(3);

		assertRejectedWithoutChange(product, decrease(product, "key", "DISPOSAL", 4), 409, "STOCK_NOT_ENOUGH");
		assertThat(accepted(decrease(product, "key", "DISPOSAL", 3))).isZero();
	}

	@DisplayName("입고가 받아들여지고 폐기가 낀 뒤 다시 보내면 늘지 않고, 새 재고 멱등 키로 보낸 변경은 모두 반영된다")
	@Test
	void increase_whenRepeatedOrNewKey_appliesNewKeysOnly() throws Exception {
		long product = product(0);
		accepted(increase(product, "first", "INBOUND", 10));
		accepted(decrease(product, "disposal", "DISPOSAL", 4));

		accepted(increase(product, "first", "INBOUND", 10));
		assertStock(product, 6, false);

		assertThat(accepted(increase(product, "second", "INBOUND", 10))).isEqualTo(16);
		assertThat(accepted(increase(product, "third", "INBOUND", 20))).isEqualTo(36);
		assertStock(product, 36, false);
	}

	@DisplayName("대소문자만 다른 두 재고 멱등 키는 다른 키라 둘 다 반영된다")
	@Test
	void increase_whenKeysDifferOnlyInCase_appliesBoth() throws Exception {
		long product = product(0);

		accepted(increase(product, "stock-key", "INBOUND", 10));
		accepted(increase(product, "STOCK-KEY", "INBOUND", 10));

		assertStock(product, 20, false);
	}

	@DisplayName("두 운영자가 같은 재고 멱등 키로 같은 입고를 보내면 둘 다 반영되고 이력 두 줄에 각자의 회원 번호가 있다")
	@Test
	void increase_whenOperatorsShareKey_appliesBoth() throws Exception {
		long product = product(0);

		perform(OPERATOR_A, increase(product, "key", "INBOUND", 10), 200);
		perform(OPERATOR_B, increase(product, "key", "INBOUND", 10), 200);

		assertStock(product, 20, false);
		JsonNode histories = histories(product, 1).get("histories");
		assertThat(histories).hasSize(2);
		assertThat(histories.get(0).get("operator").get("memberId").asLong()).isEqualTo(operatorBId);
		assertThat(histories.get(1).get("operator").get("memberId").asLong()).isEqualTo(operatorAId);
	}

	@DisplayName("이력 저장이 실패하면 INTERNAL_ERROR이고 재고와 이력이 그대로며, 같은 재고 멱등 키로 다시 보내면 한 번 받아들여진다")
	@Test
	void increase_whenHistorySaveFails_rollsBackAndKeyStaysUsable() throws Exception {
		long product = product(5);
		willAnswer(invocation -> {
			invocation.callRealMethod();
			throw new DataAccessResourceFailureException("stock history save failed");
		}).willCallRealMethod().given(stockHistoryRepository).save(any());

		assertRejectedWithoutChange(product, increase(product, "key", "INBOUND", 10), 500, "INTERNAL_ERROR");

		assertThat(accepted(increase(product, "key", "INBOUND", 10))).isEqualTo(15);
		assertThat(accepted(increase(product, "key", "INBOUND", 10))).isEqualTo(15);
		assertStock(product, 15, false);
		assertThat(stockPersistence.findHistories(product)).hasSize(1);
	}

	// ── 이력 조회 ─────────────────────────────────────────────

	@DisplayName("운영자의 이력 줄에 회원 번호·이름·메모·처리한 때가 있고, 메모를 적지 않았으면 메모가, 언제나 주문 번호가 null이다")
	@Test
	void getHistories_whenChangedByOperator_returnsOperatorMemoAndTime() throws Exception {
		long product = product(5);
		OffsetDateTime before = OffsetDateTime.now(ZoneId.systemDefault()).truncatedTo(ChronoUnit.SECONDS);
		accepted(increase(product, "key-1", "INBOUND", 10, "restock"));
		accepted(decrease(product, "key-2", "DISPOSAL", 3));
		OffsetDateTime after = OffsetDateTime.now(ZoneId.systemDefault());

		JsonNode histories = histories(product, 1).get("histories");

		assertThat(histories).hasSize(2);
		JsonNode disposal = histories.get(0);
		assertThat(disposal.get("changeQuantity").asInt()).isEqualTo(-3);
		assertThat(disposal.get("stockQuantity").asInt()).isEqualTo(12);
		assertThat(disposal.get("reason").asText()).isEqualTo("DISPOSAL");
		assertThat(disposal.get("memo").isNull()).isTrue();
		JsonNode inbound = histories.get(1);
		assertThat(inbound.get("changeQuantity").asInt()).isEqualTo(10);
		assertThat(inbound.get("stockQuantity").asInt()).isEqualTo(15);
		assertThat(inbound.get("reason").asText()).isEqualTo("INBOUND");
		assertThat(inbound.get("memo").asText()).isEqualTo("restock");
		for (JsonNode history : histories) {
			assertThat(history.get("operator").get("memberId").asLong()).isEqualTo(operatorAId);
			assertThat(history.get("operator").get("username").asText()).isEqualTo("operatora");
			assertThat(history.get("orderId").isNull()).isTrue();
			String changedAt = history.get("changedAt").asText();
			assertThat(changedAt).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(Z|[+-]\\d{2}:\\d{2})");
			assertThat(OffsetDateTime.parse(changedAt)).isBetween(before, after);
		}
	}

	@DisplayName("이력이 45줄이면 20·20·5줄로 나뉘고 4페이지는 빈 목록이며, 만든 때가 모두 같아도 조회마다 순서가 같고 덧셈이 맞는다")
	@Test
	void getHistories_whenFortyFive_pagesInProcessedOrder() throws Exception {
		long product = product(0);
		for (int i = 1; i <= 45; i++) {
			accepted(i % 3 == 0
				? decrease(product, "key-" + i, "DISPOSAL", 1)
				: increase(product, "key-" + i, "INBOUND", i));
		}
		stockPersistence.alignHistoryCreatedAt(product, LocalDateTime.of(2026, 12, 23, 10, 0));

		List<JsonNode> pages = List.of(
			histories(product, 1), histories(product, 2), histories(product, 3), histories(product, 4));

		assertThat(pages).extracting(page -> page.get("histories").size()).containsExactly(20, 20, 5, 0);
		assertThat(pages).allSatisfy(page -> {
			assertThat(page.get("totalCount").asLong()).isEqualTo(45);
			assertThat(page.get("totalPages").asLong()).isEqualTo(3);
		});
		assertThat(histories(product, 2)).isEqualTo(pages.get(1));
		List<JsonNode> all = pages.stream()
			.flatMap(page -> StreamSupport.stream(page.get("histories").spliterator(), false))
			.toList();
		assertThat(all.get(0).get("stockQuantity").asInt()).isEqualTo(storedQuantity(product));
		for (int i = 0; i < all.size(); i++) {
			int below = i + 1 < all.size() ? all.get(i + 1).get("stockQuantity").asInt() : 0;
			assertThat(all.get(i).get("stockQuantity").asInt())
				.isEqualTo(below + all.get(i).get("changeQuantity").asInt());
		}
	}

	@DisplayName("이력이 없으면 빈 목록과 0·0을 받고, 페이지 번호 0은 data.page와 함께 INVALID_REQUEST다")
	@Test
	void getHistories_whenNoHistoryOrPageZero_returnsEmptyOrRejects() throws Exception {
		long product = product(5);

		JsonNode page = histories(product, 1);
		assertThat(page.get("histories")).isEmpty();
		assertThat(page.get("totalCount").asLong()).isZero();
		assertThat(page.get("totalPages").asLong()).isZero();

		JsonNode rejected = perform(OPERATOR_A, historiesRequest(product, "0"), 400);
		assertThat(rejected.get("code").asText()).isEqualTo("INVALID_REQUEST");
		assertThat(rejected.get("data")).hasSize(1);
		assertThat(rejected.get("data").get("page").isTextual()).isTrue();
	}

	@DisplayName("페이지 번호가 64비트를 넘으면 빈 목록과 전체 이력 수를 받는다")
	@Test
	void getHistories_whenPageOver64Bits_returnsEmptyPageWithTotal() throws Exception {
		long product = product(0);
		accepted(increase(product, "key", "INBOUND", 1));

		JsonNode page = perform(OPERATOR_A, historiesRequest(product, "18446744073709551617"), 200).get("data");

		assertThat(page.get("histories")).isEmpty();
		assertThat(page.get("totalCount").asLong()).isEqualTo(1);
		assertThat(page.get("totalPages").asLong()).isEqualTo(1);
	}

	@DisplayName("늘리고 줄인 응답을 받은 뒤 이력의 맨 위와 상품 상세에 바뀐 재고가 보인다")
	@Test
	void change_whenAccepted_isVisibleInHistoryAndProductDetail() throws Exception {
		long product = product(0);

		accepted(increase(product, "in", "INBOUND", 5));
		JsonNode top = histories(product, 1).get("histories").get(0);
		assertThat(top.get("reason").asText()).isEqualTo("INBOUND");
		assertThat(top.get("changeQuantity").asInt()).isEqualTo(5);
		assertProductDetail(product, 5, false);

		accepted(decrease(product, "out", "DISPOSAL", 5));
		assertProductDetail(product, 0, true);
	}

	// ── 상품이 없거나 판매하지 않을 때 ─────────────────────────────────────────────

	@DisplayName("판매 중지 상품의 재고도 조회하고 늘리고 줄일 수 있다")
	@Test
	void anyRequest_whenProductStopped_works() throws Exception {
		long product = product("STOPPED", 5);

		assertThat(accepted(increase(product, "in", "INBOUND", 10))).isEqualTo(15);
		assertThat(accepted(decrease(product, "out", "DISPOSAL", 4))).isEqualTo(11);
		assertStock(product, 11, false);
		assertThat(histories(product, 1).get("totalCount").asLong()).isEqualTo(2);
	}

	@DisplayName("삭제한 상품은 네 요청과 페이지 번호 0의 이력 조회 모두 PRODUCT_NOT_FOUND이고 재고와 이력이 그대로다")
	@Test
	void anyRequest_whenProductDeleted_returnsNotFound() throws Exception {
		long product = product(5);
		accepted(increase(product, "before-delete", "INBOUND", 1));
		deleteProduct(product);

		assertAllNotFound(String.valueOf(product));
		assertThat(storedQuantity(product)).isEqualTo(6);
		assertThat(stockPersistence.findHistories(product)).hasSize(1);
	}

	@DisplayName("없는 상품 번호이거나 경로의 상품 번호가 양의 정수가 아니거나 64비트를 넘으면 네 요청 모두 PRODUCT_NOT_FOUND다")
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {MISSING_PRODUCT, "abc", "0", "-1", "9223372036854775808"})
	void anyRequest_whenProductMissing_returnsNotFound(String productId) throws Exception {
		assertAllNotFound(productId);
	}

	// ── 거부 조건이 겹칠 때 ─────────────────────────────────────────────

	@DisplayName("로그인하지 않고 틀린 값을 보내면 UNAUTHORIZED, 운영자가 아닌 회원이 틀린 값을 보내면 FORBIDDEN이다")
	@Test
	void anyRequest_whenNotOperatorAndValueInvalid_checksAuthorizationFirst() throws Exception {
		long product = product(5);
		List<MockHttpServletRequestBuilder> requests = List.of(
			change(product, "increase", "key", "{\"quantity\": 0}"),
			increase(product, null, "INBOUND", 1),
			historiesRequest(product, "0"),
			change("abc", "decrease", null, "[]"));

		for (MockHttpServletRequestBuilder request : requests) {
			assertCode(perform(null, request, 401), "UNAUTHORIZED");
			assertCode(perform(BUYER, request, 403), "FORBIDDEN");
		}
		assertThat(storedQuantity(product)).isEqualTo(5);
	}

	@DisplayName("경로가 abc이고 변경 수량이 0이면 INVALID_REQUEST, 경로가 abc이고 페이지 번호가 0이면 PRODUCT_NOT_FOUND다")
	@Test
	void anyRequest_whenPathAndValueInvalid_followsDecisionOrder() throws Exception {
		assertCode(perform(OPERATOR_A,
			change("abc", "increase", "key", "{\"reason\": \"INBOUND\", \"quantity\": 0}"), 400), "INVALID_REQUEST");
		assertCode(perform(OPERATOR_A, historiesRequest("abc", "0"), 404), "PRODUCT_NOT_FOUND");
	}

	@DisplayName("다른 상품에 묶인 재고 멱등 키로 삭제한 상품이나 abc의 변경을 보내면 STOCK_IDEMPOTENCY_KEY_CONFLICT다")
	@Test
	void change_whenKeyBoundAndProductMissing_checksKeyFirst() throws Exception {
		long bound = product(0);
		long deleted = product(5);
		accepted(increase(bound, "key", "INBOUND", 10));
		deleteProduct(deleted);

		for (String productId : List.of(String.valueOf(deleted), "abc")) {
			assertCode(perform(OPERATOR_A, change(productId, "increase", "key",
				"{\"reason\": \"INBOUND\", \"quantity\": 10}"), 409), "STOCK_IDEMPOTENCY_KEY_CONFLICT");
		}
		assertThat(storedQuantity(deleted)).isEqualTo(5);
	}

	// ── 없앤 API ─────────────────────────────────────────────

	@DisplayName("초기 재고 만들기 요청은 성공 응답을 받지 않고 재고와 이력이 그대로다")
	@Test
	void createInitialStock_whenRequested_isNotAcceptedAndChangesNothing() throws Exception {
		long product = product(5);

		int status = mockMvc.perform(post("/admin/products/" + product + "/stock")
				.header("Authorization", "Bearer " + OPERATOR_A)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"quantity\": 10, \"reason\": \"INBOUND\"}"))
			.andReturn().getResponse().getStatus();

		assertThat(HttpStatus.valueOf(status).isError()).isTrue();
		assertThat(stockPersistence.count()).isEqualTo(1);
		assertThat(storedQuantity(product)).isEqualTo(5);
		assertThat(stockPersistence.findHistories(product)).isEmpty();
	}

	// ── 확인 ─────────────────────────────────────────────

	private void assertStock(long productId, int stockQuantity, boolean soldOut) throws Exception {
		JsonNode stock = perform(OPERATOR_A, get("/admin/products/" + productId + "/stock"), 200).get("data");
		assertThat(stock.get("productId").asLong()).isEqualTo(productId);
		assertThat(stock.get("stockQuantity").asInt()).isEqualTo(stockQuantity);
		assertThat(stock.get("soldOut").asBoolean()).isEqualTo(soldOut);
	}

	private void assertProductDetail(long productId, int stockQuantity, boolean soldOut) throws Exception {
		JsonNode detail = perform(null, get("/products/" + productId), 200).get("data");
		assertThat(detail.get("stockQuantity").asInt()).isEqualTo(stockQuantity);
		assertThat(detail.get("soldOut").asBoolean()).isEqualTo(soldOut);
	}

	/** 거부를 받은 뒤 보낸 재고 조회와 이력 조회가 요청 전과 같은지 본다 */
	private void assertRejectedWithoutChange(
		long productId, MockHttpServletRequestBuilder request, int status, String code
	) throws Exception {
		JsonNode stockBefore = perform(OPERATOR_A, get("/admin/products/" + productId + "/stock"), 200);
		JsonNode historiesBefore = histories(productId, 1);

		assertCode(perform(OPERATOR_A, request, status), code);

		assertThat(perform(OPERATOR_A, get("/admin/products/" + productId + "/stock"), 200)).isEqualTo(stockBefore);
		assertThat(histories(productId, 1)).isEqualTo(historiesBefore);
	}

	private void assertAllNotFound(String productId) throws Exception {
		String inbound = "{\"reason\": \"INBOUND\", \"quantity\": 1}";
		String disposal = "{\"reason\": \"DISPOSAL\", \"quantity\": 1}";
		for (MockHttpServletRequestBuilder request : List.of(
			get("/admin/products/" + productId + "/stock"),
			change(productId, "increase", "not-found-in", inbound),
			change(productId, "decrease", "not-found-out", disposal),
			historiesRequest(productId, "1"),
			historiesRequest(productId, "0"))) {
			assertCode(perform(OPERATOR_A, request, 404), "PRODUCT_NOT_FOUND");
		}
	}

	private static void assertCode(JsonNode response, String code) {
		assertThat(response.get("code").asText()).isEqualTo(code);
	}

	// ── 요청 ─────────────────────────────────────────────

	private int accepted(MockHttpServletRequestBuilder request) throws Exception {
		return perform(OPERATOR_A, request, 200).get("data").get("stockQuantity").asInt();
	}

	private JsonNode histories(long productId, int page) throws Exception {
		return perform(OPERATOR_A, historiesRequest(productId, String.valueOf(page)), 200).get("data");
	}

	private static MockHttpServletRequestBuilder historiesRequest(Object productId, String page) {
		return get("/admin/products/" + productId + "/stock/histories").param("page", page);
	}

	private MockHttpServletRequestBuilder increase(long productId, String key, String reason, int quantity) {
		return increase(productId, key, reason, quantity, null);
	}

	private MockHttpServletRequestBuilder increase(long productId, String key, String reason, int quantity, String memo) {
		return change(productId, "increase", key, body(reason, quantity, memo));
	}

	private MockHttpServletRequestBuilder decrease(long productId, String key, String reason, int quantity) {
		return decrease(productId, key, reason, quantity, null);
	}

	private MockHttpServletRequestBuilder decrease(long productId, String key, String reason, int quantity, String memo) {
		return change(productId, "decrease", key, body(reason, quantity, memo));
	}

	private String body(String reason, int quantity, String memo) {
		return objectMapper.createObjectNode().put("reason", reason).put("quantity", quantity).put("memo", memo).toString();
	}

	private static MockHttpServletRequestBuilder change(Object productId, String action, String key, String body) {
		MockHttpServletRequestBuilder request = post("/admin/products/" + productId + "/stock/" + action)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body);
		return key == null ? request : request.header("Idempotency-Key", key);
	}

	/** 토큰이 null이면 로그인하지 않은 요청이다 */
	private JsonNode perform(String token, MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
		var response = mockMvc.perform(servletContext -> {
			var servletRequest = request.buildRequest(servletContext);
			if (token != null) {
				servletRequest.addHeader("Authorization", "Bearer " + token);
			}
			return servletRequest;
		}).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
		return objectMapper.readTree(response.getContentAsString());
	}

	// ── 준비 ─────────────────────────────────────────────

	private long login(String token, String username, Role role) {
		long memberId = memberPersistence.save(Member.createUser(
			MemberEmail.from(username + "@example.com"), "password123", MemberUsername.from(username))).getId();
		willReturn(new AuthenticationContext(memberId, role)).given(tokenValidator).validate(token);
		return memberId;
	}

	private long product(int stockQuantity) throws Exception {
		return product("ON_SALE", stockQuantity);
	}

	/** 상품을 등록하고, 처음 재고는 이력을 남기지 않고 넣는다 */
	private long product(String status, int stockQuantity) throws Exception {
		long productId = perform(OPERATOR_A, post("/admin/products").contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\": \"product\", \"price\": 10000, \"status\": \"" + status + "\"}"), 201)
			.get("data").get("productId").asLong();
		if (stockQuantity > 0) {
			stockPersistence.changeQuantity(productId, stockQuantity);
		}
		return productId;
	}

	private void deleteProduct(long productId) throws Exception {
		perform(OPERATOR_A, delete("/admin/products/" + productId), 200);
	}

	private int storedQuantity(long productId) {
		return stockPersistence.findByProductId(productId).orElseThrow().getQuantity();
	}
}
