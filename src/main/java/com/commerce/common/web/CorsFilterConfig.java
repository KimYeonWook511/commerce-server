package com.commerce.common.web;

import java.util.List;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

/**
 * 인증 필터보다 앞에 두어 preflight가 인증에 막히지 않고 401 응답에도 CORS 헤더가 실린다.
 * 목록 밖 Origin을 단 요청은 컨트롤러에 닿기 전에 403으로 끝나므로, 다른 origin의 페이지가 쿠키를 실어 보낸 재발급·로그아웃은 로그인을 바꾸지 않는다.
 */
@Configuration
@EnableConfigurationProperties(CorsProperties.class)
public class CorsFilterConfig {

	@Bean
	public FilterRegistrationBean<CorsFilter> corsFilter(CorsProperties properties) {
		CorsConfiguration configuration = new CorsConfiguration();
		configuration.setAllowedOrigins(properties.allowedOrigins());
		configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE"));
		configuration.addAllowedHeader(CorsConfiguration.ALL);
		configuration.setAllowCredentials(true);
		// origin에 *가 있으면 요청 때가 아니라 서버가 뜰 때 실패하게 한다.
		configuration.validateAllowCredentials();

		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/**", configuration);

		FilterRegistrationBean<CorsFilter> bean = new FilterRegistrationBean<>(new CorsFilter(source));
		bean.addUrlPatterns("/*");
		bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 25);
		return bean;
	}
}
