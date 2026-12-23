package com.commerce.common.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.commerce.common.alert.slack.FakeSlackChannels;
import com.commerce.common.alert.slack.FakeSlackWebhook;
import com.commerce.common.log.LogContext;

/**
 * 커넥션 풀의 연결을 모두 붙잡아 DB 연결을 얻지 못하는 서버에서 실제 요청이 알림까지 이어지는지 본다. Redis와 Kafka도
 * 떠 있지 않다.
 */
@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:h2:mem:server-error-alert",
	"spring.datasource.hikari.maximum-pool-size=" + ServerErrorAlertDatabaseDownTest.POOL_SIZE,
	"spring.datasource.hikari.connection-timeout=1000"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext
class ServerErrorAlertDatabaseDownTest {

	static final int POOL_SIZE = 2;

	private static final FakeSlackWebhook WEBHOOK = startWebhook();

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private DataSource dataSource;

	private final List<Connection> held = new ArrayList<>();

	@DynamicPropertySource
	static void registerWebhook(DynamicPropertyRegistry registry) {
		registry.add("ops-alert.slack.webhooks.server-error", WEBHOOK::url);
	}

	@AfterEach
	void releaseConnections() throws SQLException {
		for (Connection connection : held) {
			connection.close();
		}
	}

	@AfterAll
	static void stopWebhook() {
		WEBHOOK.close();
	}

	@DisplayName("DB 연결을 얻지 못해 500으로 끝난 요청도 서버 오류 알림이 나간다")
	@Test
	void request_whenDatabaseUnavailable_sendsAlert() throws Exception {
		holdAllConnections();

		String traceId = mockMvc.perform(get("/products"))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andReturn().getResponse().getHeader(LogContext.TRACE_ID_HEADER);

		await().untilAsserted(() -> assertThat(WEBHOOK.received()).singleElement()
			.extracting(FakeSlackChannels::textOf).asString()
			.contains("- 1건 GET /products ", "SQLTransientConnectionException", "마지막 traceId: " + traceId));
	}

	/** 정기 작업이 쓰고 있던 연결은 돌려줄 때까지 다시 시도해 얻는다 */
	private void holdAllConnections() {
		await().ignoreExceptionsInstanceOf(SQLException.class).until(() -> {
			held.add(dataSource.getConnection());
			return held.size() == POOL_SIZE;
		});
	}

	private static FakeSlackWebhook startWebhook() {
		try {
			return new FakeSlackWebhook();
		} catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
