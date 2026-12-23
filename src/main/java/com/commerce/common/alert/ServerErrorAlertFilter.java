package com.commerce.common.alert;

import java.io.IOException;

import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import com.commerce.common.log.LogContext;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

/** 서버 오류로 끝난 요청을 {@link ServerErrorAlert}에 넘긴다. 응답과 전파되는 예외는 바꾸지 않는다 */
@RequiredArgsConstructor
public class ServerErrorAlertFilter extends OncePerRequestFilter {

	private static final String SERVER_ERROR = ServerErrorAlertFilter.class.getName() + ".SERVER_ERROR";
	private static final String UNKNOWN_PATTERN = "알 수 없음";

	private final ServerErrorAlert serverErrorAlert;

	/** 예외 처리기가 서버 오류로 답한 예외를 요청에 남긴다 */
	public static void markServerError(HttpServletRequest request, Exception ex) {
		request.setAttribute(SERVER_ERROR, ex);
	}

	@Override
	protected void doFilterInternal(
		HttpServletRequest request,
		HttpServletResponse response,
		FilterChain filterChain
	) throws ServletException, IOException {
		Throwable propagated = null;
		try {
			filterChain.doFilter(request, response);
		} catch (Throwable ex) {
			propagated = ex;
			throw ex;
		} finally {
			// 예외 처리기가 답을 쓰지 못하면 같은 예외가 전파되기도 한다. 한 요청은 한 번만 센다.
			Throwable marked = (Throwable)request.getAttribute(SERVER_ERROR);
			Throwable serverError = marked != null ? marked : propagated;
			if (serverError != null) {
				serverErrorAlert.record(serverError, address(request), LogContext.getTraceId());
			}
		}
	}

	private static String address(HttpServletRequest request) {
		Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
		return request.getMethod() + " " + (pattern != null ? pattern : UNKNOWN_PATTERN);
	}
}
