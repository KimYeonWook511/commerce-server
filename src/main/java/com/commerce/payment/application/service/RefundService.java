package com.commerce.payment.application.service;

import java.time.LocalDateTime;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.commerce.payment.domain.Refund;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;
import com.commerce.payment.domain.repository.RefundRepository;

import lombok.RequiredArgsConstructor;

/**
 * 접수된 환불 하나를 고치는 트랜잭션 단위작업. 환불만 로드해 결제 버전을 올리지 않는다.
 */
@Service
@RequiredArgsConstructor
public class RefundService {

	private final RefundRepository refundRepository;

	/** 통지를 보낸 뒤에 남긴다. 먼저 남기면 전송이 실패했을 때 알린 것으로 남아 다시 알리지 않는다 */
	@Transactional
	public void recordNotified(Long id, LocalDateTime notifiedAt) {
		Refund refund = load(id);
		refund.recordNotified(notifiedAt);
		refundRepository.saveChecked(refund);
	}

	/**
	 * 단위작업은 내부 식별자로 다시 로드한다. 밖에서 온 값으로 한 건을 집는 조회는 소유 확인이 새지
	 * 않았는지 대조하는 기준이라 그 개수를 늘리지 않는다.
	 */
	private Refund load(Long id) {
		return refundRepository.findById(id)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
	}
}
