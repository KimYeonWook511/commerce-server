package com.commerce.payment.infrastructure.pg.naverpay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgHistoryResult;
import com.commerce.payment.application.port.dto.PgHistoryScope;
import com.commerce.payment.application.port.dto.PgOutcome;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.infrastructure.pg.naverpay.client.GatewayClient;
import com.commerce.payment.infrastructure.pg.naverpay.client.GatewayExchange;
import com.commerce.payment.infrastructure.pg.naverpay.client.request.ApprovalType;
import com.commerce.payment.infrastructure.pg.naverpay.client.response.GatewayResponse;
import com.commerce.payment.infrastructure.pg.naverpay.client.response.body.HistoryBody;
import com.commerce.payment.infrastructure.pg.naverpay.code.AdmissionTypeCode;
import com.commerce.payment.infrastructure.pg.naverpay.code.ApproveCode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 결제사 응답 코드를 우리 어휘로 옮기는 표가 실제 응답과 맞는지 확인한다. 다른 테스트는 결제사를
 * 흉내 낸 응답을 쓰므로, 명세를 잘못 읽었다면 그 흉내도 똑같이 틀린 채로 통과한다.
 *
 * <p>돌리는 때는 결제사 어댑터나 응답 코드 표를 고쳤을 때다. 실제 sandbox를 부르므로 CI에 넣지 않고
 * {@code ./gradlew sandboxTest}로 손으로 돌린다.
 *
 * <p>결제사가 결과를 확정해 주는 승인 성공은 여기 없다. 결제창 인증을 갓 마친 결제번호가 매번 있어야
 * 하고 한 번 쓰면 그 번호를 다시 못 쓴다.
 *
 * <p>넷 중 하나는 결제번호가 필요 없어 언제든 돈다. 나머지 셋은 샌드박스 결제 데이터가 7일 뒤 사라지므로,
 * 그때마다 결제를 새로 만들어 번호를 채워야 한다.
 */
@Tag("sandbox")
@DisplayName("결제사 sandbox 응답")
class GatewayAdapterSandboxTest {

	/** 결제사 결제번호 형식과 달라 실재할 수 없는 값 */
	private static final String UNKNOWN_PG_PAYMENT_ID = "sandbox-no-such-payment-id";

	private static final int TOTAL_AMOUNT = 10_000;

	private static final DateTimeFormatter ADMISSION_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
	private static final Set<String> KNOWN_ADMISSION_STATES = Set.of("SUCCESS", "FAIL");

	private final ObjectMapper objectMapper = new ObjectMapper();

	private GatewayClient client;
	private GatewayAdapter adapter;

	@BeforeEach
	void setUp() {
		client = client(requiredEnv("LOCAL_NAVERPAY_CLIENT_SECRET"));
		adapter = new GatewayAdapter(client, objectMapper);
	}

	@DisplayName("이력 항목의 종류·상태·시각이 전부 우리가 읽을 수 있는 값으로 온다")
	@Test
	void readHistory_whenEntriesReturned_carriesValuesWeCanRead() throws Exception {
		String historyUrl = requiredEnv("LOCAL_NAVERPAY_PAYMENT_HISTORY_URL");
		String pgPaymentId = shortLivedEnv("LOCAL_NAVERPAY_HISTORY_PAYMENT_ID");

		GatewayExchange exchange = client.readHistory(pgPaymentId, ApprovalType.ALL, 1, PgCallSource.BATCH);

		assertThat(exchange.errorType())
			.as("이력 조회가 응답을 받지 못했다 url=%s", historyUrl)
			.isEqualTo(PgErrorType.NONE);

		// 어댑터는 모르는 종류 코드를 경고만 남기고 버리므로, 그 값이 온다는 사실은 원본을 봐야 드러난다.
		List<HistoryBody.History> entries = parseHistory(exchange).getBody().getList();
		assertThat(entries)
			.as("이력이 비었다. 결제번호가 7일이 지나 샌드박스에서 사라졌을 수 있다 pgPaymentId=%s", pgPaymentId)
			.isNotEmpty();
		assertThat(entries).allSatisfy(entry -> {
			assertThat(AdmissionTypeCode.from(entry.getAdmissionTypeCode()))
				.as("이력 항목 종류 코드 %s 를 우리 표가 모른다", entry.getAdmissionTypeCode())
				.isPresent();
			assertThat(entry.getAdmissionState())
				.as("이력 항목 상태 값 %s 를 우리가 성공·실패로 가르지 못한다", entry.getAdmissionState())
				.isIn(KNOWN_ADMISSION_STATES);
			assertThatCode(() -> LocalDateTime.parse(entry.getAdmissionYmdt(), ADMISSION_TIME_FORMAT))
				.as("이력 항목 시각 %s 를 우리 형식으로 읽지 못한다", entry.getAdmissionYmdt())
				.doesNotThrowAnyException();
		});
	}

