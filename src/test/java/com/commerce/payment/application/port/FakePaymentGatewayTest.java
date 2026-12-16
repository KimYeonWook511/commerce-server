package com.commerce.payment.application.port;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.commerce.payment.application.port.FakePaymentGateway.CancelReply;
import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PaymentPg;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReason;

/**
 * 테스트용 결제사가 토스처럼 같은 키의 승인과 취소에 첫 답을 돌려주고, 결제마다 취소 내역을 쌓아 조회에 돌려주며,
 * 동시에 온 취소에 처리 중·이미 환불 중으로 답하고, 잔액 확인 값이 지금 잔액과 다른 취소를 거절하며, 조회에 서버가
 * 보내지 않은 취소가 있는지 싣는지 본다. 이 흉내가 실제 토스와 같은지는 sandbox 테스트가 본다.
 */
@DisplayName("테스트용 결제사")
class FakePaymentGatewayTest {

	private static final String PG_PAYMENT_KEY = "tgen_fake";
	private static final String REFUND_KEY = "RF-" + "0".repeat(31) + "1";
	private static final String OTHER_REFUND_KEY = "RF-" + "0".repeat(31) + "2";
	private static final long TOTAL_AMOUNT = 1_000;

	private final FakePaymentGateway gateway = new FakePaymentGateway();
	private final ExecutorService executor = Executors.newFixedThreadPool(2);

	@BeforeEach
	void setUp() {
		gateway.registerPayment(PG_PAYMENT_KEY, TOTAL_AMOUNT);
	}

	@AfterEach
	void tearDown() {
		gateway.releaseCancel();
		executor.shutdownNow();
	}

	@DisplayName("승인이 성립했지만 답이 닿지 않은 결제 번호로 다시 보내면 정해 둔 답과 상관없이 첫 승인의 답을 돌려준다")
	@Test
	void approve_whenSamePaymentNumberAlreadyApproved_returnsFirstApproval() {
		Payment payment = Payment.start(1L, 1L, PaymentPg.TOSSPAYMENTS, "PAY-fake", "IDEM-1", 1_000);
		gateway.answerApproval(FakePaymentGateway.approved("PAY-fake", PG_PAYMENT_KEY, 1_000, PgMethod.CARD));
		gateway.loseNextApprovalAnswer();
		PgApproveResult lost = gateway.approve(payment, 1_000, PgCallSource.MEMBER_REQUEST);
		gateway.answerApproval(FakePaymentGateway.declined("거절"));

		PgApproveResult again = gateway.approve(payment, 1_000, PgCallSource.BATCH);

		assertThat(lost.answered()).isFalse();
		assertThat(again.outcome()).isEqualTo(PgApproveResult.Outcome.APPROVED);
		assertThat(gateway.approvePaymentNumbers()).containsExactly("PAY-fake", "PAY-fake");
		assertThat(gateway.approvedPaymentNumbers()).containsExactly("PAY-fake");
	}

	@DisplayName("취소하면 결제 취소 내역에 쌓이고 답과 조회에 이 환불의 결제사 취소가 실린다")
	@Test
	void cancel_recordsCancelAndAnswersWithIt() {
		PgCancelResult result = gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);

		assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(1);
		PgRefundLookup lookup = gateway.findRefundCancel(PG_PAYMENT_KEY, REFUND_KEY, 300, PgCallSource.BATCH).lookup();
		assertThat(lookup.outcome()).isEqualTo(PgRefundLookup.Outcome.FOUND);
		assertThat(lookup.balanceAmount()).isEqualTo(700);
		assertThat(lookup.cancels()).extracting(cancel -> cancel.transactionKey())
			.containsExactly(gateway.pgCancels(PG_PAYMENT_KEY).get(0).transactionKey());
	}

	@DisplayName("같은 키로 다시 보내면 처리하지 않고 첫 답을 그대로 돌려준다")
	@Test
	void cancel_whenSameKey_returnsFirstAnswerWithoutProcessing() {
		gateway.answerCancel(CancelReply.processThenLoseAnswer());
		PgCancelResult lost = gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);
		gateway.answerCancel(CancelReply.process());

		PgCancelResult again = gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);

		assertThat(lost.answer()).isEqualTo(PgCancelAnswer.undetermined(RefundPendingAnswer.NO_ANSWER));
		assertThat(again.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(1);
	}

	@DisplayName("오류로 답한 키는 다시 보내도 같은 오류이고, 새 키로 보내야 처리된다")
	@Test
	void cancel_whenFirstAnswerWasError_sameKeyRepeatsIt() {
		PgCancelResult error = FakePaymentGateway.cancelError("FAILED_REFUND_PROCESS",
			PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), false);
		gateway.answerCancel(CancelReply.answer(error));
		gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);
		gateway.answerCancel(CancelReply.process());

		PgCancelResult sameKey = gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);
		PgCancelResult newKey = gateway.cancel(request(REFUND_KEY + "-1", 300), PgCallSource.BATCH);

		assertThat(sameKey).isEqualTo(error);
		assertThat(newKey.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(1);
	}

	@DisplayName("닿기 전에 끊긴 요청은 아무것도 남기지 않아 같은 키로 다시 보내면 처리된다")
	@Test
	void cancel_whenLostBeforeArrival_leavesNothing() {
		gateway.answerCancel(CancelReply.lostBeforeArrival());
		gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);
		gateway.answerCancel(CancelReply.process());

		PgCancelResult again = gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);

		assertThat(again.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(gateway.cancelCalls()).isEqualTo(2);
	}

	@DisplayName("남은 금액보다 많이 취소하면 남은 금액이 모자란다고 답하고 쌓지 않는다")
	@Test
	void cancel_whenAmountExceedsBalance_isClaimedCanceled() {
		gateway.addPgCancel(PG_PAYMENT_KEY, null, true, 800);

		PgCancelResult result = gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);

		assertThat(result.answer()).isEqualTo(PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED));
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(1);
		assertThat(gateway.findRefundCancel(PG_PAYMENT_KEY, REFUND_KEY, 300, PgCallSource.BATCH).lookup())
			.isEqualTo(PgRefundLookup.none(200).withForeignCancelExists(true));
	}

	@DisplayName("서버가 보낸 취소는 토스 어댑터와 같은 사유로 쌓여, 서버가 보낸 취소만 있으면 서버가 보내지 않은 취소가 없다")
	@Test
	void findRefundCancel_whenOnlyServerCancels_hasNoForeignCancel() {
		gateway.cancel(request(OTHER_REFUND_KEY + "-0", 200), PgCallSource.BATCH);
		gateway.addPgCancel(PG_PAYMENT_KEY, OTHER_REFUND_KEY, false, 100);

		PgRefundLookup lookup = gateway.findRefundCancel(PG_PAYMENT_KEY, REFUND_KEY, 300, PgCallSource.BATCH).lookup();

		assertThat(gateway.pgCancels(PG_PAYMENT_KEY).get(0).cancelReason())
			.isEqualTo("[" + OTHER_REFUND_KEY + "-0] ORDER_CANCELED");
		assertThat(lookup).isEqualTo(PgRefundLookup.none(800));
	}

	@DisplayName("상점관리자 직접 취소가 끝났든 아니든 하나라도 있으면 조회에 서버가 보내지 않은 취소가 있다고 싣는다")
	@ParameterizedTest(name = "끝남 {0}")
	@ValueSource(booleans = {true, false})
	void findRefundCancel_whenMerchantCancelExists_hasForeignCancel(boolean done) {
		gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);
		gateway.addPgCancel(PG_PAYMENT_KEY, null, done, 100);

		PgRefundLookup lookup = gateway.findRefundCancel(PG_PAYMENT_KEY, REFUND_KEY, 300, PgCallSource.BATCH).lookup();

		assertThat(lookup.outcome()).isEqualTo(PgRefundLookup.Outcome.FOUND);
		assertThat(lookup.foreignCancelExists()).isTrue();
		assertThat(lookup.balanceAmount()).isEqualTo(done ? 600 : 700);
	}

	@DisplayName("잔액 확인 값이 지금 잔액과 같으면 취소한다")
	@Test
	void cancel_whenRefundableAmountMatchesBalance_succeeds() {
		gateway.addPgCancel(PG_PAYMENT_KEY, OTHER_REFUND_KEY, true, 200);

		PgCancelResult result = gateway.cancel(requestWithBalance(REFUND_KEY + "-0", 300, 800), PgCallSource.BATCH);

		assertThat(result.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(2);
	}

	@DisplayName("새 키의 잔액 확인 값이 지금 잔액과 다르면 취소하지 않고 잔액이 다르다고 답하며 그 답이 그 키의 답으로 남는다")
	@Test
	void cancel_whenRefundableAmountDiffersFromBalance_isNotMatchesRefundableAmount() {
		gateway.addPgCancel(PG_PAYMENT_KEY, null, true, 200);

		PgCancelResult result = gateway.cancel(requestWithBalance(REFUND_KEY + "-0", 300, 1_000), PgCallSource.BATCH);
		PgCancelResult sameKeyWithBalance =
			gateway.cancel(requestWithBalance(REFUND_KEY + "-0", 300, 800), PgCallSource.BATCH);

		assertThat(result.pgCode()).isEqualTo("NOT_MATCHES_REFUNDABLE_AMOUNT");
		assertThat(result.answer()).isEqualTo(PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED));
		assertThat(sameKeyWithBalance).isEqualTo(result);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(1);
		assertThat(gateway.findRefundCancel(PG_PAYMENT_KEY, REFUND_KEY, 300, PgCallSource.BATCH).lookup())
			.isEqualTo(PgRefundLookup.none(800).withForeignCancelExists(true));
	}

	@DisplayName("잔액 확인 값 없이 성립한 키에 값을 실어 다시 보내면 잔액을 보기 전에 처음 답을 돌려주고 취소가 늘지 않는다")
	@Test
	void cancel_whenSameKeyResentWithRefundableAmount_returnsFirstAnswer() {
		PgCancelResult first = gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH);

		PgCancelResult resent = gateway.cancel(requestWithBalance(REFUND_KEY + "-0", 300, 1_000), PgCallSource.BATCH);

		assertThat(resent).isEqualTo(first);
		assertThat(resent.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(1);
	}

	@DisplayName("조회와 취소 사이에 끼워 넣은 취소는 다음 취소 호출 하나가 닿기 직전에 쌓인다")
	@Test
	void beforeNextCancel_runsOnceRightBeforeNextCancel() {
		long balance = gateway.findRefundCancel(PG_PAYMENT_KEY, REFUND_KEY, 300, PgCallSource.BATCH)
			.lookup().balanceAmount();
		gateway.beforeNextCancel(() -> gateway.addPgCancel(PG_PAYMENT_KEY, null, true, 100));

		PgCancelResult interleaved =
			gateway.cancel(requestWithBalance(REFUND_KEY + "-0", 300, balance), PgCallSource.BATCH);
		PgCancelResult next = gateway.cancel(requestWithBalance(REFUND_KEY + "-1", 300, 900), PgCallSource.BATCH);

		assertThat(interleaved.pgCode()).isEqualTo("NOT_MATCHES_REFUNDABLE_AMOUNT");
		assertThat(next.answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).extracting(FakePaymentGateway.FakePgCancel::amount)
			.containsExactly(100L, 300L);
	}

	@DisplayName("모르는 결제 키는 그런 결제가 없다고 답한다")
	@Test
	void cancel_whenPaymentUnknown_isRejectedAndLookupUnanswered() {
		PgCancelRequest unknown = new PgCancelRequest(
			"tgen_unknown", REFUND_KEY, REFUND_KEY + "-0", RefundReason.ORDER_CANCELED, 300, null);

		PgCancelResult result = gateway.cancel(unknown, PgCallSource.BATCH);

		assertThat(result.pgCode()).isEqualTo("NOT_FOUND_PAYMENT");
		assertThat(gateway.findRefundCancel("tgen_unknown", REFUND_KEY, 300, PgCallSource.BATCH).lookup())
			.isEqualTo(PgRefundLookup.unanswered());
	}

	@DisplayName("같은 키의 앞 요청이 처리 중이면 처리 중이라고 답하고, 풀린 앞 요청만 처리된다")
	@Test
	void cancel_whenSameKeyInFlight_answersInFlight() throws Exception {
		gateway.holdCancel();
		Future<PgCancelResult> first = executor.submit(
			() -> gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH));
		assertThat(gateway.awaitCancelHeld()).isTrue();

		PgCancelResult second = gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.MEMBER_REQUEST);
		gateway.releaseCancel();

		assertThat(second.answer()).isEqualTo(PgCancelAnswer.undetermined(RefundPendingAnswer.IN_FLIGHT));
		assertThat(second.pgCode()).isEqualTo("IDEMPOTENT_REQUEST_PROCESSING");
		assertThat(first.get(5, TimeUnit.SECONDS).answer().outcome()).isEqualTo(PgCancelAnswer.Outcome.SUCCEEDED);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(1);
	}

	@DisplayName("같은 결제의 다른 키 취소가 처리 중이면 이미 환불 중이라고 답하고 그 답이 그 키의 답으로 남는다")
	@Test
	void cancel_whenOtherKeyOfSamePaymentInFlight_answersAlreadyRefunding() throws Exception {
		gateway.holdCancel();
		Future<PgCancelResult> first = executor.submit(
			() -> gateway.cancel(request(REFUND_KEY + "-0", 300), PgCallSource.BATCH));
		assertThat(gateway.awaitCancelHeld()).isTrue();

		PgCancelResult other = gateway.cancel(request(OTHER_REFUND_KEY + "-0", 200), PgCallSource.BATCH);
		gateway.releaseCancel();
		first.get(5, TimeUnit.SECONDS);
		PgCancelResult otherAgain = gateway.cancel(request(OTHER_REFUND_KEY + "-0", 200), PgCallSource.BATCH);

		assertThat(other.answer()).isEqualTo(PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED));
		assertThat(other.pgCode()).isEqualTo("ALREADY_REFUNDING_PAYMENT");
		assertThat(otherAgain).isEqualTo(other);
		assertThat(gateway.pgCancels(PG_PAYMENT_KEY)).hasSize(1);
	}

	@DisplayName("여러 thread가 같은 결제에 각자 키로 취소해도 남은 금액을 넘겨 쌓이지 않는다")
	@Test
	void cancel_whenManyThreads_neverExceedsBalance() throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			List<CompletableFuture<PgCancelResult>> results = new ArrayList<>();
			for (int i = 0; i < 20; i++) {
				String refundKey = "RF-" + "%032d".formatted(i);
				results.add(CompletableFuture.supplyAsync(
					() -> gateway.cancel(request(refundKey, refundKey + "-0", 100), PgCallSource.BATCH), pool));
			}
			CompletableFuture.allOf(results.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
		} finally {
			pool.shutdownNow();
		}

		long canceled = gateway.pgCancels(PG_PAYMENT_KEY).stream()
			.mapToLong(FakePaymentGateway.FakePgCancel::amount).sum();
		assertThat(canceled).isLessThanOrEqualTo(TOTAL_AMOUNT);
	}

	private static PgCancelRequest request(String pgIdempotencyKey, long amount) {
		String refundKey = pgIdempotencyKey.substring(0, pgIdempotencyKey.lastIndexOf('-'));
		return request(refundKey, pgIdempotencyKey, amount);
	}

	private static PgCancelRequest request(String refundKey, String pgIdempotencyKey, long amount) {
		return new PgCancelRequest(
			PG_PAYMENT_KEY, refundKey, pgIdempotencyKey, RefundReason.ORDER_CANCELED, amount, null);
	}

	private static PgCancelRequest requestWithBalance(String pgIdempotencyKey, long amount, long refundableAmount) {
		String refundKey = pgIdempotencyKey.substring(0, pgIdempotencyKey.lastIndexOf('-'));
		return new PgCancelRequest(
			PG_PAYMENT_KEY, refundKey, pgIdempotencyKey, RefundReason.ORDER_CANCELED, amount, refundableAmount);
	}
}
