package com.commerce.payment.application.usecase;

import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import com.commerce.payment.application.dto.ReviewRefundPageResult;
import com.commerce.payment.application.dto.ReviewRefundResult;
import com.commerce.payment.domain.repository.RefundRepository;

import lombok.RequiredArgsConstructor;

/** 운영자가 운영자 환불 대상을 환불이 열린 순서로 나눠 본다. 결제사를 부르지 않는다. */
@Component
@RequiredArgsConstructor
public class GetReviewRefundsUseCase {

	static final int PAGE_SIZE = 20;

	private final RefundRepository refundRepository;

	/** @param page 1부터 센 페이지 번호. 대상이 없는 쪽이면 빈 목록이다 */
	public ReviewRefundPageResult get(long page) {
		long totalCount = refundRepository.countReviewRefunds();
		int totalPages = (int)((totalCount + PAGE_SIZE - 1) / PAGE_SIZE);
		if (page > totalPages) {
			return new ReviewRefundPageResult(totalCount, totalPages, List.of());
		}
		List<ReviewRefundResult> refunds = refundRepository.findReviewRefunds(PageRequest.of((int)page - 1, PAGE_SIZE))
			.stream()
			.map(ReviewRefundResult::from)
			.toList();
		return new ReviewRefundPageResult(totalCount, totalPages, refunds);
	}
}