	@DisplayName("어댑터가 이력 항목을 하나도 빠뜨리지 않고 옮긴다")
	@Test
	void readHistory_whenSucceeded_carriesEveryEntry() throws Exception {
		requiredEnv("LOCAL_NAVERPAY_PAYMENT_HISTORY_URL");
		String pgPaymentId = shortLivedEnv("LOCAL_NAVERPAY_HISTORY_PAYMENT_ID");

		int totalCount = parseHistory(client.readHistory(pgPaymentId, ApprovalType.ALL, 1, PgCallSource.BATCH))
			.getBody().getTotalCount();

		PgHistoryResult result = adapter.readHistory(payment(pgPaymentId), PgHistoryScope.ALL, PgCallSource.BATCH);

		assertThat(result.outcome()).isEqualTo(PgOutcome.SUCCEEDED);
		assertThat(result.entries())
			.as("결제사가 준 항목 수와 어댑터가 옮긴 항목 수가 다르다. 버려진 항목이 있으면 그만큼 돈을 못 본다")
			.hasSize(totalCount);
	}

	@DisplayName("인증이 거절되면 이력이 비었다는 답과 갈린다")
	@Test
	void readHistory_whenSecretRejected_doesNotLookLikeEmptyHistory() {
		requiredEnv("LOCAL_NAVERPAY_PAYMENT_HISTORY_URL");
		GatewayAdapter rejected = new GatewayAdapter(client("wrong-client-secret"), objectMapper);
		// 결제번호가 있으면 그것으로 묻는다. 인증이 먼저 걸리는지를 보는 것이라 없어도 확인은 성립한다.
		String pgPaymentId = env("LOCAL_NAVERPAY_HISTORY_PAYMENT_ID").isBlank()
			? UNKNOWN_PG_PAYMENT_ID
			: env("LOCAL_NAVERPAY_HISTORY_PAYMENT_ID");

		PgHistoryResult result = rejected.readHistory(payment(pgPaymentId), PgHistoryScope.ALL, PgCallSource.BATCH);

		assertThat(result.outcome())
			.as("인증 거절을 종착으로 접으면 설정이 틀린 순간 멀쩡한 결제가 전부 실패로 확정된다 message=%s",
				result.message())
			.isEqualTo(PgOutcome.RETRYABLE_FAILURE);
		assertThat(result.entries()).isEmpty();
	}

	@DisplayName("승인이 이미 끝난 결제는 결과 불명으로 접혀 이력으로 풀 길을 남긴다")
	@Test
	void approve_whenAlreadyComplete_leavesRoomToResolveFromHistory() {
		requiredEnv("LOCAL_NAVERPAY_APPROVAL_URL");
		String pgPaymentId = shortLivedEnv("LOCAL_NAVERPAY_HISTORY_PAYMENT_ID");

		PgApproveResult result = adapter.approve(payment(pgPaymentId));

		assertThat(ApproveCode.from(result.callRecord().resultCode()))
			.as("승인 응답 코드 %s 를 우리 표가 모른다", result.callRecord().resultCode())
			.contains(ApproveCode.ALREADY_COMPLETE);
		assertThat(result.outcome())
			.as("승인이 끝난 결제를 실패로 접으면 나간 돈을 안 나간 것으로 다룬다 message=%s", result.message())
			.isEqualTo(PgOutcome.UNKNOWN);
		assertThat(result.answered())
			.as("답을 받았다는 사실이 없으면 대사가 이력을 읽지 않고 다음 주기로 미룬다")
			.isTrue();
	}

