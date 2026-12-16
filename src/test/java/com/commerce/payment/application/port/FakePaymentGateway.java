package com.commerce.payment.application.port;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.willAnswer;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;

import com.commerce.payment.application.port.dto.PgApproveResult;
import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCallSource;
import com.commerce.payment.application.port.dto.PgCancelRequest;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.port.dto.PgLookupResult;
import com.commerce.payment.application.port.dto.PgPaymentSnapshot;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.domain.Payment;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgErrorType;
import com.commerce.payment.domain.PgMethod;
import com.commerce.payment.domain.PgRefundCancel;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;

/**
 * 테스트가 답을 정하는 결제사. 받은 승인 호출 수와 결제사가 승인한 결제 번호를 모아, 결제사 쪽에 승인이 생겼는지를
 * 이 기록으로 대조한다. 승인 답을 붙잡아 둘 수 있어 그 사이에 다른 요청을 끼울 수 있다.
 *
 * <p>기본 답은 보낸 결제 번호·결제 키·결제창 금액 그대로의 카드 승인이고, 다시 확인에는 답하지 않는다. 한 번 승인한
 * 결제 번호로 승인이 다시 오면 정해 둔 답과 상관없이 첫 승인의 답을 그대로 돌려준다.
 *
 * <p>환불 취소는 토스처럼 결제마다 취소 내역을 쌓는다. 같은 결제사 멱등 키에는 첫 답을 그대로 돌려주고, 환불 취소
 * 조회에는 쌓인 취소 내역에서 이 환불의 결제사 취소를 가려 돌려준다. 결제 금액을 알아야 잔액을 따지므로, 승인한
 * 결제나 {@link #registerPayment}로 알린 결제만 취소하고 그 밖의 결제 키는 토스처럼 그런 결제가 없다고 답한다.
 * 조회에는 토스 어댑터와 같은 {@link Refund#isSentByServer}로 가린 서버가 보내지 않은 취소가 있는지도 싣는다.
 * 잔액 확인 값이 실린 새 키의 취소는 그 값이 지금 잔액과 다르면 토스처럼 취소하지 않고 거절한다. 여러 thread가 함께
 * 불러도 된다.
 *
 * <p>같은 키의 앞 요청이 처리 중이면 처리 중이라고, 같은 결제의 다른 키 취소가 처리 중이면 이미 환불 중이라고
 * 답하는 것은 토스 문서로 확인하지 않은 가정이다.
 */
public class FakePaymentGateway implements PaymentGatewayPort {

	private static final long HOLD_SECONDS = 10;

	/** 상점관리자에서 직접 한 취소의 사유. 서버의 표시가 없다 */
	private static final String MERCHANT_CANCEL_REASON = "상점관리자 직접 취소";

	private volatile BiFunction<Payment, Integer, PgApproveResult> approveAnswer =
		(payment, amount) -> approved(payment.getPaymentNumber(), payment.getPgPaymentKey(), amount, PgMethod.CARD);
	private volatile Function<String, PgLookupResult> lookupAnswer = pgPaymentKey -> PgLookupResult.unanswered(false);

	private final List<PgCallSource> approveSources = new CopyOnWriteArrayList<>();
	private final List<String> approvePaymentNumbers = new CopyOnWriteArrayList<>();
	private final Map<String, PgApproveResult> firstApprovals = new ConcurrentHashMap<>();
	private final AtomicBoolean loseNextApprovalAnswer = new AtomicBoolean();
	private final List<PgCallSource> lookupSources = new CopyOnWriteArrayList<>();
	private final Set<String> approvedPaymentNumbers = ConcurrentHashMap.newKeySet();

	private volatile CountDownLatch holdApproval;
	private final CountDownLatch approvalHeld = new CountDownLatch(1);

	// 결제사 쪽 취소 상태. 모두 cancelLock 아래에서만 읽고 쓴다.
	private final Object cancelLock = new Object();
	private final Map<String, Long> paymentAmounts = new HashMap<>();
	private final Map<String, List<FakePgCancel>> pgCancels = new HashMap<>();
	private final Map<String, PgCancelResult> firstAnswers = new HashMap<>();
	private final Set<String> keysInFlight = new HashSet<>();
	private final Set<String> paymentsInFlight = new HashSet<>();

	private final AtomicLong transactionSeq = new AtomicLong();
	private final List<PgCancelRequest> cancelRequests = new CopyOnWriteArrayList<>();
	private final List<PgCallSource> cancelSources = new CopyOnWriteArrayList<>();
	private final List<PgCallSource> refundLookupSources = new CopyOnWriteArrayList<>();

