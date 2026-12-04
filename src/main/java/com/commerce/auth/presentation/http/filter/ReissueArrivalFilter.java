package com.commerce.auth.presentation.http.filter;

import java.io.IOException;
import java.time.Clock;

import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

/**
 * 재발급 요청이 서버에 닿은 때를 요청 속성에 둔다. 바뀐 지 10초가 지났는지를 이 시각으로 재므로 다른 필터보다 앞에서 잰다.
 * MDC를 만지는 필터보다 앞이라 MDC와 로그를 건드리지 않고, 요청을 거부하지 않는다.
 */
@RequiredArgsConstructor
public class ReissueArrivalFilter extends OncePerRequestFilter {

	public static final String ARRIVED_AT = "reissueArrivedAt";

	private final Clock clock;

	@Override
	protected void doFilterInternal(
		HttpServletRequest request,
		HttpServletResponse response,
		FilterChain filterChain
	) throws ServletException, IOException {
		request.setAttribute(ARRIVED_AT, clock.instant());
		filterChain.doFilter(request, response);
	}
}
