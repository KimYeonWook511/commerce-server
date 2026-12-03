package com.commerce.payment.application.port;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.willAnswer;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.port.dto.PgPaymentSnapshot;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.PgMethod;

/**
 * 테스트가 답을 정하는 결제사. 받은 승인 호출 수와 결제사가 승인한 결제 번호를 모아, 결제사 쪽에 승인이 생겼는지를
 * 이 기록으로 대조한다. 승인 답을 붙잡아 둘 수 있어 그 사이에 다른 요청을 끼울 수 있다.
 *
 * <p>기본 답은 보낸 결제 번호·결제 키·결제창 금액 그대로의 카드 승인이고, 다시 확인에는 답하지 않는다.
 */
public class FakePaymentGateway implements PaymentGatewayPort {

	private static final long HOLD_SECONDS = 10;

	private volatile BiFunction<Payment, Integer, PgApproveResult> approveAnswer =
		(payment, amount) -> approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.CARD);
	private volatile Function<String, PgLookupResult> lookupAnswer = pgPaymentKey -> PgLookupResult.unanswered(false);

	private final AtomicInteger approveCalls = new AtomicInteger();
	private final List<PgCallSource> lookupSources = new CopyOnWriteArrayList<>();
	private final Set<String> approvedPaymentNumbers = ConcurrentHashMap.newKeySet();

	private volatile CountDownLatch holdApproval;
	private final CountDownLatch approvalHeld = new CountDownLatch(1);

	/** mock으로 바꿔 끼운 port가 이 가짜에 물어 답하게 한다 */
	public static FakePaymentGateway delegatedFrom(PaymentGatewayPort port) {
		FakePaymentGateway fake = new FakePaymentGateway();
		willAnswer(invocation -> fake.approve(invocation.getArgument(0), invocation.getArgument(1)))
			.given(port).approve(any(), anyInt());
		willAnswer(invocation -> fake.lookup(invocation.getArgument(0), invocation.getArgument(1)))
			.given(port).lookup(any(), any());
		return fake;
	}

	@Override
	public PgApproveResult approve(Payment payment, int amount) {
		approveCalls.incrementAndGet();
		CountDownLatch hold = holdApproval;
		if (hold != null) {
			approvalHeld.countDown();
			await(hold);
		}
		PgApproveResult result = approveAnswer.apply(payment, amount);
		if (result.outcome() == PgApproveResult.Outcome.APPROVED) {
			approvedPaymentNumbers.add(result.payment().paymentNumber());
		}
		return result;
	}

	@Override
	public PgLookupResult lookup(String pgPaymentKey, PgCallSource source) {
		lookupSources.add(source);
		PgLookupResult result = lookupAnswer.apply(pgPaymentKey);
		if (result.outcome() == PgLookupResult.Outcome.FOUND && result.status() == PgLookupResult.Status.APPROVED) {
			approvedPaymentNumbers.add(result.payment().paymentNumber());
		}
		return result;
	}

	public void answerApproval(BiFunction<Payment, Integer, PgApproveResult> answer) {
		this.approveAnswer = answer;
	}

	public void answerApproval(PgApproveResult answer) {
		this.approveAnswer = (payment, amount) -> answer;
	}

	public void answerLookup(Function<String, PgLookupResult> answer) {
		this.lookupAnswer = answer;
	}

	public void answerLookup(PgLookupResult answer) {
		this.lookupAnswer = pgPaymentKey -> answer;
	}

	/** 다음 승인 호출부터 답을 붙잡아 둔다. {@link #releaseApproval}까지 답하지 않는다 */
	public void holdApproval() {
		this.holdApproval = new CountDownLatch(1);
	}

	/** 붙잡힌 승인 호출이 들어올 때까지 기다린다 */
	public boolean awaitApprovalHeld() throws InterruptedException {
		return approvalHeld.await(HOLD_SECONDS, TimeUnit.SECONDS);
	}

	public void releaseApproval() {
		CountDownLatch hold = holdApproval;
		holdApproval = null;
		if (hold != null) {
			hold.countDown();
		}
	}

	public int approveCalls() {
		return approveCalls.get();
	}

	public int lookupCalls() {
		return lookupSources.size();
	}

	public List<PgCallSource> lookupSources() {
		return List.copyOf(lookupSources);
	}

	/** 결제사가 승인했다고 답한 결제 번호. 승인 답과 다시 확인한 답을 모두 모은다 */
	public Set<String> approvedPaymentNumbers() {
		return Set.copyOf(approvedPaymentNumbers);
	}

	// ── 답 만들기 ────────────────────────────────────────────────

	public static PgApproveResult approved(String paymentNumber, String pgPaymentKey, int amount, PgMethod method) {
		return PgApproveResult.approved(
			new PgPaymentSnapshot(paymentNumber, pgPaymentKey, amount, method, "tx-" + paymentNumber), record());
	}

	public static PgApproveResult declined(String reason) {
		return PgApproveResult.declined(reason, record());
	}

	/** 판단할 수 없는 답 */
	public static PgApproveResult undetermined(boolean answered, boolean declinedWithoutReason, String reason) {
		return PgApproveResult.undetermined(answered, declinedWithoutReason, reason, false, record());
	}

	public static PgLookupResult lookupApproved(
		String paymentNumber,
		String pgPaymentKey,
		int amount,
		PgMethod method,
		boolean canceledAfterApproval
	) {
		return PgLookupResult.found(PgLookupResult.Status.APPROVED,
			new PgPaymentSnapshot(paymentNumber, pgPaymentKey, amount, method, "tx-" + paymentNumber),
			null, canceledAfterApproval);
	}

	public static PgLookupResult lookupNotApprovable(String paymentNumber, Integer amount, String failureMessage) {
		return PgLookupResult.found(PgLookupResult.Status.NOT_APPROVABLE,
			new PgPaymentSnapshot(paymentNumber, null, amount, null, null), failureMessage, false);
	}

	public static PgLookupResult lookupNotFinished(String paymentNumber, Integer amount) {
		return PgLookupResult.found(PgLookupResult.Status.NOT_FINISHED,
			new PgPaymentSnapshot(paymentNumber, null, amount, null, null), null, false);
	}

	private static PgCallRecord record() {
		return new PgCallRecord(PgErrorType.NONE, "DONE", 200, "{}");
	}

	private static void await(CountDownLatch latch) {
		try {
			latch.await(HOLD_SECONDS, TimeUnit.SECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}
}
