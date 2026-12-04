package com.commerce.auth.application.port.vo;

import java.time.Duration;
import java.time.Instant;

/** {@code expiresAt}은 토큰에 실린 만료 시각이고, {@code validity}는 설정한 유효 시간이다 */
public record IssuedToken(String value, Instant expiresAt, Duration validity) {
}
