package com.commerce.common.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.stream.Stream;

import org.apache.catalina.connector.ClientAbortException;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.commerce.common.alert.slack.SlackAlertSender;
import com.commerce.common.exception.CustomException;
import com.commerce.common.log.LogContext;
import com.commerce.common.log.filter.AccessLogFilterConfig;
import com.commerce.common.log.filter.TraceIdFilterConfig;
import com.commerce.payment.domain.exception.PaymentErrorCode;

import jakarta.servlet.Filter;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/** 실제 예외 처리기와 필터를 거친 요청이 어떤 응답으로 끝나고 무엇이 알림으로 가는지 본다. */
@WebMvcTest(controllers = ServerErrorAlertWebMvcTest.TestController.class)
@AutoConfigureMockMvc(addFilters = true)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
@Import({
	TraceIdFilterConfig.class,
	AccessLogFilterConfig.class,
	ServerErrorAlertFilterConfig.class,
	ServerErrorAlert.class,
	ServerErrorAlertWebMvcTest.TestController.class,
	ServerErrorAlertWebMvcTest.TestConfig.class
})
class ServerErrorAlertWebMvcTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ManualOpsAlertExecutor executor;

	@Autowired
	private FailingFilterState failingFilter;

	@MockitoSpyBean
	private Clock clock;

	@MockitoBean
	private SlackAlertSender sender;

	/** 컨텍스트를 함께 쓰는 앞 테스트의 묶음을 보내고 10분 넘게 비워, 다음 오류가 바로 알려지는 상태로 되돌린다 */
	@BeforeEach
	void closeWindow() {
		executor.advance(Duration.ofMinutes(30));
		clearInvocations(sender);
	}

	@DisplayName("처리되지 않은 예외로 끝난 요청은 지금과 같은 500으로 답하고, 주소 틀과 예외 종류와 그 요청의 traceId를 알린다")
	@Test
	void request_whenUnexpectedException_respondsSameAndAlerts() throws Exception {
		MvcResult result = perform500(get("/orders/77").param("failure", "unexpected"));

		String traceId = result.getResponse().getHeader(LogContext.TRACE_ID_HEADER);
		assertThat(traceId).isNotBlank();
		assertThat(alertedText()).contains(
			"부터 1건\n", "- 1건 GET /orders/{orderId} IllegalStateException\n", "마지막 traceId: " + traceId);
	}

	@DisplayName("필터에서 난 예외는 그대로 전파되고, 주소 틀을 알 수 없다는 표시와 traceId를 알린다")
	@Test
	void request_whenFilterThrows_propagatesAndAlerts() throws Exception {
		assertThatThrownBy(() -> mockMvc.perform(get("/test/filter-failure")))
			.isSameAs(failingFilter.failure);

		assertThat(alertedText()).contains(
			"부터 1건\n", "- 1건 GET 알 수 없음 IllegalStateException\n", "마지막 traceId: " + failingFilter.traceId);
	}

	@DisplayName("틀린 요청에는 지금처럼 500으로 답하고 알리지 않는다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("badRequests")
	void request_whenBadRequest_respondsSameWithoutAlert(String description, MockHttpServletRequestBuilder request)
		throws Exception {
		perform500(request);

		assertNothingAlerted();
	}

	static Stream<Arguments> badRequests() {
		return Stream.of(
			Arguments.of("없는 주소", get("/test/missing")),
			Arguments.of("지원하지 않는 method", post("/test/number").param("value", "1")),
			Arguments.of("지원하지 않는 본문 형식", post("/test/body").contentType(MediaType.TEXT_PLAIN).content("a")),
			Arguments.of("필수 파라미터 없음", get("/test/number")),
			Arguments.of("숫자 자리에 글자", get("/test/number").param("value", "abc")));
	}

	@DisplayName("응답을 쓰는 중에 회원이 연결을 끊은 요청은 알리지 않는다")
	@Test
	void request_whenClientDisconnectsWhileWriting_doesNotAlert(CapturedOutput output) throws Exception {
		mockMvc.perform(get("/test/disconnected"));

		assertThat(output).contains("처리되지 않은 예외 발생", "Broken pipe");
		assertNothingAlerted();
	}

	@DisplayName("결제사 서킷이 막은 승인처럼 503으로 끝난 요청은 알리지 않는다")
	@Test
	void request_whenServiceUnavailable_doesNotAlert() throws Exception {
		mockMvc.perform(get("/orders/77").param("failure", "unavailable"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE.getCode()));

		assertNothingAlerted();
	}

	@DisplayName("예외 메시지와 원인의 이메일, 경로 변수의 값, query string은 알림에 나오지 않는다")
	@Test
	void request_whenValuesAreSensitive_alertsWithoutThem() throws Exception {
		perform500(get("/orders/77?memo=secret").param("failure", "duplicate"));

		assertThat(alertedText().lines().skip(2).findFirst())
			.hasValue("- 1건 GET /orders/{orderId} DataIntegrityViolationException(SQLException)");
		assertThat(alertedText().lines().filter(line -> !line.startsWith("마지막 traceId") && !line.contains("부터")))
			.noneMatch(line -> line.contains("a@b.com") || line.contains("77") || line.contains("secret"));
	}

	@DisplayName("알림을 세다 예외가 나도 응답은 지금과 같고 그 예외는 WARN 로그로 남는다")
	@Test
	void request_whenCountingFails_respondsSameAndLogsWarn(CapturedOutput output) throws Exception {
		willThrow(new IllegalStateException("시계 고장")).given(clock).instant();

		perform500(get("/orders/77").param("failure", "unexpected"));

		assertThat(output.getAll().lines().filter(line -> line.contains("서버 오류 알림 집계 실패")))
			.singleElement().asString().contains("WARN");
	}

	private MvcResult perform500(MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request)
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()))
			.andReturn();
	}

	private String alertedText() {
		executor.runPending();
		ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
		then(sender).should().send(eq(OpsAlertKind.SERVER_ERROR), text.capture());
		return text.getValue();
	}

	private void assertNothingAlerted() {
		executor.advance(Duration.ofMinutes(20));
		then(sender).should(never()).send(any(), any());
	}

	@RestController
	static class TestController {

		@GetMapping("/orders/{orderId}")
		void fail(@PathVariable long orderId, @RequestParam String failure) {
			String duplicate = "Duplicate entry 'a@b.com' for key";
			throw switch (failure) {
				case "duplicate" -> new DataIntegrityViolationException(duplicate, new SQLException(duplicate));
				case "unavailable" -> new CustomException(PaymentErrorCode.PAYMENT_PG_UNAVAILABLE);
				default -> new IllegalStateException("예상 못한 예외");
			};
		}

		@GetMapping("/test/number")
		long number(@RequestParam long value) {
			return value;
		}

		@PostMapping(value = "/test/body", consumes = MediaType.APPLICATION_JSON_VALUE)
		void body(@RequestBody Map<String, String> body) {
		}

		@GetMapping("/test/disconnected")
		Map<String, String> disconnected() {
			return Map.of("name", "value");
		}
	}

	static class FailingFilterState {

		private final IllegalStateException failure = new IllegalStateException("필터 고장");
		private String traceId;
	}

	@TestConfiguration
	static class TestConfig {

		@Bean
		ManualOpsAlertExecutor opsAlertExecutor() {
			return new ManualOpsAlertExecutor(LocalDateTime.parse("2026-12-23T10:00:00"));
		}

		@Bean
		Clock clock(ManualOpsAlertExecutor executor) {
			return executor.clock();
		}

		@Bean
		FailingFilterState failingFilterState() {
			return new FailingFilterState();
		}

		@Bean
		FilterRegistrationBean<Filter> failingFilter(FailingFilterState state) {
			FilterRegistrationBean<Filter> bean = new FilterRegistrationBean<>((request, response, chain) -> {
				state.traceId = LogContext.getTraceId();
				throw state.failure;
			});
			bean.addUrlPatterns("/test/filter-failure");
			return bean;
		}

		@Bean
		FilterRegistrationBean<Filter> disconnectedClientFilter() {
			FilterRegistrationBean<Filter> bean = new FilterRegistrationBean<>((request, response, chain) ->
				chain.doFilter(request, new DisconnectedResponse((HttpServletResponse)response)));
			bean.addUrlPatterns("/test/disconnected");
			return bean;
		}
	}

	/** 회원이 연결을 끊은 뒤 톰캣이 응답 쓰기에서 던지는 예외를 낸다 */
	private static final class DisconnectedResponse extends HttpServletResponseWrapper {

		private DisconnectedResponse(HttpServletResponse response) {
			super(response);
		}

		@Override
		public ServletOutputStream getOutputStream() {
			return new ServletOutputStream() {
				@Override
				public void write(int b) throws IOException {
					throw new ClientAbortException(new IOException("Broken pipe"));
				}

				@Override
				public void flush() throws IOException {
					throw new ClientAbortException(new IOException("Broken pipe"));
				}

				@Override
				public boolean isReady() {
					return true;
				}

				@Override
				public void setWriteListener(WriteListener listener) {
				}
			};
		}
	}
}
