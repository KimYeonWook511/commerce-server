package com.commerce.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PgLookupAnswerTest {

	@DisplayName("승인된 답은 드러난 승인의 결제 번호와 금액을 답의 값으로 싣고 승인 뒤 취소됨을 함께 담는다")
	@Test
	void approved_carriesApprovalValues() {
		PgApproval approval = PgApproval.of("PAY-1", "tgen_1", 5_000, PgMethod.CARD, "tx-1");

		PgLookupAnswer answer = PgLookupAnswer.approved(approval, null, true);

		assertThat(answer.outcome()).isEqualTo(PgLookupOutcome.APPROVED);
		assertThat(answer.orderId()).isEqualTo("PAY-1");
		assertThat(answer.amount()).isEqualTo(5_000);
		assertThat(answer.approval()).isSameAs(approval);
		assertThat(answer.canceledAfterApproval()).isTrue();
	}

	@DisplayName("결제 번호가 없는 끝나지 않음·더는 승인될 수 없음 답은 만들지 않는다")
	@Test
	void notFinishedOrNotApprovable_withoutOrderId_throws() {
		assertThatThrownBy(() -> PgLookupAnswer.notFinished(null, 1_000, null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> PgLookupAnswer.notApprovable(" ", 1_000, null))
			.isInstanceOf(IllegalArgumentException.class);
	}
}