	private volatile Function<PgCancelRequest, CancelReply> cancelReply = request -> CancelReply.process();
	private final AtomicReference<Runnable> beforeNextCancel = new AtomicReference<>();
	private volatile Function<String, PgRefundLookupResult> refundLookupAnswer;

	private volatile CountDownLatch holdCancel;
	private volatile CountDownLatch cancelHeld = new CountDownLatch(1);

	/** mock으로 바꿔 끼운 port가 이 가짜에 물어 답하게 한다 */
	public static FakePaymentGateway delegatedFrom(PaymentGatewayPort port) {
		FakePaymentGateway fake = new FakePaymentGateway();
		willAnswer(invocation -> fake.approve(
			invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)))
			.given(port).approve(any(), anyInt(), any());
		willAnswer(invocation -> fake.lookup(invocation.getArgument(0), invocation.getArgument(1)))
			.given(port).lookup(any(), any());
		willAnswer(invocation -> fake.cancel(invocation.getArgument(0), invocation.getArgument(1)))
			.given(port).cancel(any(), any());
		willAnswer(invocation -> fake.findRefundCancel(invocation.getArgument(0), invocation.getArgument(1),
			invocation.getArgument(2), invocation.getArgument(3)))
			.given(port).findRefundCancel(anyString(), anyString(), anyLong(), any());
		return fake;
	}

	@Override
	public PgApproveResult approve(Payment payment, int amount, PgCallSource source) {
		approveSources.add(source);
		approvePaymentNumbers.add(payment.getPaymentNumber());
		CountDownLatch hold = holdApproval;
		if (hold != null) {
			approvalHeld.countDown();
			await(hold);
		}
		PgApproveResult first = firstApprovals.get(payment.getPaymentNumber());
		PgApproveResult result = first != null ? first : approveAnswer.apply(payment, amount);
		if (result.outcome() != PgApproveResult.Outcome.APPROVED) {
			return result;
		}
		// 답을 정하는 사이 같은 키의 다른 요청이 먼저 승인됐으면 그 답을 준다.
		PgApproveResult earlier = firstApprovals.putIfAbsent(payment.getPaymentNumber(), result);
		PgApproveResult approval = earlier != null ? earlier : result;
		approvedPaymentNumbers.add(approval.payment().paymentNumber());
		registerPayment(approval.payment().pgPaymentKey(), approval.payment().amount());
		return loseNextApprovalAnswer.getAndSet(false) ? approveNoAnswer() : approval;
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

	/** 다음 승인 하나는 결제사에서 성립하지만 답이 닿지 않는다 */
	public void loseNextApprovalAnswer() {
		this.loseNextApprovalAnswer.set(true);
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
		return approveSources.size();
	}

	public List<PgCallSource> approveSources() {
		return List.copyOf(approveSources);
	}

	/** 승인 호출마다 보낸 결제 번호. 승인의 결제사 멱등키이기도 하다 */
	public List<String> approvePaymentNumbers() {
		return List.copyOf(approvePaymentNumbers);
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

	// ── 환불 취소 ────────────────────────────────────────────────

	@Override
	public PgCancelResult cancel(PgCancelRequest request, PgCallSource source) {
		Runnable interleaved = beforeNextCancel.getAndSet(null);
		if (interleaved != null) {
			interleaved.run();
		}
		cancelRequests.add(request);
		cancelSources.add(source);
		CancelReply reply = cancelReply.apply(request);
		if (reply.kind() == CancelReply.Kind.LOST_BEFORE_ARRIVAL) {
			return cancelNoAnswer();
		}
		if (reply.kind() == CancelReply.Kind.TRANSIENT_ANSWER) {
			return reply.answer();
		}

		String key = request.pgIdempotencyKey();
		synchronized (cancelLock) {
			PgCancelResult first = firstAnswers.get(key);
			if (first != null) {
				return reply.kind() == CancelReply.Kind.PROCESS_THEN_LOSE_ANSWER ? cancelNoAnswer() : first;
			}
			if (keysInFlight.contains(key)) {
				return cancelError("IDEMPOTENT_REQUEST_PROCESSING",
					PgCancelAnswer.undetermined(RefundPendingAnswer.IN_FLIGHT), false);
			}
			if (paymentsInFlight.contains(request.pgPaymentKey())) {
				PgCancelResult refunding = cancelError("ALREADY_REFUNDING_PAYMENT",
					PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), false);
				firstAnswers.put(key, refunding);
				return refunding;
			}
			keysInFlight.add(key);
			paymentsInFlight.add(request.pgPaymentKey());
		}

		try {
			CountDownLatch hold = holdCancel;
			if (hold != null) {
				cancelHeld.countDown();
				await(hold);
			}
			synchronized (cancelLock) {
				PgCancelResult answer = reply.kind() == CancelReply.Kind.ANSWER ? reply.answer() : process(request);
				firstAnswers.put(key, answer);
				return reply.kind() == CancelReply.Kind.PROCESS_THEN_LOSE_ANSWER ? cancelNoAnswer() : answer;
			}
		} finally {
			synchronized (cancelLock) {
				keysInFlight.remove(key);
				paymentsInFlight.remove(request.pgPaymentKey());
			}
		}
	}

	@Override
	public PgRefundLookupResult findRefundCancel(
		String pgPaymentKey,
		String refundKey,
		long refundAmount,
		PgCallSource source
	) {
		refundLookupSources.add(source);
		Function<String, PgRefundLookupResult> answer = refundLookupAnswer;
		if (answer != null) {
			return answer.apply(pgPaymentKey);
		}
		synchronized (cancelLock) {
			Long total = paymentAmounts.get(pgPaymentKey);
			if (total == null) {
				return new PgRefundLookupResult(PgRefundLookup.unanswered(), "NOT_FOUND_PAYMENT", false, false);
			}
			return new PgRefundLookupResult(lookupOf(pgPaymentKey, refundKey, refundAmount), null, false, false);
		}
	}

	/** 결제사에 결제가 있다고 알린다. 승인 답을 준 결제는 저절로 알려진다 */
	public void registerPayment(String pgPaymentKey, long totalAmount) {
		synchronized (cancelLock) {
			paymentAmounts.put(pgPaymentKey, totalAmount);
		}
	}

	/**
	 * 이 가짜의 취소 호출을 거치지 않은 취소를 결제사 취소 내역에 넣는다. 환불 키를 주면 그 환불의 표시를 단 취소이고,
	 * 비우면 사유가 서버의 표시로 시작하지 않는 상점관리자 직접 취소다.
	 *
	 * @return 그 취소의 거래 키
	 */
	public String addPgCancel(String pgPaymentKey, String refundKey, boolean done, long amount) {
		synchronized (cancelLock) {
			String cancelReason = refundKey == null ? MERCHANT_CANCEL_REASON : "[" + refundKey + "-0] ORDER_CANCELED";
			FakePgCancel cancel = newCancel(refundKey, cancelReason, done, amount);
			pgCancels.computeIfAbsent(pgPaymentKey, ignored -> new ArrayList<>()).add(cancel);
			return cancel.transactionKey();
		}
	}

	/** 취소 호출마다 결제사 쪽에서 무슨 일이 있는지 정한다. 기본은 토스처럼 처리하고 답한다 */
	public void answerCancel(Function<PgCancelRequest, CancelReply> reply) {
		this.cancelReply = reply;
	}

	public void answerCancel(CancelReply reply) {
		this.cancelReply = request -> reply;
	}

	/** 다음 취소 호출 하나가 결제사에 닿기 직전에 이 일을 한다. 조회와 취소 사이에 다른 취소를 끼워 넣을 때 쓴다 */
	public void beforeNextCancel(Runnable action) {
		this.beforeNextCancel.set(action);
	}

	/** 환불 취소 조회의 답을 정한다. 비우면 쌓인 취소 내역으로 답한다 */
	public void answerRefundLookup(Function<String, PgRefundLookupResult> answer) {
		this.refundLookupAnswer = answer;
	}

	public void answerRefundLookup(PgRefundLookupResult answer) {
		this.refundLookupAnswer = answer == null ? null : pgPaymentKey -> answer;
	}

	/** 다음 취소 호출부터 결제사가 처리하기 전에 붙잡아 둔다. {@link #releaseCancel}까지 답하지 않는다 */
	public void holdCancel() {
		this.cancelHeld = new CountDownLatch(1);
		this.holdCancel = new CountDownLatch(1);
	}

	/** 붙잡힌 취소 호출이 들어올 때까지 기다린다 */
	public boolean awaitCancelHeld() throws InterruptedException {
		return cancelHeld.await(HOLD_SECONDS, TimeUnit.SECONDS);
	}

	public void releaseCancel() {
		CountDownLatch hold = holdCancel;
		holdCancel = null;
		if (hold != null) {
			hold.countDown();
		}
	}

	/** 결제사 취소 내역. 상점관리자에서 보는 것과 같다 */
	public List<FakePgCancel> pgCancels(String pgPaymentKey) {
		synchronized (cancelLock) {
			return List.copyOf(pgCancels.getOrDefault(pgPaymentKey, List.of()));
		}
	}

	public int cancelCalls() {
		return cancelRequests.size();
	}

	public List<PgCancelRequest> cancelRequests() {
		return List.copyOf(cancelRequests);
	}

	public List<PgCallSource> cancelSources() {
		return List.copyOf(cancelSources);
	}

	public int refundLookupCalls() {
		return refundLookupSources.size();
	}

	public List<PgCallSource> refundLookupSources() {
		return List.copyOf(refundLookupSources);
	}

	/** 토스처럼 잔액을 따져 취소를 쌓고, 답에는 이 환불의 결제사 취소를 싣는다 */
	private PgCancelResult process(PgCancelRequest request) {
		Long total = paymentAmounts.get(request.pgPaymentKey());
		if (total == null) {
			return cancelError("NOT_FOUND_PAYMENT", PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED), false);
		}
		List<FakePgCancel> cancels = pgCancels.computeIfAbsent(request.pgPaymentKey(), ignored -> new ArrayList<>());
		long balance = balance(total, cancels);
		if (request.refundableAmount() != null && request.refundableAmount() != balance) {
			return cancelError("NOT_MATCHES_REFUNDABLE_AMOUNT", "잔액 결과가 일치하지 않습니다.",
				PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED), false);
		}
		if (request.amount() > balance) {
			return cancelError("NOT_CANCELABLE_AMOUNT",
				PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED), false);
		}
		String cancelReason = "[" + request.pgIdempotencyKey() + "] " + request.reason().name();
		cancels.add(newCancel(request.refundKey(), cancelReason, true, request.amount()));
		PgRefundLookup lookup = lookupOf(request.pgPaymentKey(), request.refundKey(), request.amount());
		return cancelAnswered(PgCancelAnswer.succeeded(lookup.cancels()));
	}

	private PgRefundLookup lookupOf(String pgPaymentKey, String refundKey, long refundAmount) {
		List<FakePgCancel> cancels = pgCancels.getOrDefault(pgPaymentKey, List.of());
		List<PgRefundCancel> matched = new ArrayList<>();
		boolean otherAmount = false;
		boolean notDone = false;
		boolean foreign = false;
		for (FakePgCancel cancel : cancels) {
			if (!Refund.isSentByServer(cancel.cancelReason())) {
				foreign = true;
			}
			if (!refundKey.equals(cancel.refundKey())) {
				continue;
			}
			if (!cancel.done()) {
				notDone = true;
			} else if (cancel.amount() != refundAmount) {
				otherAmount = true;
			} else {
				matched.add(new PgRefundCancel(
					refundKey, true, cancel.amount(), cancel.transactionKey(), cancel.canceledAt()));
			}
		}
		long balance = balance(paymentAmounts.get(pgPaymentKey), cancels);
		PgRefundLookup lookup;
		if (!matched.isEmpty()) {
			lookup = PgRefundLookup.found(matched, balance);
		} else if (otherAmount) {
			lookup = PgRefundLookup.amountMismatch(balance);
		} else {
			lookup = notDone ? PgRefundLookup.notDone(balance) : PgRefundLookup.none(balance);
		}
		return lookup.withForeignCancelExists(foreign);
	}

	private static long balance(long total, List<FakePgCancel> cancels) {
		return total - cancels.stream().filter(FakePgCancel::done).mapToLong(FakePgCancel::amount).sum();
	}

	private FakePgCancel newCancel(String refundKey, String cancelReason, boolean done, long amount) {
		return new FakePgCancel(refundKey, cancelReason, done, amount,
			"cancel-tx-" + transactionSeq.incrementAndGet(), OffsetDateTime.now());
	}

	/**
	 * 결제사 취소 내역의 항목 하나.
	 *
	 * @param refundKey    취소 사유의 표시에 실린 환불 키. 상점관리자에서 직접 취소한 것은 없다
	 * @param cancelReason 취소 사유
	 */
	public record FakePgCancel(
		String refundKey,
		String cancelReason,
		boolean done,
		long amount,
		String transactionKey,
		OffsetDateTime canceledAt
	) {
	}

	/** 취소 호출 하나에 결제사 쪽에서 일어나는 일 */
	public record CancelReply(Kind kind, PgCancelResult answer) {

		public enum Kind {
			/** 토스처럼 처리하고 그 답을 이 키의 답으로 남긴다 */
			PROCESS,
			/** 처리하고 답을 남기지만 응답이 닿지 않는다 */
			PROCESS_THEN_LOSE_ANSWER,
			/** 요청이 결제사에 닿지 않는다 */
			LOST_BEFORE_ARRIVAL,
			/** 처리하지 않고 이 답을 이 키의 답으로 남긴다. 결제사가 오류 코드로 답한 경우다 */
			ANSWER,
			/** 처리하지도 남기지도 않고 이 답만 준다. 결제사 앞단이 막은 429·5xx 같은 경우다 */
			TRANSIENT_ANSWER
		}

		public static CancelReply process() {
			return new CancelReply(Kind.PROCESS, null);
		}

		public static CancelReply processThenLoseAnswer() {
			return new CancelReply(Kind.PROCESS_THEN_LOSE_ANSWER, null);
		}

		public static CancelReply lostBeforeArrival() {
			return new CancelReply(Kind.LOST_BEFORE_ARRIVAL, null);
		}

		public static CancelReply answer(PgCancelResult answer) {
			return new CancelReply(Kind.ANSWER, answer);
		}

		public static CancelReply transientAnswer(PgCancelResult answer) {
			return new CancelReply(Kind.TRANSIENT_ANSWER, answer);
		}
	}

	// ── 답 만들기 ────────────────────────────────────────────────

	public static PgApproveResult approved(String paymentNumber, String pgPaymentKey, int amount, PgMethod method) {
		return PgApproveResult.approved(
			new PgPaymentSnapshot(paymentNumber, pgPaymentKey, amount, method, "tx-" + paymentNumber), record());
	}

	public static PgApproveResult declined(String reason) {
		return PgApproveResult.declined(reason, record());
	}

	/** 읽기 시간이 초과돼 답을 받지 못한 승인 */
	public static PgApproveResult approveNoAnswer() {
		return PgApproveResult.undetermined(false, false, null, true,
			new PgCallRecord(PgErrorType.TIMEOUT, null, null, "READ_TIMEOUT"));
	}

	/** 결제사가 판단할 수 없는 오류 코드로 답한 승인 */
	public static PgApproveResult approveError(
		int httpStatus,
		String pgCode,
		boolean declinedWithoutReason,
		String reason
	) {
		return PgApproveResult.undetermined(true, declinedWithoutReason, reason, false,
			new PgCallRecord(PgErrorType.HTTP, pgCode, httpStatus, "{}"));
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

	public static PgLookupResult lookupAwaitingApproval(String paymentNumber, Integer amount) {
		return PgLookupResult.found(PgLookupResult.Status.AWAITING_APPROVAL,
			new PgPaymentSnapshot(paymentNumber, null, amount, null, null), null, false);
	}

	public static PgLookupResult lookupNotFinished(String paymentNumber, Integer amount) {
		return PgLookupResult.found(PgLookupResult.Status.NOT_FINISHED,
			new PgPaymentSnapshot(paymentNumber, null, amount, null, null), null, false);
	}

	/** 결제사가 받아 답한 취소 */
	public static PgCancelResult cancelAnswered(PgCancelAnswer answer) {
		return new PgCancelResult(answer, null, null, false, false, record());
	}

	/** 결제사가 문구 없이 오류 코드로 답한 취소 */
	public static PgCancelResult cancelError(String pgCode, PgCancelAnswer answer, boolean authFailure) {
		return cancelError(pgCode, null, answer, authFailure);
	}

	/** 결제사가 오류 코드와 문구로 답한 취소 */
	public static PgCancelResult cancelError(
		String pgCode,
		String pgMessage,
		PgCancelAnswer answer,
		boolean authFailure
	) {
		return new PgCancelResult(answer, pgCode, pgMessage, authFailure, false,
			new PgCallRecord(PgErrorType.HTTP, pgCode, 400, "{}"));
	}

	/** 읽기 시간이 초과돼 답을 받지 못한 취소 */
	public static PgCancelResult cancelNoAnswer() {
		return new PgCancelResult(PgCancelAnswer.undetermined(RefundPendingAnswer.NO_ANSWER), null, null, false, true,
			new PgCallRecord(PgErrorType.TIMEOUT, null, null, "READ_TIMEOUT"));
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