	private GatewayResponse<HistoryBody> parseHistory(GatewayExchange exchange) throws Exception {
		return objectMapper.readValue(exchange.rawBody(), new TypeReference<>() {});
	}

	private GatewayClient client(String clientSecret) {
		Properties properties = new Properties();
		ReflectionTestUtils.setField(properties, "clientId", requiredEnv("LOCAL_NAVERPAY_CLIENT_ID"));
		ReflectionTestUtils.setField(properties, "clientSecret", clientSecret);
		ReflectionTestUtils.setField(properties, "chainId", requiredEnv("LOCAL_NAVERPAY_CHAIN_ID"));
		ReflectionTestUtils.setField(properties, "returnUrl", env("LOCAL_NAVERPAY_RETURN_URL"));
		ReflectionTestUtils.setField(properties, "approvalUrl", env("LOCAL_NAVERPAY_APPROVAL_URL"));
		ReflectionTestUtils.setField(properties, "historyUrl", env("LOCAL_NAVERPAY_PAYMENT_HISTORY_URL"));

		// 실제 통신이라 운영 기본값보다 길게 둔다. 끊겨서 나는 실패는 매핑에 대해 아무것도 알려주지 않는다.
		ClientConfig clientConfig = new ClientConfig();
		ReflectionTestUtils.setField(clientConfig, "connectTimeoutMillis", 5_000);
		ReflectionTestUtils.setField(clientConfig, "readTimeoutMillis", 20_000);
		ReflectionTestUtils.setField(clientConfig, "batchReadTimeoutMillis", 20_000);
		RestTemplate restTemplate = clientConfig.naverPayRestTemplate();
		RestTemplate batchRestTemplate = clientConfig.naverPayBatchRestTemplate();

		return new GatewayClient(properties, restTemplate, batchRestTemplate);
	}

	private Payment payment(String pgPaymentId) {
		// 결제 키는 실제로도 시도마다 새로 발급된다. 고정하면 호출 멱등키가 같아져 지난 실행의 응답이 재생된다.
		Payment payment = Payment.start(1L, 2L, PaymentPg.NAVERPAY,
			"sandbox-" + UUID.randomUUID(), "sandbox-idem-" + UUID.randomUUID(), TOTAL_AMOUNT);
		payment.markInProgress(pgPaymentId, LocalDateTime.now());
		return payment;
	}

	/**
	 * 없으면 그 자리에서 실패한다. sandbox 테스트를 돌린 것은 확인하겠다는 뜻인데, 설정이 없다고 전부
	 * 건너뛰면 아무것도 안 부르고 빌드가 성공한다 — 확인이 안 됐다는 사실을 모르는 것이 가장 나쁘다.
	 */
	private String requiredEnv(String name) {
		String value = env(name);
		assertThat(value)
			.as("%s 가 없어 sandbox를 부르지 못했다. .env.sandbox 를 채우고 다시 돌린다", name)
			.isNotBlank();
		return value;
	}

	/** 없으면 그 확인만 건너뛴다. 샌드박스 결제 데이터는 7일 뒤 사라져 비어 있는 것이 정상일 수 있다 */
	private String shortLivedEnv(String name) {
		String value = env(name);
		assumeTrue(!value.isBlank(), name + " 가 없어 이 확인은 건너뛴다");
		return value;
	}

	private String env(String name) {
		String value = System.getenv(name);
		return value == null ? "" : value;
	}
}
