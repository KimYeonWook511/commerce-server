package com.commerce.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.http.Cookie;

/**
 * 실제 필터 체인을 거쳐 웹 origin의 요청은 허용되고 목록 밖 Origin의 요청은 컨트롤러에 닿지 않는지 본다.
 * 웹 origin은 test 프로필의 {@code cors.allowed-origins}다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({PersistenceCleanupTestSupport.class, MemberPersistenceTestSupport.class})
class CorsApiIntegrationTest {

	private static final String WEB_ORIGIN = "http://localhost:5173";
	private static final String FOREIGN_ORIGIN = "https://evil.example.com";
	private static final String PASSWORD = "password123";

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

	@DisplayName("웹 origin의 preflight는 Authorization 헤더를 실은 요청까지 credentials와 함께 허용되고, 로그인이 필요한 경로에서도 인증에 막히지 않는다")
	@Test
	void preflight_fromWebOrigin_allowsAuthorizationHeaderWithCredentials() throws Exception {
		for (String path : new String[] {"/auth/reissue", "/orders"}) {
			// when
			MvcResult result = perform(options(path)
				.header(HttpHeaders.ORIGIN, WEB_ORIGIN)
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization, content-type"));

			// then
			assertThat(result.getResponse().getStatus()).as(path).isEqualTo(200);
			assertAllowedForWeb(result);
			assertThat(result.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS))
				.as(path)
				.containsIgnoringCase("authorization")
				.containsIgnoringCase("content-type");
			assertThat(result.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS)).contains("POST");
		}
	}

	@DisplayName("웹 origin에서 Authorization 헤더와 쿠키를 실은 재발급과 로그인이 필요한 조회는 처리되고 CORS 헤더가 실린다")
	@Test
	void request_fromWebOriginWithAuthorizationAndCookie_isProcessed() throws Exception {
		// given
		MvcResult signUp = perform(signUp("web@example.com", "webuser").header(HttpHeaders.ORIGIN, WEB_ORIGIN));
		assertThat(signUp.getResponse().getStatus()).isEqualTo(201);
		assertAllowedForWeb(signUp);

		// when
		MvcResult reissued = perform(post("/auth/reissue")
			.header(HttpHeaders.ORIGIN, WEB_ORIGIN)
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(signUp))
			.cookie(new Cookie("refreshToken", refreshToken(signUp))));
		MvcResult orders = perform(get("/orders")
			.header(HttpHeaders.ORIGIN, WEB_ORIGIN)
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(reissued)));

		// then
		assertThat(reissued.getResponse().getStatus()).isEqualTo(200);
		assertAllowedForWeb(reissued);
		assertThat(reissued.getResponse().getHeader(HttpHeaders.SET_COOKIE)).startsWith("refreshToken=");
		assertThat(orders.getResponse().getStatus()).isEqualTo(200);
		assertAllowedForWeb(orders);
	}

	@DisplayName("웹 origin에서 access token 없이 로그인이 필요한 경로를 부르면 401 UNAUTHORIZED에도 CORS 헤더가 실린다")
	@Test
	void unauthorized_fromWebOrigin_carriesCorsHeaders() throws Exception {
		// when
		MvcResult result = perform(get("/orders").header(HttpHeaders.ORIGIN, WEB_ORIGIN));

		// then
		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		assertThat(body(result).get("code").asText()).isEqualTo("UNAUTHORIZED");
		assertAllowedForWeb(result);
	}

	@DisplayName("목록 밖 Origin의 preflight와 가입은 처리하지 않고 계약 본문이 아닌 403이며, 회원이 만들어지지 않는다")
	@Test
	void request_fromForeignOrigin_isRejectedWithoutProcessing() throws Exception {
		// when
		MvcResult preflight = perform(options("/auth/signup")
			.header(HttpHeaders.ORIGIN, FOREIGN_ORIGIN)
			.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"));
		MvcResult signUp = perform(signUp("foreign@example.com", "foreigner").header(HttpHeaders.ORIGIN, FOREIGN_ORIGIN));

		// then
		for (MvcResult result : new MvcResult[] {preflight, signUp}) {
			assertRejectedByCors(result);
		}
		assertThat(memberPersistence.count()).isZero();
	}

	@DisplayName("목록 밖 Origin으로 쿠키를 실어 보낸 로그아웃은 403이고 쿠키를 바꾸지 않으며, 같은 쿠키로 Origin 없이 재발급된다")
	@Test
	void logout_fromForeignOrigin_doesNotEndLogin() throws Exception {
		// given
		MvcResult signUp = perform(signUp("victim@example.com", "victim"));
		String cookie = refreshToken(signUp);

		// when
		MvcResult logout = perform(post("/auth/logout")
			.header(HttpHeaders.ORIGIN, FOREIGN_ORIGIN)
			.cookie(new Cookie("refreshToken", cookie)));

		// then
		assertRejectedByCors(logout);
		assertThat(logout.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
		MvcResult reissued = perform(post("/auth/reissue").cookie(new Cookie("refreshToken", cookie)));
		assertThat(reissued.getResponse().getStatus()).isEqualTo(200);
	}

	private void assertAllowedForWeb(MvcResult result) {
		assertThat(result.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo(WEB_ORIGIN);
		assertThat(result.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEqualTo("true");
	}

	private void assertRejectedByCors(MvcResult result) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(403);
		assertThat(result.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
		assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("\"code\"");
	}

	private MvcResult perform(MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request).andReturn();
	}

	private MockHttpServletRequestBuilder signUp(String email, String username) throws Exception {
		return post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD, "username", username)));
	}

	private JsonNode body(MvcResult result) throws Exception {
		return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
	}

	private String accessToken(MvcResult result) throws Exception {
		return body(result).get("data").get("accessToken").asText();
	}

	private String refreshToken(MvcResult result) {
		String cookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
		assertThat(cookie).as("refresh token 쿠키").isNotNull();
		return cookie.substring("refreshToken=".length(), cookie.indexOf(';'));
	}
}
