package com.commerce.payment.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import com.commerce.payment.application.dto.ReviewRefundPageResult;
import com.commerce.payment.application.dto.ReviewRefundResult;
import com.commerce.payment.domain.RefundReviewCode;
import com.commerce.payment.domain.RefundReviewReason;
import com.commerce.payment.domain.repository.RefundRepository;
import com.commerce.payment.domain.repository.ReviewRefundRow;

@ExtendWith(MockitoExtension.class)
class GetReviewRefundsUseCaseTest {

	@Mock
	private RefundRepository refundRepository;

	@InjectMocks
	private GetReviewRefundsUseCase getReviewRefundsUseCase;

	@DisplayName("페이지 번호로 20개씩 나눈 쪽을 읽고 줄마다 이유를 까닭에서 정한다")
	@Test
	void get_whenPageExists_readsThatPageAndMapsReasonFromReviewCode() {
		given(refundRepository.countReviewRefunds()).willReturn(21L);
		LocalDateTime openedAt = LocalDateTime.of(2026, 12, 17, 9, 0);
		given(refundRepository.findReviewRefunds(PageRequest.of(1, 20))).willReturn(List.of(
			new ReviewRefundRow(21L, 5L, "PAY-000005", 10_000, openedAt, RefundReviewCode.PG_REFUND_REJECTED,
				"환불이 거절되었습니다.")));

		ReviewRefundPageResult result = getReviewRefundsUseCase.get(2);

		assertThat(result.totalCount()).isEqualTo(21);
		assertThat(result.totalPages()).isEqualTo(2);
		assertThat(result.refunds()).containsExactly(new ReviewRefundResult(21L, 5L, "PAY-000005", 10_000L,
			openedAt, RefundReviewReason.PG_REJECTED, "환불이 거절되었습니다."));
	}

	@DisplayName("페이지 수는 전체 수를 20으로 나눠 올린 값이다")
	@ParameterizedTest(name = "전체 {0}개면 {1}쪽")
	@CsvSource({"1, 1", "20, 1", "21, 2", "40, 2", "41, 3"})
	void get_countsPagesByTwenty(long totalCount, int totalPages) {
		given(refundRepository.countReviewRefunds()).willReturn(totalCount);
		given(refundRepository.findReviewRefunds(any(Pageable.class))).willReturn(List.of());

		assertThat(getReviewRefundsUseCase.get(1).totalPages()).isEqualTo(totalPages);
	}

	@DisplayName("환불이 없는 쪽이면 목록을 읽지 않고 빈 목록과 전체 수를 돌려준다")
	@Test
	void get_whenPageBeyondLast_returnsEmptyWithoutReading() {
		given(refundRepository.countReviewRefunds()).willReturn(21L);

		ReviewRefundPageResult result = getReviewRefundsUseCase.get(Long.MAX_VALUE);

		assertThat(result.totalCount()).isEqualTo(21);
		assertThat(result.totalPages()).isEqualTo(2);
		assertThat(result.refunds()).isEmpty();
		then(refundRepository).should(never()).findReviewRefunds(any());
	}

	@DisplayName("운영자 환불 대상이 없으면 페이지 수 0과 빈 목록이다")
	@Test
	void get_whenNoReviewRefund_returnsZeroPages() {
		given(refundRepository.countReviewRefunds()).willReturn(0L);

		ReviewRefundPageResult result = getReviewRefundsUseCase.get(1);

		assertThat(result.totalCount()).isZero();
		assertThat(result.totalPages()).isZero();
		assertThat(result.refunds()).isEmpty();
	}
}
