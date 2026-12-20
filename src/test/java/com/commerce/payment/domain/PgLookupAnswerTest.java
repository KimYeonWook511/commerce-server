package com.commerce.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PgLookupAnswerTest {

	@DisplayName("승인된 답은 드러난 승인의 결제 번호와 금액을 답의 값으로 싣고 승인 뒤 취소됨을 함께 담는다")
	@Test
	void approved_carriesApprovalValues() {
		PgApproval approval = PgApproval.of("PAY-1", "tgen_1", 5_000L, PgMethod.CARD, "tx-1");

		PgLookupAnswer answer = PgLookupAnswer.approved(approval, null, true);

		assertThat(answer.outcome()).isEqualTo(PgLookupOutcome.APPROVED);
		assertThat(answer.orderId()).isEqualTo("PAY-1");
		assertThat(answer.amount()).isEqualTo(5_000);
		assertThat(answer.approval()).isSameAs(approval);
		assertThat(answer.canceledAfterApproval()).isTrue();
	}

	@DisplayName("승인 전 답은 끝나지 않음과 다른 갈래로 결제 번호와 금액을 싣는다")
	@Test
	void awaitingApproval_carriesOrderIdAndAmount() {
		PgLookupAnswer answer = PgLookupAnswer.awaitingApproval("PAY-1", 5_000L, null);

		assertThat(answer.outcome()).isEqualTo(PgLookupOutcome.AWAITING_APPROVAL);
		assertThat(answer.orderId()).isEqualTo("PAY-1");
		assertThat(answer.amount()).isEqualTo(5_000);
		assertThat(answer.approval()).isNull();
	}

	@DisplayName("결제 번호가 없는 승인 전·끝나지 않음·더는 승인될 수 없음 답은 만들지 않는다")
	@Test
	void foundButNotApproved_withoutOrderId_throws() {
		assertThatThrownBy(() -> PgLookupAnswer.awaitingApproval(null, 1_000L, null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> PgLookupAnswer.notFinished(null, 1_000L, null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> PgLookupAnswer.notApprovable(" ", 1_000L, null))
			.isInstanceOf(IllegalArgumentException.class);
	}
}
