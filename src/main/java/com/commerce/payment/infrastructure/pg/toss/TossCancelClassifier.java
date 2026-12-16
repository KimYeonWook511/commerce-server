package com.commerce.payment.infrastructure.pg.toss;

import static com.commerce.payment.infrastructure.pg.toss.TossCallRecords.text;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.commerce.payment.application.port.dto.PgCallRecord;
import com.commerce.payment.application.port.dto.PgCancelResult;
import com.commerce.payment.application.port.dto.PgRefundLookupResult;
import com.commerce.payment.domain.PgCancelAnswer;
import com.commerce.payment.domain.PgRefundCancel;
import com.commerce.payment.domain.PgRefundLookup;
import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.RefundPendingAnswer;
import com.commerce.payment.domain.RefundReviewCode;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 토스의 환불 취소 답과 결제 조회 답을 뜻으로 옮기고, 취소 내역에서 이 환불의 결제사 취소를 가른다.
 *
 * <p>취소 답은 위에서부터 처음 맞는 규칙으로 정한다. 토스는 오류 답도 그 멱등 키의 답으로 남겨 같은 키로는 같은
 * 오류만 돌려주므로, 문서에 있는 코드로 처리하지 않았다고 답한 것만 새 키로 보낼 수 있는 {@code REJECTED}로 둔다.
 * 문서에 없는 코드와 코드가 없는 답은 처리했는지 알 수 없어 같은 키로 보낼 {@code NO_ANSWER}다.
 *
 * <p>이 환불의 결제사 취소는 취소 사유가 {@code [<환불 키>-}로 시작하고 {@code DONE}이며 금액이 환불 금액과 같은
 * 항목이다. 환불 키는 모두 길이가 같아 한 환불의 표시가 다른 환불의 표시와 섞이지 않는다. 서버가 보내지 않은
 * 취소는 {@link Refund#isSentByServer}로 가린다.
 */
class TossCancelClassifier {

	private static final String DONE = "DONE";

	private static final String IDEMPOTENT_REQUEST_PROCESSING = "IDEMPOTENT_REQUEST_PROCESSING";

	/** 기다리거나 다시 보내도 결제사로 취소되지 않는다는 코드와 그 까닭. 늘릴 때는 토스 문서의 문구를 함께 적는다 */
	private static final Map<String, RefundReviewCode> NOT_CANCELABLE_CODES = Map.of(
		// 환불 가능한 기간이 초과했습니다
		"EXCEED_MAX_REFUND_DUE", RefundReviewCode.CANCEL_DEADLINE_EXPIRED,
		// 에스크로 주문, 현금 카드 결제 등의 사유로 부분 환불이 불가합니다
		"NOT_ALLOWED_PARTIAL_REFUND", RefundReviewCode.CANCEL_NOT_ALLOWED,
		// 환불 가능한 상점이 아닙니다
		"NOT_SUPPORTED_REFUND", RefundReviewCode.CANCEL_NOT_ALLOWED,
		// 환불이 거절됐습니다. 결제사에 문의 부탁드립니다
		"REFUND_REJECTED", RefundReviewCode.PG_REFUND_REJECTED
	);

	/**
	 * 이미 취소됐다거나 남은 금액이 모자란다는 코드. 이 환불의 취소로 그렇게 됐을 수도 있어 조회로 가린다.
	 * {@code NOT_CANCELABLE_PAYMENT}는 문구만으로 다른 경로의 전액 취소와 갈리지 않아 여기 둔다
	 */
	private static final Set<String> CLAIMED_CANCELED_CODES = Set.of(
		"ALREADY_CANCELED_PAYMENT", "ALREADY_REFUND_PAYMENT", "NOT_CANCELABLE_AMOUNT",
		"NOT_MATCHES_REFUNDABLE_AMOUNT", "NOT_CANCELABLE_PAYMENT"
	);

	/** 시크릿 키 인증 실패. 상점 전체에 걸려 한 건이 실패면 나머지도 그렇다 */
	private static final Set<String> AUTH_FAILURE_CODES = Set.of("UNAUTHORIZED_KEY", "INVALID_API_KEY");

	private final TossCallRecords records;

	TossCancelClassifier(TossCallRecords records) {
		this.records = records;
	}

	PgCancelResult cancel(TossExchange exchange, String refundKey, long refundAmount) {
		if (!exchange.responded()) {
			return new PgCancelResult(PgCancelAnswer.undetermined(RefundPendingAnswer.NO_ANSWER), null, null, false,
				true, TossCallRecords.notResponded(exchange));
		}

		JsonNode body = records.readObject(exchange.body());
		PgCallRecord callRecord = records.responded(exchange, body);
		boolean gatewayFault = exchange.gatewayFault();

		if (exchange.successful()) {
			PgCancelAnswer answer = body == null
				? PgCancelAnswer.undetermined(RefundPendingAnswer.NO_ANSWER)
				: answerOf(Cancels.of(body, refundKey, refundAmount));
			return new PgCancelResult(answer, null, null, false, gatewayFault, callRecord);
		}

		String code = body == null ? null : text(body, "code");
		String message = body == null ? null : text(body, "message");
		return new PgCancelResult(errorAnswer(code), code, message, isAuthFailure(code), gatewayFault, callRecord);
	}

	PgRefundLookupResult findRefundCancel(TossExchange exchange, String refundKey, long refundAmount) {
		if (!exchange.responded()) {
			return new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, true);
		}

		JsonNode body = records.readObject(exchange.body());
		boolean gatewayFault = exchange.gatewayFault();
		if (!exchange.successful()) {
			String code = body == null ? null : text(body, "code");
			return new PgRefundLookupResult(PgRefundLookup.unanswered(), code, isAuthFailure(code), gatewayFault);
		}
		if (body == null) {
			return new PgRefundLookupResult(PgRefundLookup.unanswered(), null, false, gatewayFault);
		}
		return new PgRefundLookupResult(lookupOf(Cancels.of(body, refundKey, refundAmount), balance(body)), null,
			false, gatewayFault);
	}

	static boolean isDocumented(String code) {
		return TossDocumentedErrorCodes.ALL.contains(code);
	}

	private static PgCancelAnswer answerOf(Cancels cancels) {
		if (!cancels.matched().isEmpty()) {
			return PgCancelAnswer.succeeded(cancels.matched());
		}
		if (cancels.markedDoneWithOtherAmount()) {
			return PgCancelAnswer.amountMismatch();
		}
		return PgCancelAnswer.undetermined(RefundPendingAnswer.ANSWER_MISMATCH);
	}

	private static PgCancelAnswer errorAnswer(String code) {
		if (code == null) {
			return PgCancelAnswer.undetermined(RefundPendingAnswer.NO_ANSWER);
		}
		if (IDEMPOTENT_REQUEST_PROCESSING.equals(code)) {
			return PgCancelAnswer.undetermined(RefundPendingAnswer.IN_FLIGHT);
		}
		RefundReviewCode notCancelable = NOT_CANCELABLE_CODES.get(code);
		if (notCancelable != null) {
			return PgCancelAnswer.notCancelable(notCancelable);
		}
		if (CLAIMED_CANCELED_CODES.contains(code)) {
			return PgCancelAnswer.undetermined(RefundPendingAnswer.CLAIMED_CANCELED);
		}
		if (!isDocumented(code)) {
			return PgCancelAnswer.undetermined(RefundPendingAnswer.NO_ANSWER);
		}
		return PgCancelAnswer.undetermined(RefundPendingAnswer.REJECTED);
	}

	/**
	 * 이 환불의 취소가 없다는 답은 잔액과 함께여야 쓸 수 있다. 잔액을 읽지 못하면 아무것도 정하지 않는 답으로 둔다.
	 */
	private static PgRefundLookup lookupOf(Cancels cancels, Long balance) {
		if (!cancels.matched().isEmpty()) {
			return PgRefundLookup.found(cancels.matched(), balance).withForeignCancelExists(cancels.foreign());
		}
		if (cancels.markedDoneWithOtherAmount()) {
			return PgRefundLookup.amountMismatch(balance).withForeignCancelExists(cancels.foreign());
		}
		if (cancels.markedNotDone()) {
			return PgRefundLookup.notDone(balance).withForeignCancelExists(cancels.foreign());
		}
		return balance == null
			? PgRefundLookup.unanswered()
			: PgRefundLookup.none(balance).withForeignCancelExists(cancels.foreign());
	}

	private static boolean isAuthFailure(String code) {
		return code != null && AUTH_FAILURE_CODES.contains(code);
	}

	private static Long balance(JsonNode body) {
		return longValue(body.get("balanceAmount"));
	}

	private static Long longValue(JsonNode value) {
		return value != null && value.isIntegralNumber() && value.canConvertToLong() ? value.longValue() : null;
	}

	/**
	 * 취소 내역에서 이 환불의 표시가 붙은 항목을 가른 것.
	 *
	 * @param matched                   이 환불의 결제사 취소
	 * @param markedDoneWithOtherAmount 표시가 붙은 {@code DONE} 항목 중 금액이 다른 것이 있다
	 * @param markedNotDone             표시가 붙은 항목 중 {@code DONE}이 아닌 것이 있다
	 * @param foreign                   서버가 보내지 않은 항목이 상태와 관계없이 있다
	 */
	private record Cancels(
		List<PgRefundCancel> matched,
		boolean markedDoneWithOtherAmount,
		boolean markedNotDone,
		boolean foreign
	) {

		static Cancels of(JsonNode body, String refundKey, long refundAmount) {
			String marker = "[" + refundKey + "-";
			List<PgRefundCancel> matched = new ArrayList<>();
			boolean otherAmount = false;
			boolean notDone = false;
			boolean foreign = false;
			JsonNode cancels = body.get("cancels");
			if (cancels == null || !cancels.isArray()) {
				return new Cancels(matched, false, false, false);
			}
			for (JsonNode cancel : cancels) {
				String reason = cancel.isObject() ? text(cancel, "cancelReason") : null;
				if (!Refund.isSentByServer(reason)) {
					foreign = true;
				}
				if (reason == null || !reason.startsWith(marker)) {
					continue;
				}
				if (!DONE.equals(text(cancel, "cancelStatus"))) {
					notDone = true;
					continue;
				}
				Long amount = longValue(cancel.get("cancelAmount"));
				if (amount == null || amount != refundAmount) {
					otherAmount = true;
					continue;
				}
				matched.add(new PgRefundCancel(refundKey, true, amount, text(cancel, "transactionKey"),
					canceledAt(text(cancel, "canceledAt"))));
			}
			return new Cancels(matched, otherAmount, notDone, foreign);
		}

		private static OffsetDateTime canceledAt(String value) {
			if (value == null) {
				return null;
			}
			try {
				return OffsetDateTime.parse(value);
			} catch (DateTimeParseException ex) {
				return null;
			}
		}
	}
}
