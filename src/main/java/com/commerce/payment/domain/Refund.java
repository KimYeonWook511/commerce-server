package com.commerce.payment.domain;

import java.time.LocalDateTime;

import com.commerce.common.jpa.BaseTimeEntity;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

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
 * <p>결제와 각자 aggregate 루트라 결제를 식별자로 참조한다. 접수까지만 하고 결제사로 보내지 않으므로
 * 접수 상태에서 다른 상태로 옮기는 전이가 없다. 결제사 호출에 쓰는 컬럼은 접수할 때 채워 두고, 결제사로
 * 보낼 때만 쓰는 시도 번호와 호출 시각은 매핑하지 않아 테이블 기본값(0과 NULL)으로 남는다.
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
			columnList = "status, reconcile_count, last_reconcile_at")
	}
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class Refund extends BaseTimeEntity {

	/**
	 * 결제사 호출 멱등키를 사건 키에서 파생할 때 붙이는 첫 호출 표시. 결제사로 보내지 않는 동안에는 이
	 * 값 하나다
	 */
	private static final String FIRST_CALL_SUFFIX = "-0";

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

	/** 결제사 호출 멱등키. 접수할 때 사건 키에서 파생해 채운다 */
	@Column(name = "pg_idempotency_key", nullable = false, length = 64)
	private String pgIdempotencyKey;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false)
	private RefundStatus status;

	/** 결제사가 발급한 취소 거래 번호. 결제사로 보내지 않는 동안 비어 있다 */
	@Column(name = "pg_transaction_id", length = 64)
	private String pgTransactionId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "review_code")
	private RefundReviewCode reviewCode;

	@Column(name = "review_detail")
	private String reviewDetail;

	/** 마지막으로 대사가 이 건을 집은 시각. 결제사로 보내지 않는 동안 비어 있다 */
	@Column(name = "last_reconcile_at")
	private LocalDateTime lastReconcileAt;

	/** 마지막으로 운영자에게 알린 시각. 통지를 보낸 뒤에 찍는다 */
	@Column(name = "last_notify_at")
	private LocalDateTime lastNotifyAt;

	/** 대사가 이 건을 몇 번 집었나 */
	@Column(name = "reconcile_count", nullable = false)
	private int reconcileCount;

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
		this.pgIdempotencyKey = refundKey + FIRST_CALL_SUFFIX;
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
}
