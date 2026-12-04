package com.commerce.auth.presentation.http.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ReissueArrivalFilterTest {

	private static final Instant NOW = Instant.parse("2026-12-04T00:00:00.123Z");

	private final ReissueArrivalFilter filter = new ReissueArrivalFilter(Clock.fixed(NOW, ZoneOffset.UTC));

	@AfterEach
	void tearDown() {
		MDC.clear();
	}

	@DisplayName("재발급 요청이 닿은 때를 Clock으로 재 요청 속성에 두고, MDC를 건드리지 않고 다음 필터로 넘긴다")
	@Test
	void doFilter_putsArrivedAtAndPassesThrough() throws Exception {
		// given
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/reissue");
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();

		// when
		filter.doFilter(request, response, chain);

		// then
		assertThat(request.getAttribute(ReissueArrivalFilter.ARRIVED_AT)).isEqualTo(NOW);
		assertThat(chain.getRequest()).isSameAs(request);
		assertThat(response.getStatus()).isEqualTo(200);
		assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
	}
}
