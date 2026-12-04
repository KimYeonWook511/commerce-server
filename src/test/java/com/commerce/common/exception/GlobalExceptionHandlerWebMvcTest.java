package com.commerce.common.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

@WebMvcTest(controllers = GlobalExceptionHandlerWebMvcTest.FailingController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@Import(GlobalExceptionHandlerWebMvcTest.FailingController.class)
class GlobalExceptionHandlerWebMvcTest {

	@Autowired
	private MockMvc mockMvc;

	private ListAppender<ILoggingEvent> listAppender;
	private Logger logger;

	@BeforeEach
	void setUp() {
		logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
		listAppender = new ListAppender<>();
		listAppender.start();
		logger.addAppender(listAppender);
	}

	@AfterEach
	void tearDown() {
		logger.detachAppender(listAppender);
	}

	@DisplayName("어느 컨트롤러의 서버 오류든 같은 INTERNAL_ERROR로 답하고, 원인은 로그의 enum 상수 이름으로 갈린다")
	@ParameterizedTest(name = "{0} -> {1}")
	@CsvSource({
		"integrity, DATA_INTEGRITY_VIOLATION",
		"data-access, DATA_ACCESS_ERROR",
		"lock, LOCK_ACQUISITION_FAILED",
		"unexpected, INTERNAL_ERROR"
	})
	void serverError_respondsInternalErrorAndLogsEnumName(String failure, String expectedCause) throws Exception {
		mockMvc.perform(get("/test/fail/" + failure))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));

		assertThat(listAppender.list).hasSize(1);
		ILoggingEvent event = listAppender.list.get(0);
		assertThat(event.getLevel()).isEqualTo(Level.ERROR);
		assertThat(event.getFormattedMessage()).contains("cause=" + expectedCause);
	}

	@RestController
	public static class FailingController {

		@GetMapping("/test/fail/{failure}")
		public void fail(@PathVariable String failure) {
			throw switch (failure) {
				case "integrity" -> new DataIntegrityViolationException("유일 제약 위반");
				case "data-access" -> new DataAccessException("DAO 오류") {};
				case "lock" -> new CannotAcquireLockException("락 대기 시간 초과");
				default -> new IllegalStateException("예상 못한 예외");
			};
		}
	}
}
