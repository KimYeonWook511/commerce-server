package com.commerce.common.alert;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
public class ServerErrorAlertFilterConfig {

	/** 알림에 traceId를 싣도록 {@code TraceIdFilter} 안쪽에, 나머지 필터에서 난 예외도 잡도록 그 필터들 바깥에 둔다 */
	@Bean
	public FilterRegistrationBean<ServerErrorAlertFilter> serverErrorAlertFilter(ServerErrorAlert serverErrorAlert) {
		FilterRegistrationBean<ServerErrorAlertFilter> bean =
			new FilterRegistrationBean<>(new ServerErrorAlertFilter(serverErrorAlert));
		bean.addUrlPatterns("/*");
		bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 15);
		return bean;
	}
}
