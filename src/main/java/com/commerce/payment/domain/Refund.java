package com.commerce.payment.domain;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import com.commerce.common.jpa.BaseTimeEntity;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.policy.RefundPostProcessPolicy;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * "얼마를 왜 돌려준다"는 의도 하나. 판정과 한도 계산이 기대는 금액의 정본이다.
 *
 * <p>결제와 각자 aggregate 루트라 결제를 식별자로 참조한다. 상태를 바꾸는 일과 상태를 바꾸지 않는 행 변경
 * (집기, 보류한 답 바꾸기, 완료 알림 기록)은 모두 이 클래스의 메서드로 한다. 받을 수 없는 상태이거나 근거가
 * 지금 행과 다르면 던지지 않고 바꾸지 않았다는 값을 돌려준다 — 여러 흐름이 같은 환불을 다루므로 진 쪽이
 * 물러나는 것은 정상 흐름이다.
 *
 * <p>찍는 시각은 DB 컬럼과 같은 마이크로초로 자른다. 집기가 돌려준 근거 값이 저장했다 다시 읽은 행과 같아야
 * 뒤의 전이가 그 근거로 대조할 수 있다.
 */
@Entity
@Table(
	name = "tbl_refund",
	uniqueConstraints = {
		@UniqueConstraint(name = "uk_refund_refund_key", columnNames = {"refund_key"}),
		@UniqueConstraint(name = "uk_refund_payment_idempotency",
			columnNames = {"payment_id", "requester", "idempotency_key"}),
		@UniqueConstraint(name = "uk_refund_member_idempotency", columnNames = {"member_id", "idempotency_key"}),
		@UniqueConstraint(name = "uk_refund_pg_idempotency_key", columnNames = {"pg_idempotency_key"})
	},
	indexes = {
		@Index(name = "idx_refund_payment", columnList = "payment_id"),
		@Index(name = "idx_refund_status_reconcile",
			columnList = "status, reconcile_count, last_reconcile_at"),
		@Index(name = "idx_refund_status_created", columnList = "status, created_at, id")
	}
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class Refund extends BaseTimeEntity {

	/** 결제사 취소 둘 이상의 거래 키를 남기는 컬럼 길이 */
	private static final int PG_DUPLICATE_DETAIL_LENGTH = 500;

	private static final int REJECT_REASON_LENGTH = 255;

	private static final String REFUND_KEY_PREFIX = "RF-";

	/**
	 * 환불 키는 모두 이 길이다. 결제사 취소 내역에서 이 환불의 취소를 환불 키 앞부분으로 가르므로, 길이가
	 * 다르면 한 환불 키가 다른 환불 키의 앞부분이 될 수 있다.
	 */
	private static final int REFUND_KEY_LENGTH = REFUND_KEY_PREFIX.length() + 32;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Version
	@Column(nullable = false)
	private Long version;

	/** 어느 결제의 환불인가. 독립 aggregate라 식별자 참조이며, 소유 확인이 이 값을 타고 들어온다 */
	@Column(name = "payment_id", nullable = false)
	private Long paymentId;

	/**
	 * 회원 취소의 회원 번호. 취소 멱등 키를 같은 회원 안에서 하나로 묶는다. 시스템 환불은 사유 값을 키로
	 * 써서 회원 단위로 묶으면 같은 회원의 다른 결제끼리 겹치므로 비워 그 제약에서 뺀다.
	 */
	@Column(name = "member_id")
	private Long memberId;

	/** 환불 사건 키 */
	@Column(name = "refund_key", nullable = false, length = 40)
	private String refundKey;

	/**
	 * 환불 요청 멱등키. 회원 환불은 밖에서 받은 값을, 시스템이 만드는 환불은 사유 값을 담는다.
	 * 비워 두면 유일 검사에서 빠져 DB가 중복을 못 막고, 같은 자리가 두 번 돌면 환불이 둘 생긴다.
	 */
	@Column(name = "idempotency_key", nullable = false, length = 64)
	private String idempotencyKey;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false, length = 20)
	private RefundRequester requester;

	/** 이번 환불 금액. 만들어진 뒤 바뀌지 않는다 — 결제 행의 돌려주기로 한 금액이 그 전제 위에 서 있다 */
	@Column(nullable = false)
	private int amount;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false)
	private RefundReason reason;

	/** 이 환불로 결제사에 새 멱등키를 낸 횟수. 0부터다 */
	@Column(name = "attempt_seq", nullable = false)
	private int attemptSeq;

	/** 결제사 호출 멱등키. 환불 키와 시도 번호로 만든다 */
	@Column(name = "pg_idempotency_key", nullable = false, length = 64)
	private String pgIdempotencyKey;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false)
	private RefundStatus status;

	/** 이 환불의 결제사 취소의 거래 키. 둘 이상이었으면 가장 먼저 취소된 것이다. 결제사 취소로 완료할 때 채운다 */
	@Column(name = "pg_transaction_id", length = 64)
	private String pgTransactionId;

	/** 이 환불의 결제사 취소가 둘 이상이었나. 결제사에서 두 번 취소돼 운영자가 한 번 몫을 돌려받아야 한다 */
	@Column(name = "pg_duplicate_cancel", nullable = false)
	private boolean pgDuplicateCancel;

	/** 결제사 취소가 둘 이상이었을 때 그 모든 거래 키 */
	@Column(name = "pg_duplicate_detail", length = PG_DUPLICATE_DETAIL_LENGTH)
	private String pgDuplicateDetail;

	/** 운영자 환불 대상으로 남아 있는 까닭. 넘길 때마다 덮어쓰고 완료돼도 지우지 않는다 */
	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "review_code")
	private RefundReviewCode reviewCode;

	/** 결제사 취소 답으로 운영자 환불 대상이 됐을 때 그 결제사 코드. 조회나 1시간 넘기기로 갔으면 비어 있다 */
	@Column(name = "review_detail")
	private String reviewDetail;

	/** 환불 거절 사유. 까닭이 결제사 거절일 때 결제사가 준 문구다. 읽을 때는 {@link #rejectReason()}을 쓴다 */
	@Getter(AccessLevel.NONE)
	@Column(name = "reject_reason", length = REJECT_REASON_LENGTH)
	private String rejectReason;

	/**
	 * 마지막으로 보낸 결제사 취소의 답의 뜻. 운영자 환불 대상으로 넘어간 뒤에도 남아 다음에 보낼 키를 정한다.
	 * 보내지 않은 전이는 바꾸지 않는다
	 */
	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "pending_answer")
	private RefundPendingAnswer pendingAnswer;

	/** 결제사 취소를 마지막으로 보낸 시각. 보낸 적이 없으면 비어 있다 */
	@Column(name = "last_requested_at")
	private LocalDateTime lastRequestedAt;

	/** 마지막으로 대사나 넘긴 뒤 조회가 이 건을 집은 시각 */
	@Column(name = "last_reconcile_at")
	private LocalDateTime lastReconcileAt;

	/** 마지막으로 운영자에게 알린 시각. 통지를 보낸 뒤에 찍는다 */
	@Column(name = "last_notify_at")
	private LocalDateTime lastNotifyAt;

	/** 완료 알림을 보낸 시각. 보내는 데 성공한 뒤에 찍는다 */
	@Column(name = "completion_notify_at")
	private LocalDateTime completionNotifyAt;

	/** 대사나 넘긴 뒤 조회가 이 건을 집은 횟수. 다시 집는 간격을 고르는 데 쓰고 되돌리지 않는다 */
	@Column(name = "reconcile_count", nullable = false)
	private int reconcileCount;

	/** 운영자 환불이 이 환불을 집거나 보내기 직전 확인을 커밋한 시각. 운영자 환불이 처리하지 않을 때는 비어 있다 */
	@Column(name = "retry_started_at")
	private LocalDateTime retryStartedAt;

	private Refund(
		Long paymentId,
		Long memberId,
		String refundKey,
		RefundRequester requester,
		String idempotencyKey,
		int amount,
		RefundReason reason
	) {
		this.paymentId = paymentId;
		this.memberId = memberId;
		this.refundKey = refundKey;
		this.requester = requester;
		this.idempotencyKey = idempotencyKey;
		this.amount = amount;
		this.reason = reason;
		this.status = RefundStatus.READY;
		this.reconcileCount = 0;
		this.attemptSeq = 0;
		this.pgIdempotencyKey = pgIdempotencyKeyOf(refundKey, 0);
	}

	/**
	 * 환불 사건을 연다. 생성 불변식이 사는 유일한 관문이다 — 금액이 0보다 큰지, 요청자를 가리지 않고
	 * 요청 키가 있는지, 환불 키의 형식, 회원 취소에만 회원 번호가 있는지를 여기서 지킨다.
	 *
	 * @throws IllegalArgumentException 환불 키 형식이나 요청자별 회원 번호가 어긋날 때. 부르는 쪽의 결함이다
	 */
	public static Refund open(
		Long paymentId,
		Long memberId,
		String refundKey,
		RefundRequester requester,
		String idempotencyKey,
		int amount,
		RefundReason reason
	) {
		if (amount <= 0) {
			throw new PaymentException(PaymentErrorCode.REFUND_AMOUNT_INVALID);
		}
		if (idempotencyKey == null || idempotencyKey.isBlank()) {
			throw new PaymentException(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_REQUIRED);
		}
		if (refundKey == null || refundKey.length() != REFUND_KEY_LENGTH
			|| !refundKey.startsWith(REFUND_KEY_PREFIX)) {
			throw new IllegalArgumentException("환불 키가 형식에 맞지 않는다 refundKey=" + refundKey);
		}
		if ((requester == RefundRequester.MEMBER) != (memberId != null)) {
			throw new IllegalArgumentException(
				"회원 번호는 회원 취소 환불에만 있어야 한다 requester=" + requester + " memberId=" + memberId);
		}
		return new Refund(paymentId, memberId, refundKey, requester, idempotencyKey, amount, reason);
	}

	/**
	 * 같은 요청 키로 다시 온 요청이 이 사건을 만든 그 요청과 같은지 확인한다. 다르면 이 사건을 돌려주지
	 * 않고 거절한다 — 그러면 요청한 환불이 실행되지 않았는데 성공 응답이 나간다.
	 *
	 * <p>금액과 사유를 모두 본다. 전액환불만 하는 동안에는 둘 다 늘 같아 거절될 일이 없지만, 부분환불이
	 * 오면 금액 비교가 그 방어의 전부가 된다.
	 */
	public void requireSameRequest(int amount, RefundReason reason) {
		if (this.amount != amount || this.reason != reason) {
			throw new PaymentException(PaymentErrorCode.REFUND_IDEMPOTENCY_KEY_CONFLICT);
		}
	}

	/** 통지를 보낸 뒤에 남긴다 */
	public void recordNotified(LocalDateTime notifiedAt) {
		this.lastNotifyAt = notifiedAt;
	}

	/** 지금 행의 근거 값. 대상을 고를 때 본 값으로 집기에 넘긴다 */
	public RefundBasis basis() {
		return new RefundBasis(status, attemptSeq, reconcileCount, lastRequestedAt, retryStartedAt);
	}

	/**
	 * 결제사로 보내기 직전에 집는다. 부르기 전에 따로 커밋해 다른 흐름이 같은 환불을 부르지 않게 한다.
	 *
	 * <p>고를 때 본 값이 그대로이고, 지금 시각에 열린 지 55분이 안 됐을 때만 집는다. 고른 뒤 늦게 집어도
	 * 보내기 멈춤을 넘지 않게 하기 위해서다. 접수 상태는 같은 키로만, 결과를 모르는 환불은 판정이 정한 키로
	 * 보낸다.
	 *
	 * @return 집었으면 뒤의 답 반영이 대조할 근거 값, 집지 않았으면 비어 있다
	 */
	public Optional<RefundBasis> claimForSend(
		RefundBasis observed,
		RefundSendKey key,
		LocalDateTime now,
		RefundPostProcessPolicy policy
	) {
		boolean claimable = (status == RefundStatus.READY && key == RefundSendKey.SAME)
			|| status == RefundStatus.UNKNOWN;
		if (!claimable || !matches(observed, status) || policy.isSendStopped(getCreatedAt(), now)) {
			return Optional.empty();
		}
		if (key == RefundSendKey.NEW) {
			this.attemptSeq++;
			this.pgIdempotencyKey = pgIdempotencyKeyOf(refundKey, attemptSeq);
		}
		this.lastRequestedAt = toColumnPrecision(now);
		this.pendingAnswer = null;
		this.status = RefundStatus.IN_PROGRESS;
		return Optional.of(basis());
	}

	/**
	 * 보낸 취소의 결제사 답으로 결과를 판단할 수 없다. 그 답을 받은 집기의 근거가 그대로일 때만 바꾼다 — 같은 키로
	 * 다시 집었으면 마지막으로 보낸 시각이 달라 앞 집기의 늦은 답은 반영되지 않는다.
	 *
	 * @return 바꿨으면 true
	 */
	public boolean markUnknown(RefundBasis basis, RefundPendingAnswer pendingAnswer) {
		Objects.requireNonNull(pendingAnswer);
		if (!matches(basis, RefundStatus.IN_PROGRESS)) {
			return false;
		}
		this.pendingAnswer = pendingAnswer;
		this.status = RefundStatus.UNKNOWN;
		return true;
	}

	/**
	 * 조회에 이 환불의 표시가 붙은 끝나지 않은 취소가 있다. 결과를 모르는 채로 두고 보류한 답만 바꿔, 다음 차례에
	 * 다시 보내지 않게 한다.
	 *
	 * @return 바꿨으면 true
	 */
	public boolean holdAnswerMismatch(RefundBasis basis) {
		if (!matches(basis, RefundStatus.UNKNOWN)) {
			return false;
		}
		this.pendingAnswer = RefundPendingAnswer.ANSWER_MISMATCH;
		return true;
	}

	/**
	 * 보낸 취소의 결제사 답이 취소될 수 없음이거나 금액이 다름이라 운영자 환불 대상으로 넘긴다. 그 답의 뜻을 남겨
	 * 운영자 환불이 보낼 키를 정하게 한다.
	 *
	 * @param reviewCode 취소될 수 없다는 답의 까닭이거나 {@link RefundReviewCode#PG_CANCEL_AMOUNT_MISMATCH}
	 * @param pgCode     결제사 코드. 기록용이고 분기에 쓰지 않는다
	 * @param pgMessage  결제사 오류 응답의 문구. 없을 수 있다
	 * @return 바꿨으면 true
	 * @throws IllegalArgumentException 결제사 답으로 갈 수 없는 까닭일 때. 부르는 쪽의 결함이다
	 */
	public boolean reviewByAnswer(RefundBasis basis, RefundReviewCode reviewCode, String pgCode, String pgMessage) {
		RefundPendingAnswer answer = answerOf(reviewCode);
		if (!matches(basis, RefundStatus.IN_PROGRESS)) {
			return false;
		}
		this.pendingAnswer = answer;
		toManualReview(reviewCode, pgCode, pgMessage);
		return true;
	}

	/**
	 * 결과를 모르는 환불을 조회한 결과로 운영자 환불 대상으로 넘긴다. 보낸 것이 아니라 마지막 답의 뜻은 그대로 둔다.
	 *
	 * @return 바꿨으면 true
	 */
	public boolean reviewByLookup(RefundBasis basis, RefundReviewCode reviewCode) {
		if (!matches(basis, RefundStatus.UNKNOWN)) {
			return false;
		}
		toManualReview(reviewCode, null, null);
		return true;
	}

	/**
	 * 열린 지 1시간이 되도록 완료되지 않아 결제사를 부르지 않고 운영자 환불 대상으로 넘긴다. 고를 때 본 값이
	 * 그대로이고 지금 시각으로도 1시간이 됐을 때만 바꾼다. 답을 기다리던 중이었으면 답을 받지 못한 것으로 남긴다.
	 *
	 * @return 바꿨으면 true
	 */
	public boolean handOver(RefundBasis observed, LocalDateTime now, RefundPostProcessPolicy policy) {
		boolean unsettled = status == RefundStatus.READY
			|| status == RefundStatus.IN_PROGRESS
			|| status == RefundStatus.UNKNOWN;
		if (!unsettled || !matches(observed, status) || !policy.isHandOverDue(getCreatedAt(), now)) {
			return false;
		}
		if (status == RefundStatus.IN_PROGRESS) {
			this.pendingAnswer = RefundPendingAnswer.NO_ANSWER;
		}
		toManualReview(RefundReviewCode.UNSETTLED_TOO_LONG, null, null);
		return true;
	}

	/**
	 * 환불 대사가 조회하기 전에 집는다. 보낸 지 유예가 지난 {@code IN_PROGRESS}는 답을 받지 못한 것으로 보고 결과를
	 * 모름으로 바꾼다. 지금 시각으로 1시간이 됐으면 1시간 넘기기의 몫이라 집지 않는다.
	 *
	 * @return 집었으면 조회 뒤의 전이가 대조할 근거 값, 집지 않았으면 비어 있다
	 */
	public Optional<RefundBasis> claimForReconcile(
		RefundBasis observed,
		LocalDateTime now,
		RefundPostProcessPolicy policy
	) {
		if (status != RefundStatus.UNKNOWN && status != RefundStatus.IN_PROGRESS) {
			return Optional.empty();
		}
		if (!matches(observed, status) || policy.isHandOverDue(getCreatedAt(), now)) {
			return Optional.empty();
		}
		if (status == RefundStatus.IN_PROGRESS) {
			if (!policy.isPastSendGrace(lastRequestedAt, now)) {
				return Optional.empty();
			}
			this.pendingAnswer = RefundPendingAnswer.NO_ANSWER;
			this.status = RefundStatus.UNKNOWN;
		}
		recordPicked(now);
		return Optional.of(basis());
	}

	/**
	 * 넘긴 뒤 조회가 조회하기 전에 집는다. 결제사에 보낸 적 없는 환불은 결제사 취소가 생길 수 없어 집지 않는다.
	 *
	 * @return 집었으면 조회 뒤의 완료가 대조할 근거 값, 집지 않았으면 비어 있다
	 */
	public Optional<RefundBasis> claimForRecheck(RefundBasis observed, LocalDateTime now) {
		if (lastRequestedAt == null || !matches(observed, RefundStatus.MANUAL_REVIEW)) {
			return Optional.empty();
		}
		recordPicked(now);
		return Optional.of(basis());
	}

	/**
	 * 결제사 취소로 완료한다. 결제 행의 돌려준 금액과 따로 놀지 않도록 결제만 부른다.
	 *
	 * @param cancels 이 환불의 결제사 취소. 결제가 하나하나 대조한 뒤 넘긴다
	 * @return 바꿨으면 true, 기대 상태가 아니거나 근거가 낡았으면 false
	 */
	boolean confirmPgCancel(List<PgRefundCancel> cancels, RefundBasis basis, RefundStatus expectedStatus) {
		boolean acceptable = expectedStatus == RefundStatus.IN_PROGRESS
			|| expectedStatus == RefundStatus.UNKNOWN
			|| expectedStatus == RefundStatus.MANUAL_REVIEW;
		if (!acceptable || !matches(basis, expectedStatus)) {
			return false;
		}
		// 두 번 취소됐으면 먼저 성립한 쪽을 이 환불의 취소로 남긴다. 취소 시각을 못 읽은 항목은 뒤로 미룬다.
		PgRefundCancel earliest = cancels.stream()
			.min(Comparator.comparing(PgRefundCancel::canceledAt, Comparator.nullsLast(Comparator.naturalOrder())))
			.orElseThrow();
		this.pgTransactionId = earliest.transactionKey();
		if (cancels.size() > 1) {
			this.pgDuplicateCancel = true;
			this.pgDuplicateDetail = truncate(
				cancels.stream().map(PgRefundCancel::transactionKey).collect(Collectors.joining(",")),
				PG_DUPLICATE_DETAIL_LENGTH);
		}
		this.pendingAnswer = null;
		this.status = RefundStatus.SUCCEEDED;
		return true;
	}

	/** 운영자 환불 대상인 이유. 운영자 환불 대상이 아니면 없다 */
	public RefundReviewReason reviewReason() {
		return status == RefundStatus.MANUAL_REVIEW && reviewCode != null ? reviewCode.reason() : null;
	}

	/** 환불 거절 사유. 운영자 환불 대상이 아니면 없다 */
	public String rejectReason() {
		return status == RefundStatus.MANUAL_REVIEW ? rejectReason : null;
	}

	/**
	 * 운영자에게 완료 알림을 보내야 하나. 사람이 처리를 거쳤거나 결제사에서 두 번 취소된 채 결제사 취소로 완료돼,
	 * 운영자가 직접 돌려준 몫이나 한 번 몫을 돌려받아야 할 수 있는 환불이다. 대상을 고를 때와 보내기 직전에 이
	 * 판정 하나로 본다.
	 */
	public boolean needsCompletionNotice() {
		return status == RefundStatus.SUCCEEDED
			&& pgTransactionId != null
			&& completionNotifyAt == null
			&& (reviewCode != null || pgDuplicateCancel);
	}

	/**
	 * 완료 알림을 보내는 데 성공한 뒤 남긴다. 먼저 남기면 전송이 실패했을 때 다시 보내지 않는다.
	 *
	 * @return 남겼으면 true, 완료가 아니라 남기지 않았으면 false
	 */
	public boolean recordCompletionNotified(LocalDateTime notifiedAt) {
		if (status != RefundStatus.SUCCEEDED) {
			return false;
		}
		this.completionNotifyAt = toColumnPrecision(notifiedAt);
		return true;
	}

	/** 근거가 지금 행과 같고 둘 다 기대 상태인가 */
	private boolean matches(RefundBasis basis, RefundStatus expectedStatus) {
		return status == expectedStatus
			&& basis.status() == expectedStatus
			&& basis.attemptSeq() == attemptSeq
			&& basis.reconcileCount() == reconcileCount
			&& Objects.equals(basis.lastRequestedAt(), lastRequestedAt)
			&& Objects.equals(basis.retryStartedAt(), retryStartedAt);
	}

	private void recordPicked(LocalDateTime now) {
		this.reconcileCount++;
		this.lastReconcileAt = toColumnPrecision(now);
	}

	/**
	 * 운영자 환불 대상으로 가거나 머무는 전이가 모두 거치는 관문. 환불 거절 사유는 결제사 거절이고 결제사가 문구를
	 * 줬을 때만 남긴다. 마지막 답의 뜻은 보낸 전이만 바꾸므로 여기서 건드리지 않는다.
	 */
	private void toManualReview(RefundReviewCode reviewCode, String reviewDetail, String pgMessage) {
		this.reviewCode = Objects.requireNonNull(reviewCode);
		this.reviewDetail = reviewDetail;
		this.rejectReason = reviewCode.reason() == RefundReviewReason.PG_REJECTED && pgMessage != null
			&& !pgMessage.isBlank() ? truncate(pgMessage, REJECT_REASON_LENGTH) : null;
		this.status = RefundStatus.MANUAL_REVIEW;
	}

	/** 결제사 답으로 넘길 때 남길 그 답의 뜻 */
	private static RefundPendingAnswer answerOf(RefundReviewCode reviewCode) {
		if (reviewCode.reason() == RefundReviewReason.PG_REJECTED) {
			return RefundPendingAnswer.REJECTED;
		}
		if (reviewCode == RefundReviewCode.PG_CANCEL_AMOUNT_MISMATCH) {
			return RefundPendingAnswer.ANSWER_MISMATCH;
		}
		throw new IllegalArgumentException("결제사 취소 답으로 갈 수 없는 까닭이다 reviewCode=" + reviewCode);
	}

	private static String pgIdempotencyKeyOf(String refundKey, int attemptSeq) {
		return refundKey + "-" + attemptSeq;
	}

	private static LocalDateTime toColumnPrecision(LocalDateTime at) {
		return at.truncatedTo(ChronoUnit.MICROS);
	}

	private static String truncate(String value, int maxLength) {
		return value.length() <= maxLength ? value : value.substring(0, maxLength);
	}
}
