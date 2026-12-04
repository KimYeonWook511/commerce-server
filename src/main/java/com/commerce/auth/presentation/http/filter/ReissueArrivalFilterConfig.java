package com.commerce.auth.presentation.http.filter;

import java.time.Clock;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
public class ReissueArrivalFilterConfig {

	@Bean
	public FilterRegistrationBean<ReissueArrivalFilter> reissueArrivalFilter(Clock clock) {
		FilterRegistrationBean<ReissueArrivalFilter> bean = new FilterRegistrationBean<>(new ReissueArrivalFilter(clock));
		bean.addUrlPatterns("/auth/reissue");
		bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
		return bean;
	}
}
