package com.commerce.auth.application.port.vo;

/** {@code sid}는 로그인 번호, {@code jti}는 토큰 번호다 */
public record RefreshTokenClaims(Long memberId, String sid, String jti) {
}
