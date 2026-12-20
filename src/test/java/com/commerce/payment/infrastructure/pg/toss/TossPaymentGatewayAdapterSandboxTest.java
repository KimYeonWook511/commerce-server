package com.commerce.payment.infrastructure.pg.toss;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 토스 응답을 나누는 표가 실제 테스트 환경의 응답과 맞는지 확인한다. 다른 테스트는 토스를 흉내 낸 응답을 쓰므로,
 * 문서를 잘못 읽었다면 그 흉내도 똑같이 틀린 채로 통과한다.
 *
 * <p>실제 토스 테스트 환경을 부르므로 CI에 넣지 않고 {@code ./gradlew sandboxTest}로 손으로 돌린다. 시크릿 키는
 * git이 무시하는 {@code .env.sandbox}에서 환경 변수로 받는다.
 */
@Tag("sandbox")
@DisplayName("토스 테스트 환경 응답")
class TossPaymentGatewayAdapterSandboxTest {

	private static final String SECRET_KEY_ENV = "LOCAL_TOSSPAYMENTS_SECRET_KEY";

	/** 토스 결제 키 형식과 달라 실재할 수 없는 값 */
	private static final String UNKNOWN_PG_PAYMENT_ID = "sandbox-no-such-payment-key";

	/** 형식만 흉내 낸 틀린 키 */
	private static final String WRONG_SECRET_KEY = "test_sk_WrongKeyForSandboxTest01";

	private static final long AMOUNT = 1_000;

	@DisplayName("틀린 시크릿 키로 승인하면 답을 받은 판단할 수 없음이고 서킷이 세지 않는다")
	@Test
	void approve_whenSecretKeyWrong_isAnsweredUndetermined() {
		requiredTestSecretKey();
		TossPaymentGatewayAdapter adapter = adapter(WRONG_SECRET_KEY);

		PgApproveResult result = adapter.approve(payment(UNKNOWN_PG_PAYMENT_ID), AMOUNT, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgApproveResult.Outcome.UNDETERMINED);
		assertThat(result.answered()).isTrue();
		assertThat(result.gatewayFault()).isFalse();
		assertThat(result.reason()).isNull();
		assertThat(result.callRecord().httpStatus()).isEqualTo(401);
	}

	@DisplayName("없는 결제 키로 승인하면 답을 받은 판단할 수 없음이고 그 문구를 거절 사유로 쓰지 않는다")
	@Test
	void approve_whenPaymentKeyUnknown_isAnsweredUndetermined() {
		TossPaymentGatewayAdapter adapter = adapter(requiredTestSecretKey());

		PgApproveResult result = adapter.approve(payment(UNKNOWN_PG_PAYMENT_ID), AMOUNT, PgCallSource.MEMBER_REQUEST);

		assertThat(result.outcome()).isEqualTo(PgApproveResult.Outcome.UNDETERMINED);
		assertThat(result.answered()).isTrue();
		assertThat(result.gatewayFault()).isFalse();
		assertThat(result.reason()).isNull();
		assertThat(result.callRecord().httpStatus()).isEqualTo(404);
	}

	@DisplayName("없는 결제 키를 조회하면 그런 결제 없음이다")
	@Test
	void lookup_whenPaymentKeyUnknown_isNotFound() {
		TossPaymentGatewayAdapter adapter = adapter(requiredTestSecretKey());

		PgLookupResult result = adapter.lookup(UNKNOWN_PG_PAYMENT_ID, PgCallSource.BATCH);

		assertThat(result.outcome()).isEqualTo(PgLookupResult.Outcome.NOT_FOUND);
		assertThat(result.gatewayFault()).isFalse();
	}

	private static TossPaymentGatewayAdapter adapter(String secretKey) {
		TossProperties properties = new TossProperties(secretKey, "https://api.tosspayments.com",
			new TossProperties.Timeout(Duration.ofSeconds(3), Duration.ofSeconds(10), Duration.ofSeconds(5),
				Duration.ofSeconds(65)));
		return new TossPaymentGatewayAdapter(new TossClient(properties), new ObjectMapper());
	}

	private static Payment payment(String pgPaymentKey) {
		String paymentNumber = "SANDBOX-" + UUID.randomUUID();
		Payment payment = Payment.start(1L, 1L, PaymentPg.TOSSPAYMENTS, paymentNumber, paymentNumber, AMOUNT);
		payment.markInProgress(pgPaymentKey, LocalDateTime.now());
		return payment;
	}

	/** 키가 없으면 건너뛰지 않고 실패한다. 건너뛰면 표가 틀려도 통과한 것처럼 보인다 */
	private static String requiredTestSecretKey() {
		String value = System.getenv(SECRET_KEY_ENV);
		assertThat(value)
			.as("%s 가 없어 토스 테스트 환경을 부르지 못했다. .env.sandbox 를 채우고 다시 돌린다", SECRET_KEY_ENV)
			.isNotBlank();
		assertThat(value.startsWith("test_"))
			.as("%s 는 test_로 시작하는 테스트 키여야 한다", SECRET_KEY_ENV)
			.isTrue();
		return value;
	}
}
