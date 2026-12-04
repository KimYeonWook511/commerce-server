package com.commerce.auth.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 같은 이메일의 가입이 동시에 오면 먼저 찾기를 함께 지나 저장에서 부딪힌다. 실제 MySQL의 유일 제약이 하나만 남기고,
 * 진 가입도 이미 가입된 이메일로 답하는지 본다. 어느 요청이 이기는지는 보지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({PersistenceCleanupTestSupport.class, MemberPersistenceTestSupport.class})
class AuthSignUpConcurrencyTest {

	private static final int REQUESTS = 10;
	private static final List<String> SAME_EMAILS = List.of(
		"race@example.com", "RACE@example.com", "Race@Example.Com", "race@EXAMPLE.COM", "rAcE@example.com");

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(memberPersistence);
	}

	@DisplayName("대소문자가 섞인 같은 이메일의 가입 10건을 동시에 보내면 하나만 가입되고 나머지는 모두 EMAIL_ALREADY_REGISTERED다")
	@Test
	void signUp_whenSameEmailConcurrently_onlyOneJoins() throws Exception {
		// given
		ExecutorService executor = Executors.newFixedThreadPool(REQUESTS);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(REQUESTS);
		List<MvcResult> results = new CopyOnWriteArrayList<>();
		List<Throwable> errors = new CopyOnWriteArrayList<>();

		// when
		for (int i = 0; i < REQUESTS; i++) {
			String email = SAME_EMAILS.get(i % SAME_EMAILS.size());
			executor.submit(() -> {
				try {
					start.await();
					results.add(mockMvc.perform(post("/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(
							Map.of("email", email, "password", "password123", "username", "racer"))))
						.andReturn());
				} catch (Throwable e) {
					errors.add(e);
				} finally {
					done.countDown();
				}
			});
		}
		start.countDown();
		boolean finished = done.await(60, TimeUnit.SECONDS);
		executor.shutdown();

		// then
		assertThat(finished).isTrue();
		assertThat(errors).isEmpty();
		assertThat(results).hasSize(REQUESTS);
		assertThat(results).filteredOn(result -> result.getResponse().getStatus() == 201).hasSize(1);
		assertThat(results).filteredOn(result -> result.getResponse().getStatus() != 201)
			.hasSize(REQUESTS - 1)
			.allSatisfy(result -> {
				assertThat(result.getResponse().getStatus()).isEqualTo(409);
				assertThat(objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
					.get("code").asText()).isEqualTo("EMAIL_ALREADY_REGISTERED");
			});
		assertThat(memberPersistence.count()).isEqualTo(1L);
	}
}
