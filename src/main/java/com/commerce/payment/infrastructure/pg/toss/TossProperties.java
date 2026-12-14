package com.commerce.payment.infrastructure.pg.toss;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.NotBlank;

/**
 * 토스페이먼츠를 부르는 데 필요한 설정. 문자열로 찍어도 시크릿 키가 나오지 않는다. 시크릿 키가 비면 서버가 뜨지 않는다.
 *
 * @param secretKey 시크릿 키. 요청의 {@code Authorization} 헤더에만 쓴다
 * @param baseUrl   API 주소
 * @param timeout   제한 시간
 */
@Validated
@ConfigurationProperties("payment.pg.toss")
public record TossProperties(
	@NotBlank String secretKey,
	@DefaultValue("https://api.tosspayments.com") String baseUrl,
	@DefaultValue Timeout timeout
) {

	/**
	 * @param connect   연결 제한 시간. 회원 요청과 배치가 같다
	 * @param read            회원 요청의 읽기 제한 시간. 승인, 승인 요청 안의 다시 확인, 회원 취소의 환불 취소가 쓴다
	 * @param batchRead       결제 대사의 다시 확인과 승인이 쓰는 읽기 제한 시간
	 * @param refundBatchRead 환불 배치의 취소와 조회가 쓰는 읽기 제한 시간
	 */
	public record Timeout(
		@DefaultValue("3s") Duration connect,
		// 토스는 60초를 권하지만 결제사가 멈췄을 때 요청 스레드를 지키려고 10초로 둔다.
		// 답을 못 받은 승인은 결제 키로 다시 확인해 끝낸다.
		@DefaultValue("10s") Duration read,
		@DefaultValue("5s") Duration batchRead,
		// 환불 배치는 회원이 기다리지 않고 전용 스레드 풀에서 돈다. 짧게 끊으면 느린 토스의 답을 매번 놓쳐
		// 조회와 재전송만 늘다가 사람이 처리로 넘어간다.
		@DefaultValue("65s") Duration refundBatchRead
	) {
	}

	/** 회원 요청에서 토스를 한 번 부를 때 걸릴 수 있는 가장 긴 시간 */
	public Duration memberRequestMaxCallDuration() {
		return timeout.connect().plus(timeout.read());
	}

	@Override
	public String toString() {
		return "TossProperties[secretKey=***, baseUrl=" + baseUrl + ", timeout=" + timeout + "]";
	}
}
