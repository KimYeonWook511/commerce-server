package com.commerce.common.web;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.NotEmpty;

/**
 * @param allowedOrigins 쿠키와 {@code Authorization} 헤더를 실은 요청을 허용할 웹 origin. {@code *}나 패턴을 쓰지 않는다
 */
@Validated
@ConfigurationProperties("cors")
public record CorsProperties(
	@NotEmpty List<String> allowedOrigins
) {
}
