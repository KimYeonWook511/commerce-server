package com.commerce.payment.domain;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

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
 * 한 번의 결제 시도. 결제창을 띄우기 전에 만들어지고 승인 결과로 종결되며, 실패하거나 중단된 시도도
 * 행으로 남는다. 주문·회원·환불은 식별자로만 참조한다.
 *
 * <p>활성 슬롯({@code activeOrderKey})이 "한 주문에 살아 있는 결제는 최대 하나"를 유일 제약으로
 * 표현한다. 살아 있는 동안 주문 식별자를 담고 종결되면 비운다 — MySQL이 NULL 중복을 허용하므로
 * 종결된 행은 얼마든지 쌓이고 값이 든 행은 언제나 최대 하나다.
 */
@Entity
@Table(
	name = "tbl_payment",
	uniqueConstraints = {
		@UniqueConstraint(name = "uk_payment_payment_number", columnNames = {"payment_number"}),
		@UniqueConstraint(name = "uk_payment_member_idempotency",
			columnNames = {"member_id", "idempotency_key"}),
		@UniqueConstraint(name = "uk_payment_active_order_key", columnNames = {"active_order_key"})
	},
	indexes = {
		@Index(name = "idx_payment_order", columnList = "order_id"),
		@Index(name = "idx_payment_member_order", columnList = "member_id, order_id, status"),
		@Index(name = "idx_payment_status_reconcile",
			columnList = "status, reconcile_count, last_reconcile_at")
	}
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class Payment extends BaseTimeEntity {

	/**
	 * 환불 사건 키 접두어. 시도 번호를 붙인 값이 결제사 한도를 넘지 못하도록 짧게 두고, 뒤에는 붙임표를
	 * 뺀 UUID를 붙여 35자로 고정한다 — 길이를 정해 두지 않으면 파생값이 한도에서 잘려 서로 다른 시도가
	 * 한 키로 접힌다.
	 */
	private static final String REFUND_KEY_PREFIX = "RF-";

	private static final Pattern PAYMENT_NUMBER_FORMAT = Pattern.compile("[A-Za-z0-9_=-]{6,64}");

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Version
	@Column(nullable = false)
	private Long version;

	@Column(name = "order_id", nullable = false)
	private Long orderId;

	@Column(name = "member_id", nullable = false)
	private Long memberId;

	/** 우리가 시도마다 새로 발급해 결제사에 주문 번호로 보내는 결제 번호 */
	@Column(name = "payment_number", nullable = false, length = 64)
	private String paymentNumber;

	/** 밖에서 받은 결제 시작 요청 멱등키. 유일 범위가 회원이라 같은 주문을 다시 결제하는 재시도는 막지 않는다 */
	@Column(name = "idempotency_key", nullable = false, length = 64)
	private String idempotencyKey;

	/**
	 * 결제사가 결제창 인증 뒤 발급한 결제 키. 승인 요청에 실려 와 승인 호출 직전에 담기고, 승인이 드러나면
	 * 그 승인의 값으로 덮인다. 클라이언트가 보낸 값을 검증 전에 담으므로 유일 제약을 두지 않는다
	 */
	@Column(name = "pg_payment_key", length = 200)
	private String pgPaymentKey;

	/** 결제사가 발급한 거래 번호. 승인이라는 거래 하나를 가리키며 판정에 쓰지 않는다 */
	@Column(name = "pg_transaction_id", length = 64)
	private String pgTransactionId;

	/** 결제 시작 시점 주문 금액의 사본 */
	@Column(nullable = false)
	private long amount;

	/** 결제사가 실제로 승인한 금액. 한도 계산의 기준이며 승인이 드러나기 전에는 없다 */
	@Column(name = "approved_amount")
	private Long approvedAmount;

	/**
	 * 돌려주기로 한 금액. 이 결제에 열린 모든 환불 금액의 합이며 성공한 것도 실패한 것도 다 들어 있다.
	 * 한도 판정이 읽는 유일한 값이고 줄지 않는다 — 미결인 몫을 풀어 주면 아직 돈이 안 돌아갔는데 새
	 * 환불이 끼어든다.
	 *
	 * <p>주문 취소 응답이 같은 자리에서 이번 건 하나의 금액을 가리키므로 그 값과 헷갈리면 안 된다.
	 */
	@Column(name = "refund_opened_amount", nullable = false)
	private long refundOpenedAmount;

	/**
	 * 실제로 돌아간 금액. 위 금액 중 결제사 취소로 완료된 환불 금액의 합이며 {@link #confirmRefundByPg}만
	 * 올린다.
	 */
	@Column(name = "refund_succeeded_amount", nullable = false)
	private long refundSucceededAmount;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false)
	private PaymentPg pg;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(nullable = false)
	private PaymentStatus status;

	/** 활성 슬롯. 살아 있으면 주문 식별자, 종결되면 NULL */
	@Column(name = "active_order_key")
	private Long activeOrderKey;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "close_code")
	private PaymentCloseCode closeCode;

	/** 장애 조사에서 읽는 값. 응답과 분기에 쓰지 않는다 */
	@Column(name = "close_detail", length = 1000)
	private String closeDetail;

	/** 구매자에게 보이는 거절 사유. 전이 메서드만 담거나 비운다 */
	@Column(name = "failure_reason", length = 510)
	private String failureReason;

	/** 마지막 승인 답이 이유를 밝히지 않은 거절이었나. 다시 확인한 번호·금액이 다를 때 실패로 끝내는 근거다 */
	@Column(name = "rejected_without_reason", nullable = false)
	private boolean rejectedWithoutReason;

	/** 승인 요청이 이 시도를 확인 중으로 바꾼 시각. 승인을 다시 보내는 시간을 재는 기준이라 다시 보내도 바꾸지 않는다 */
	@Column(name = "approval_requested_at")
	private LocalDateTime approvalRequestedAt;

	/** 마지막으로 대사가 이 건을 집은 시각. 확정했든 못 했든 남긴다 */
	@Column(name = "last_reconcile_at")
	private LocalDateTime lastReconcileAt;

	/** 마지막으로 운영자에게 알린 시각. 통지를 보낸 뒤에 찍는다 */
	@Column(name = "last_notify_at")
	private LocalDateTime lastNotifyAt;

	/**
	 * 대사가 이 건을 몇 번 집었나. 다시 집는 간격이 회차마다 벌어지므로 그 간격을 고르는 데 쓰며,
	 * 회수 횟수의 상한이 아니다.
	 */
	@Column(name = "reconcile_count", nullable = false)
	private int reconcileCount;

	private Payment(
		Long orderId,
		Long memberId,
		PaymentPg pg,
		String paymentNumber,
		String idempotencyKey,
		long amount
	) {
		this.orderId = orderId;
		this.memberId = memberId;
		this.pg = pg;
		this.paymentNumber = paymentNumber;
		this.idempotencyKey = idempotencyKey;
		this.amount = amount;
		this.refundOpenedAmount = 0;
		this.refundSucceededAmount = 0;
		this.reconcileCount = 0;
		changeStatus(PaymentStatus.READY);
	}

	/**
	 * 결제를 시작한다. 결제창을 띄우기 전에 행이 먼저 생기고 그 자리에서 활성 슬롯을 잡는다 —
	 * 승인 성공 시점에 잡으면 회원이 결제창에서 인증하는 사이 같은 주문에 다른 결제가 설 수 있다.
	 */
	public static Payment start(
		Long orderId,
		Long memberId,
		PaymentPg pg,
		String paymentNumber,
		String idempotencyKey,
		long amount
	) {
		return new Payment(orderId, memberId, pg, paymentNumber, idempotencyKey, amount);
	}

	/** 밖에서 받은 값이 결제 번호 형식인가. 우리가 만드는 결제 번호는 모두 이 형식이다 */
	public static boolean isPaymentNumberFormat(String value) {
		return value != null && PAYMENT_NUMBER_FORMAT.matcher(value).matches();
	}

	/**
	 * 같은 멱등키로 다시 온 요청이 이 결제를 만든 그 요청과 같은지 확인한다. 다르면 이 결제를 돌려주지
	 * 않고 거절한다 — 다른 주문을 결제하려던 요청에 앞 주문의 결제창 값이 나가면 회원이 그 창에서
	 * 인증해 엉뚱한 주문이 결제되고, 승인까지 성공하므로 어떤 실패 응답도 나가지 않는다.
	 */
	public void requireSameRequest(Long orderId, long amount) {
		if (!this.orderId.equals(orderId) || this.amount != amount) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_IDEMPOTENCY_KEY_CONFLICT);
		}
	}

	/** 드러난 승인의 결제 번호가 이 시도의 것인가 */
	public boolean isApprovalOf(PgApproval approval) {
		return paymentNumber.equals(approval.paymentNumber());
	}

	/** 이 시도가 그 주문의 것인가 */
	public boolean belongsTo(Long orderId) {
		return this.orderId.equals(orderId);
	}

	/**
	 * 응답과 조회에 싣는 상태. 결제할 수 없는 주문의 결제 대기는 중단으로 보인다 — 주문을 결제할 수 없게
	 * 만드는 길이 끝내지 못하고 남긴 행이라도 승인 요청은 받아 주지 않기 때문이다.
	 *
	 * @param orderUnpayable 이 시도의 주문을 결제할 수 없는가
	 */
	public VisibleState visibleState(boolean orderUnpayable) {
		return switch (status) {
			case READY -> new VisibleState(
				orderUnpayable ? VisibleState.Status.EXPIRED : VisibleState.Status.READY, null, null);
			case IN_PROGRESS, UNKNOWN -> new VisibleState(VisibleState.Status.PENDING, null, null);
			case SUCCEEDED -> new VisibleState(VisibleState.Status.SUCCEEDED, null, null);
			case FAILED -> new VisibleState(VisibleState.Status.FAILED, failureReason, null);
			case REJECTED -> new VisibleState(VisibleState.Status.REJECTED, null, refundOpenedAmount);
			case EXPIRED -> new VisibleState(VisibleState.Status.EXPIRED, null, null);
		};
	}

	/**
	 * 결제창 금액이 주문 금액과 다르면 승인을 보내지 않고 실패로 끝낸다.
	 *
	 * @return 끝냈으면 true, 두 금액이 같아 바꾸지 않았으면 false
	 */
	public boolean failBeforeCall(long windowAmount, long orderAmount) {
		requireStatusIn(PaymentStatus.READY);
		if (windowAmount == orderAmount) {
			return false;
		}
		close(PaymentCloseCode.WINDOW_AMOUNT_MISMATCH, null);
		return true;
	}

	/**
	 * 승인 호출 직전. 결제 키와 승인 요청 시각을 담는다. 부르기 전에 따로 커밋하므로 응답을 못 받아도 그
	 * 결제를 다시 확인할 결제 키가 우리 쪽에 남는다. 결제 대기에서만 오므로 시각은 한 번만 찍힌다.
	 */
	public void markInProgress(String pgPaymentKey, LocalDateTime approvalRequestedAt) {
		requireStatusIn(PaymentStatus.READY);
		this.pgPaymentKey = pgPaymentKey;
		this.approvalRequestedAt = approvalRequestedAt;
		changeStatus(PaymentStatus.IN_PROGRESS);
	}

	/**
	 * 승인 답으로 결과를 판단할 수 없다. 이미 결과 불명이어도 두 값을 이 답의 값으로 바꾸며, 문구가 없으면 담아 둔
	 * 거절 사유도 비운다.
	 *
	 * @param rejectedWithoutReason 결제사가 이유를 밝히지 않고 거절했나
	 * @param failureReason         거절 사유로 쓸 수 있는 문구. 없을 수 있다
	 * @return 바꿨으면 true, 확인 중이 아니라 바꾸지 않았으면 false
	 */
	public boolean markUnknown(boolean rejectedWithoutReason, String failureReason) {
		if (!status.isPending()) {
			return false;
		}
		this.rejectedWithoutReason = rejectedWithoutReason;
		this.failureReason = failureReason;
		changeStatus(PaymentStatus.UNKNOWN);
		return true;
	}

	/**
	 * 결제사가 그 답만으로 승인되지 않았다는 것이 분명한 거절을 줬다.
	 *
	 * @return 끝냈으면 true, 확인 중이 아니라 바꾸지 않았으면 false
	 */
	public boolean decline(String failureReason) {
		if (!status.isPending()) {
			return false;
		}
		this.failureReason = failureReason;
		close(PaymentCloseCode.PG_DECLINED, null);
		return true;
	}

	/**
	 * 다시 확인한 답이 실패를 정했다. 거절 사유는 답의 결제 번호로 정한다 — 다른 결제 번호면 승인 답에서
	 * 담아 둔 문구도 이 시도의 것이 아니라 비우고, 이 시도의 번호면 비어 있을 때만 답의 문구를 담는다.
	 * 결제 번호가 없는 답(그런 결제 없음)은 담아 둔 문구를 그대로 둔다.
	 *
	 * @return 끝냈으면 true, 확인 중이 아니라 바꾸지 않았으면 false
	 */
	public boolean failByLookup(PaymentCloseCode closeCode, PgLookupAnswer answer, String closeDetail) {
		requireCloseCodeFor(closeCode, PaymentStatus.FAILED);
		if (!status.isPending()) {
			return false;
		}
		if (answer.orderId() != null) {
			if (!paymentNumber.equals(answer.orderId())) {
				this.failureReason = null;
			} else if (this.failureReason == null) {
				this.failureReason = answer.failureMessage();
			}
		}
		close(closeCode, closeDetail);
		return true;
	}

	/**
	 * 이 시도로 보낸 결제 키의 승인이 다른 결제 번호의 것으로 드러났다. 이 시도의 결제 키는 보낸 값
	 * 그대로 두고, 드러난 값은 조사용으로 남긴다. 거절 사유는 이 시도의 것이 아니라 비운다.
	 *
	 * @return 끝냈으면 true, 확인 중이 아니라 바꾸지 않았으면 false
	 * @throws IllegalStateException 드러난 승인이 이 시도의 결제 번호의 것일 때. 부르는 쪽의 결함이다
	 */
	public boolean failByRevealedOther(PgApproval approval) {
		if (!status.isPending()) {
			return false;
		}
		if (isApprovalOf(approval)) {
			throw new IllegalStateException("드러난 승인이 이 시도의 것이다 paymentId=" + id);
		}
		this.failureReason = null;
		close(PaymentCloseCode.PAYMENT_KEY_MISMATCH,
			"revealedPaymentNumber=" + approval.paymentNumber() + " revealedPgPaymentKey=" + approval.pgPaymentKey());
		return true;
	}

	/**
	 * 이 결제 번호의 받아들일 수 있는 승인. 성공한 결제는 활성 슬롯을 계속 쥔다.
	 *
	 * @throws IllegalStateException 드러난 승인이 다른 결제 번호의 것일 때. 부르는 쪽의 결함이다
	 */
	public void succeed(PgApproval approval) {
		requireStatusIn(PaymentStatus.IN_PROGRESS, PaymentStatus.UNKNOWN);
		requireOwnApproval(approval);
		recordApproval(approval);
		changeStatus(PaymentStatus.SUCCEEDED);
	}

	/**
	 * 이 결제 번호의 받아들일 수 없는 승인. 드러난 승인 금액 전부를 돌려줄 환불을 이 전이와 함께 만든다 —
	 * 받아들이지 않음이 된 시도에는 언제나 그 환불이 있어야 하고, 환불을 여는 길이 여기 하나여야 두 번
	 * 열리지 않는다. 같은 승인이 다시 드러나 이미 끝난 시도면 아무것도 바꾸지 않는다.
	 *
	 * @return 바꿨으면 저장할 환불, 완료·받아들이지 않음이라 바꾸지 않았으면 비어 있다
	 * @throws IllegalStateException 드러난 승인이 다른 결제 번호의 것일 때. 부르는 쪽의 결함이다
	 */
	public Optional<Refund> reject(PaymentCloseCode closeCode, PgApproval approval) {
		requireCloseCodeFor(closeCode, PaymentStatus.REJECTED);
		if (status == PaymentStatus.SUCCEEDED || status == PaymentStatus.REJECTED) {
			return Optional.empty();
		}
		requireOwnApproval(approval);
		recordApproval(approval);
		// 앞선 실패의 상세를 남기면 새 종결 코드와 맞지 않는다. 드러난 승인 값은 recordApproval이 남겼다.
		close(closeCode, null);
		// 요청 멱등키에 사유 값을 담는다. 비워 두면 유일 검사에서 빠져 DB가 중복을 막지 못한다.
		RefundReason reason = RefundReason.ofRejection(closeCode);
		return Optional.of(
			addRefund(RefundRequester.SYSTEM, null, reason.name(), approval.approvedAmount(), reason));
	}

	/**
	 * 회원 요청으로 환불을 연다. 같은 요청 키의 사건이 이미 있으면 그것을 그대로 돌려주고 돌려주기로 한
	 * 금액을 다시 더하지 않는다. 없으면 한도를 판정해 새로 만들고 그 금액만큼 그 값을 더한다.
	 *
	 * <p>넘겨받은 사건이 이 결제의 것인지 먼저 대조한다 — 조회를 한 번 잘못 좁히면 남의 환불이 이번
	 * 요청의 결과로 돌아간다.
	 *
	 * <p>회원 번호는 취소 멱등 키를 같은 회원 안에서 하나로 묶는 범위라 환불에 함께 남긴다.
	 */
	public Refund openRefund(
		Optional<Refund> existing,
		Long memberId,
		long amount,
		RefundReason reason,
		String idempotencyKey
	) {
		if (existing.isPresent()) {
			Refund found = requireOwnRefund(existing.get());
			found.requireSameRequest(amount, reason);
			return found;
		}
		return addRefund(RefundRequester.MEMBER, memberId, idempotencyKey, amount, reason);
	}

	/**
	 * 결제사 취소로 환불을 완료한다. 결제사 취소로 완료하는 유일한 길이라, 완료와 돌려준 금액 반영이 따로 놀지
	 * 않고 환불 하나당 한 번만 반영된다.
	 *
	 * <p>이 결제의 환불이고, 근거가 지금 환불 행과 같으며, 항목마다 이 환불의 키·끝남·같은 금액·거래 키가 맞을
	 * 때만 완료한다. 완료한 뒤 돌려준 금액이 환불 금액 합을 넘게 되면 결제 행 금액은 올리지 않는다 — 결제사에서
	 * 돈이 나갔으므로 환불은 그래도 완료이고, 어긋난 기록은 결과 값으로 알린다.
	 *
	 * @param cancels        이 환불의 결제사 취소. 둘 이상이면 결제사에서 두 번 취소된 것이다
	 * @param basis          그 취소를 찾기 전에 집기가 돌려준 근거 값
	 * @param expectedStatus 그 흐름이 기대하는 환불 상태
	 */
	public RefundConfirmation confirmRefundByPg(
		Refund refund,
		List<PgRefundCancel> cancels,
		RefundBasis basis,
		RefundStatus expectedStatus
	) {
		if (!refund.getPaymentId().equals(this.id)) {
			return RefundConfirmation.notApplied(RefundConfirmation.Outcome.NOT_OWNED);
		}
		if (cancels == null || cancels.isEmpty() || !cancels.stream().allMatch(cancel -> isCancelOf(refund, cancel))) {
			return RefundConfirmation.notApplied(RefundConfirmation.Outcome.CANCELS_MISMATCH);
		}
		if (!refund.confirmPgCancel(cancels, basis, expectedStatus)) {
			return RefundConfirmation.notApplied(RefundConfirmation.Outcome.STALE);
		}
		boolean duplicateCancel = cancels.size() > 1;
		if (refundSucceededAmount + refund.getAmount() > refundOpenedAmount) {
			return RefundConfirmation.confirmed(false, duplicateCancel);
		}
		this.refundSucceededAmount += refund.getAmount();
		return RefundConfirmation.confirmed(true, duplicateCancel);
	}

	/**
	 * 승인을 한 번도 부르지 않은 채 끝난다. 자리를 내준 것도 주문이 만료된 것도 여기로 오며, 어느 쪽인지는
	 * 종결 코드가 말한다.
	 */
	public void expire(PaymentCloseCode closeCode) {
		requireCloseCodeFor(closeCode, PaymentStatus.EXPIRED);
		requireStatusIn(PaymentStatus.READY);
		close(closeCode, null);
	}

	/**
	 * 승인을 아직 부르지 않았으면 종결하고, 부른 뒤면 종결하지 않고 그 사실을 돌려준다. 종결하지 못하는
	 * 것은 오류가 아니라 부르는 쪽이 자기 흐름을 정할 갈림이라 던지지 않는다.
	 *
	 * <p>{@code SUCCEEDED}는 종착이지만 활성 슬롯을 쥐므로 종착 여부가 아니라 승인을 불렀는지로 가른다.
	 * 이미 종결된 결제는 이 답에 섞지 않고 {@link #expire}처럼 전이 불가로 던진다.
	 *
	 * @return 종결했으면 true, 승인을 부른 뒤라 종결하지 않았으면 false
	 */
	public boolean tryExpire(PaymentCloseCode closeCode) {
		requireCloseCodeFor(closeCode, PaymentStatus.EXPIRED);
		if (this.status != PaymentStatus.READY && this.status.holdsActiveSlot()) {
			return false;
		}
		expire(closeCode);
		return true;
	}

	/**
	 * 대사가 이 건을 집었다. 결제사를 부르기 전에 따로 커밋한다 — 결과 반영과 묶으면 호출이 깨졌을 때
	 * 회차가 함께 롤백되어 다시 집는 간격이 영영 첫 값에 머문다.
	 *
	 * <p>집을 때 본 회차가 그대로일 때만 오른다. 대상을 고른 조회와 이 갱신 사이에 다른 주기가 같은
	 * 건을 집어 갈 수 있고, 그 갱신이 이미 커밋됐으면 낙관 락이 새 버전을 읽어 충돌 없이 통과한다.
	 *
	 * @return 집었으면 true, 다른 주기가 이미 집었으면 false
	 */
	public boolean recordReconciled(int expectedReconcileCount, LocalDateTime pickedAt) {
		if (this.reconcileCount != expectedReconcileCount) {
			return false;
		}
		this.lastReconcileAt = pickedAt;
		this.reconcileCount++;
		return true;
	}

	/** 통지를 보낸 뒤에 남긴다. 먼저 남기면 전송이 실패했을 때 알린 것으로 남아 다시 알리지 않는다 */
	public void recordNotified(LocalDateTime notifiedAt) {
		this.lastNotifyAt = notifiedAt;
	}

	/**
	 * 드러난 승인의 값을 담는다. 결제 키는 클라이언트가 보낸 값이 아니라 결제사가 승인한 값으로 덮는다 —
	 * 받아들이지 않은 승인을 결제사에서 취소하려면 그 결제의 키가 있어야 한다.
	 */
	private void recordApproval(PgApproval approval) {
		this.pgPaymentKey = approval.pgPaymentKey();
		this.approvedAmount = approval.approvedAmount();
		this.pgTransactionId = approval.pgTransactionId();
		this.failureReason = null;
	}

	private void requireOwnApproval(PgApproval approval) {
		if (!isApprovalOf(approval)) {
			throw new IllegalStateException("드러난 승인이 다른 결제 번호의 것이다 paymentId=" + id);
		}
	}

	/**
	 * 환불 하나를 더한다. 한도 판정과 돌려주기로 한 금액 갱신이 한 자리에 있어야 둘이 갈리지 않는다.
	 *
	 * <p>돌려주기로 한 금액을 더하는 것이 곧 동시 요청 방어다. 결제 행이 실제로 바뀌어야 갱신 질의가 나가고
	 * 버전이 오르며, 각자 한도를 통과한 두 요청 중 진 쪽이 그 버전에서 충돌해 자기 환불까지 함께
	 * 롤백된다. 이 한 줄이 빠지면 겉보기에는 잘 돌다가 경합에서만 한도를 넘는다.
	 */
	private Refund addRefund(
		RefundRequester requester,
		Long memberId,
		String idempotencyKey,
		long amount,
		RefundReason reason
	) {
		if (amount > remainingRefundableAmount()) {
			throw new PaymentException(PaymentErrorCode.REFUND_LIMIT_EXCEEDED);
		}
		// 금액·요청 키·환불 키 형식·회원 번호는 환불의 생성 관문이 지킨다. 여기서 값을 조립해 만들면
		// 관문이 둘로 갈린다.
		Refund refund = Refund.open(
			this.id, memberId, generateRefundKey(), requester, idempotencyKey, amount, reason);
		this.refundOpenedAmount += amount;
		return refund;
	}

	/**
	 * 남은 한도. 모든 상태의 환불이 이미 돌려주기로 한 금액에 들어 있어 상태로 예외를 두지 않는다 — 결과를
	 * 모르는 것도 자동 처리가 멈춘 것도 아직 돈이 돌아가지 않았고, 그 몫을 풀어 주면 새 환불이 끼어든다.
	 *
	 * <p>주문 취소 응답이 "앞으로 더 취소할 수 있는 금액"으로 이 값을 그대로 싣는다. 한도를 재는 것과
	 * 응답이 말하는 것이 같은 계산이어야 한도는 통과하는데 응답이 0을 말하는 어긋남이 생기지 않는다.
	 */
	public long remainingRefundableAmount() {
		if (approvedAmount == null) {
			// 얼마를 돌려줘야 하는지가 정해지지 않았다.
			throw new PaymentException(PaymentErrorCode.REFUND_APPROVED_AMOUNT_MISSING);
		}
		return approvedAmount - refundOpenedAmount;
	}

	private static boolean isCancelOf(Refund refund, PgRefundCancel cancel) {
		return refund.getRefundKey().equals(cancel.refundKey())
			&& cancel.done()
			&& cancel.amount() == refund.getAmount()
			&& cancel.transactionKey() != null
			&& !cancel.transactionKey().isBlank();
	}

	private Refund requireOwnRefund(Refund refund) {
		if (!refund.getPaymentId().equals(this.id)) {
			throw new PaymentException(PaymentErrorCode.REFUND_NOT_OWNED_BY_PAYMENT);
		}
		return refund;
	}

	/** 환불 사건 키는 결제사를 부르기 전에 정해져야 하므로 환불을 만드는 이 자리에서 발급한다 */
	private static String generateRefundKey() {
		return REFUND_KEY_PREFIX + UUID.randomUUID().toString().replace("-", "");
	}

	private void close(PaymentCloseCode closeCode, String closeDetail) {
		this.closeCode = closeCode;
		this.closeDetail = closeDetail;
		changeStatus(closeCode.closedStatus());
	}

	/**
	 * 상태를 바꾸는 유일한 자리. 활성 슬롯은 상태가 정하므로 여기서 함께 맞춘다 — 슬롯만 바꾸는 길을
	 * 두면 상태와 어긋날 수 있다.
	 */
	private void changeStatus(PaymentStatus next) {
		this.status = next;
		this.activeOrderKey = next.holdsActiveSlot() ? this.orderId : null;
	}

	private void requireStatusIn(PaymentStatus... allowed) {
		if (Arrays.stream(allowed).noneMatch(candidate -> candidate == this.status)) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_STATUS_TRANSITION_NOT_ALLOWED);
		}
	}

	private static void requireCloseCodeFor(PaymentCloseCode closeCode, PaymentStatus expected) {
		if (closeCode.closedStatus() != expected) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_CLOSE_CODE_NOT_ALLOWED);
		}
	}
}
