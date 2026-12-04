package com.commerce.auth.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.http.Cookie;

/**
 * 같은 로그인의 재발급·로그아웃이 겹칠 때 실제 Redis의 판정이 하나로 정해지는지 본다. 어느 요청이 이기는지는 보지 않고,
 * 모든 응답을 받은 뒤의 결과만 확인한다. 10초 판정은 {@link Clock} 빈을 옮겨 정하고 판정 자체는 실제 Lua가 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Tag("concurrency")
@Import({PersistenceCleanupTestSupport.class, MemberPersistenceTestSupport.class})
class AuthReissueConcurrencyTest {

	private static final String PASSWORD = "password123";
	private static final int ROUNDS = 5;

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private Clock clock;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Value("${spring.data.redis.timeout}")
	private Duration redisCommandTimeout;

	private final AtomicReference<Instant> now = new AtomicReference<>();

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void setUp() {
		now.set(Instant.now().truncatedTo(ChronoUnit.MILLIS));
		willAnswer(invocation -> now.get()).given(clock).instant();
		willAnswer(invocation -> now.get().toEpochMilli()).given(clock).millis();
		given(clock.getZone()).willReturn(ZoneId.systemDefault());
	}

	@AfterEach
	void tearDown() {
		persistenceCleanup.deleteAllInBatch(memberPersistence);
	}

	@DisplayName("같은 refresh token의 재발급 10건을 동시에 보내면 200 하나, 나머지는 쿠키 없는 REFRESH_TOKEN_REJECTED이고 받아들여진 쿠키로 재발급된다")
	@Test
	void reissue_whenSameCookieConcurrently_acceptsOnlyOne() throws Exception {
		// given
		String cookie = refreshToken(perform(signUp("race@example.com")));
		List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			requests.add(reissue(cookie));
		}

		// when
		List<MvcResult> results = performConcurrently(requests);

		// then
		List<MvcResult> accepted = results.stream().filter(result -> result.getResponse().getStatus() == 200).toList();
		assertThat(accepted).hasSize(1);
		assertThat(results).filteredOn(result -> result.getResponse().getStatus() != 200)
			.hasSize(9)
			.allSatisfy(this::assertRejected);
		assertThat(perform(reissue(refreshToken(accepted.get(0)))).getResponse().getStatus()).isEqualTo(200);
	}

	@DisplayName("같은 로그인의 재발급과 로그아웃을 동시에 여러 번 보내면 로그아웃은 모두 200이고, 모든 응답 뒤 앞 쿠키·새 쿠키 모두 거부된다")
	@Test
	void reissueAndLogout_whenConcurrent_loginEndsAfterLogout() throws Exception {
		perform(signUp("racelogout@example.com"));
		for (int round = 0; round < ROUNDS; round++) {
			// given
			String cookie = refreshToken(perform(login("racelogout@example.com")));
			List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
			for (int i = 0; i < 3; i++) {
				requests.add(reissue(cookie));
				requests.add(post("/auth/logout").cookie(new Cookie("refreshToken", cookie)));
			}

			// when
			List<MvcResult> results = performConcurrently(requests);

			// then
			assertThat(results).filteredOn(result -> isLogout(result))
				.hasSize(3)
				.allSatisfy(result -> assertThat(result.getResponse().getStatus()).isEqualTo(200));
			List<String> cookies = new ArrayList<>(List.of(cookie));
			results.stream()
				.filter(result -> !isLogout(result) && result.getResponse().getStatus() == 200)
				.forEach(result -> cookies.add(refreshToken(result)));
			for (String issued : cookies) {
				assertRejected(perform(reissue(issued)));
			}
		}
	}

	@DisplayName("10초가 지난 앞 쿠키의 재발급과 먼저 받은 쿠키의 재발급을 동시에 보내도, 앞 쿠키가 응답을 받은 뒤에는 먼저 받은 쪽의 어느 쿠키로도 재발급이 거부된다")
	@Test
	void reissue_whenStalePreviousCookieRacesLatest_loginEnds() throws Exception {
		perform(signUp("racestale@example.com"));
		for (int round = 0; round < ROUNDS; round++) {
			// given
			String shared = refreshToken(perform(login("racestale@example.com")));
			String deviceB = refreshToken(perform(reissue(shared)));
			now.updateAndGet(instant -> instant.plus(Duration.ofSeconds(10).plus(redisCommandTimeout)));

			// when
			List<MvcResult> results = performConcurrently(List.of(reissue(shared), reissue(deviceB)));

			// then
			MvcResult deviceAResult = results.stream().filter(result -> sentCookie(result).equals(shared))
				.findFirst().orElseThrow();
			MvcResult deviceBResult = results.stream().filter(result -> sentCookie(result).equals(deviceB))
				.findFirst().orElseThrow();
			assertRejected(deviceAResult);
			List<String> deviceBCookies = new ArrayList<>(List.of(deviceB));
			if (deviceBResult.getResponse().getStatus() == 200) {
				deviceBCookies.add(refreshToken(deviceBResult));
			} else {
				assertRejected(deviceBResult);
			}
			for (String cookie : deviceBCookies) {
				assertRejected(perform(reissue(cookie)));
			}
		}
	}

	private List<MvcResult> performConcurrently(List<MockHttpServletRequestBuilder> requests) throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(requests.size());
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(requests.size());
		List<MvcResult> results = new CopyOnWriteArrayList<>();
		List<Throwable> errors = new CopyOnWriteArrayList<>();
		for (MockHttpServletRequestBuilder request : requests) {
			executor.submit(() -> {
				try {
					start.await();
					results.add(mockMvc.perform(request).andReturn());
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
		assertThat(finished).isTrue();
		assertThat(errors).isEmpty();
		assertThat(results).hasSize(requests.size());
		return results;
	}

	private void assertRejected(MvcResult result) {
		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		try {
			assertThat(objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
				.get("code").asText()).isEqualTo("REFRESH_TOKEN_REJECTED");
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
		assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
	}

	private boolean isLogout(MvcResult result) {
		return result.getRequest().getRequestURI().equals("/auth/logout");
	}

	private String sentCookie(MvcResult result) {
		return result.getRequest().getCookies()[0].getValue();
	}

	private MvcResult perform(MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request).andReturn();
	}

	private MockHttpServletRequestBuilder reissue(String cookie) {
		return post("/auth/reissue").cookie(new Cookie("refreshToken", cookie));
	}

	private MockHttpServletRequestBuilder signUp(String email) throws Exception {
		return post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(
			Map.of("email", email, "password", PASSWORD, "username", "racer")));
	}

	private MockHttpServletRequestBuilder login(String email) throws Exception {
		return post("/auth/login").contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD)));
	}

	private String refreshToken(MvcResult result) {
		String cookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
		assertThat(cookie).as("refresh token 쿠키").isNotNull();
		return cookie.substring("refreshToken=".length(), cookie.indexOf(';'));
	}
}
