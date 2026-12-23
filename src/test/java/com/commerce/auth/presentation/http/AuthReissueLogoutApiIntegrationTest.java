package com.commerce.auth.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.commerce.auth.application.usecase.AuthReissueUseCase;
import com.commerce.member.domain.MemberRole;
import com.commerce.member.infrastructure.persistence.JpaMemberRepository;
import com.commerce.member.infrastructure.persistence.support.MemberPersistenceTestSupport;
import com.commerce.product.infrastructure.persistence.support.ProductPersistenceTestSupport;
import com.commerce.stock.infrastructure.persistence.support.StockPersistenceTestSupport;
import com.commerce.support.PersistenceCleanupTestSupport;
import com.commerce.support.TestcontainersSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;

/**
 * 실제 MySQL·Redis 위에서 재발급·로그아웃을 HTTP로 보낸다. 10초 판정과 만료는 {@link Clock} 빈을 옮겨 보고 실제로 기다리지 않는다.
 * Redis TTL은 Redis 서버 시계로 재므로 시계는 지금 시각에서 시작해 앞으로만 옮긴다.
 * 로그인 저장소와 회원 DB의 실패는 실제 빈을 spy로 감싸 한 번만 일으키고, 다음 요청은 실제 저장소로 간다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
@Import({
	PersistenceCleanupTestSupport.class,
	MemberPersistenceTestSupport.class,
	ProductPersistenceTestSupport.class,
	StockPersistenceTestSupport.class
})
class AuthReissueLogoutApiIntegrationTest {

	private static final String PASSWORD = "password123";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private Clock clock;

	@MockitoSpyBean
	private StringRedisTemplate redisTemplate;

	@MockitoSpyBean
	private JpaMemberRepository jpaMemberRepository;

	@Autowired
	private PersistenceCleanupTestSupport persistenceCleanup;

	@Autowired
	private MemberPersistenceTestSupport memberPersistence;

	@Autowired
	private ProductPersistenceTestSupport productPersistence;

	@Autowired
	private StockPersistenceTestSupport stockPersistence;

	@Value("${spring.data.redis.timeout}")
	private Duration redisCommandTimeout;

	private final AtomicReference<Instant> now = new AtomicReference<>();
	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private Logger appLogger;
	private Level appLoggerLevel;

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

		appLogger = (Logger)LoggerFactory.getLogger("com.commerce");
		appLoggerLevel = appLogger.getLevel();
		appLogger.setLevel(Level.INFO);
		logs.start();
		appLogger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		appLogger.detachAppender(logs);
		appLogger.setLevel(appLoggerLevel);
		persistenceCleanup.deleteAllInBatch(memberPersistence, stockPersistence, productPersistence);
	}

	@DisplayName("가입으로 받은 쿠키로 재발급하면 새 access token·7일 쿠키·지금의 회원 정보를 받고, 앞 쿠키는 거부되며 새 쿠키로는 이어 재발급된다")
	@Test
	void reissue_withSignUpCookie_rotatesTokens() throws Exception {
		// given
		MvcResult signUp = perform(signUp("reissue@example.com", "reissuer"));
		advance(Duration.ofSeconds(1));

		// when
		MvcResult reissued = perform(reissue(refreshToken(signUp)));

		// then
		assertThat(reissued.getResponse().getStatus()).isEqualTo(200);
		JsonNode data = data(reissued);
		assertThat(data.get("member")).isEqualTo(data(signUp).get("member"));
		assertThat(data.get("accessToken").asText()).isNotEqualTo(data(signUp).get("accessToken").asText());
		JsonNode accessPayload = jwtPayload(data.get("accessToken").asText());
		assertThat(accessPayload.get("exp").asLong() - accessPayload.get("iat").asLong())
			.isEqualTo(1800L)
			.isEqualTo(data.get("expiresIn").asLong());
		assertThat(reissued.getResponse().getHeader(HttpHeaders.SET_COOKIE))
			.startsWith("refreshToken=")
			.contains("Max-Age=604800", "Path=/auth", "HttpOnly", "Secure", "SameSite=Strict");
		assertThat(reissued.getResponse().getHeader(HttpHeaders.AUTHORIZATION)).isNull();
		assertThat(reissued.getResponse().getContentAsString()).doesNotContain("refreshToken", "password");
		assertThat(refreshToken(reissued)).isNotEqualTo(refreshToken(signUp));

		MvcResult previous = perform(reissue(refreshToken(signUp)));
		assertRejected(previous);
		assertThat(perform(reissue(refreshToken(reissued))).getResponse().getStatus()).isEqualTo(200);
	}

	@DisplayName("같은 회원이 두 번 로그인해 받은 두 쿠키는 각각 세 번씩 이어 재발급된다")
	@Test
	void reissue_whenSameMemberLoggedInTwice_bothLoginsContinue() throws Exception {
		// given
		perform(signUp("twice@example.com", "twicer"));
		String deviceA = refreshToken(perform(login("twice@example.com")));
		String deviceB = refreshToken(perform(login("twice@example.com")));

		// when & then
		for (int i = 0; i < 3; i++) {
			deviceA = reissueOk(deviceA);
			deviceB = reissueOk(deviceB);
		}
	}

	@DisplayName("로그아웃은 200·data null과 Max-Age=0 쿠키를 주고, 그 쿠키의 재발급은 거부되며 다른 로그인은 재발급되고 다시 로그인된다")
	@Test
	void logout_endsOnlyThatLogin() throws Exception {
		// given
		perform(signUp("logout@example.com", "logouter"));
		String deviceA = refreshToken(perform(login("logout@example.com")));
		String deviceB = refreshToken(perform(login("logout@example.com")));

		// when
		MvcResult logout = perform(logout(deviceA));

		// then
		assertLoggedOut(logout);
		assertRejected(perform(reissue(deviceA)));
		reissueOk(deviceB);
		assertThat(perform(login("logout@example.com")).getResponse().getStatus()).isEqualTo(200);
	}

	@DisplayName("재발급으로 바뀌기 전의 쿠키로 로그아웃해도 200이고 새 쿠키의 재발급은 거부된다")
	@Test
	void logout_withPreviousCookie_endsLogin() throws Exception {
		// given
		String previous = refreshToken(perform(signUp("previous@example.com", "previouser")));
		String latest = reissueOk(previous);

		// when
		MvcResult logout = perform(logout(previous));

		// then
		assertLoggedOut(logout);
		assertRejected(perform(reissue(latest)));
	}

	@DisplayName("이미 로그아웃한 쿠키로, 쿠키 없이, 같은 쿠키로 두 번 로그아웃해도 200이고 같은 회원의 다른 로그인은 재발급된다")
	@Test
	void logout_whenRepeatedOrWithoutCookie_alwaysSucceeds() throws Exception {
		// given
		String deviceA = refreshToken(perform(signUp("repeat@example.com", "repeater")));
		String deviceB = refreshToken(perform(login("repeat@example.com")));
		perform(logout(deviceA));

		// when
		MvcResult again = perform(logout(deviceA));
		MvcResult withoutCookie = perform(post("/auth/logout"));
		MvcResult third = perform(logout(deviceA));

		// then
		assertLoggedOut(again);
		assertLoggedOut(withoutCookie);
		assertLoggedOut(third);
		reissueOk(deviceB);
	}

	@DisplayName("쿠키 없이 본문이나 헤더에만 refresh token을 실은 로그아웃 뒤에도 그 로그인의 쿠키로 재발급된다")
	@Test
	void logout_whenRefreshTokenOutsideCookie_keepsLogin() throws Exception {
		// given
		String cookie = refreshToken(perform(signUp("outside@example.com", "outsider")));

		// when
		MvcResult inBody = perform(post("/auth/logout").contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(Map.of("refreshToken", cookie))));
		MvcResult inHeader = perform(post("/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + cookie));
		MvcResult inBodyReissue = perform(post("/auth/reissue").contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(Map.of("refreshToken", cookie))));

		// then
		assertLoggedOut(inBody);
		assertLoggedOut(inHeader);
		assertRejected(inBodyReissue);
		reissueOk(cookie);
	}

	@DisplayName("서버가 서명하지 않은 값·고친 값·access token·빈 값을 쿠키에 실은 로그아웃은 200이고 그 회원의 로그인은 재발급된다")
	@Test
	void logout_whenCookieNotServerRefreshToken_keepsLogin() throws Exception {
		// given
		MvcResult signUp = perform(signUp("forged@example.com", "forger"));
		String cookie = refreshToken(signUp);
		List<String> forgedValues = List.of(unsignedRefreshToken(cookie), tampered(cookie),
			data(signUp).get("accessToken").asText(), "");

		// when
		List<MvcResult> logouts = new ArrayList<>();
		List<MvcResult> reissues = new ArrayList<>();
		for (String forged : forgedValues) {
			logouts.add(perform(logout(forged)));
			reissues.add(perform(reissue(forged)));
		}

		// then
		logouts.forEach(this::assertLoggedOut);
		reissues.forEach(this::assertRejected);
		reissueOk(cookie);
	}

	@DisplayName("쿠키 없이 보낸 재발급은 REFRESH_TOKEN_REJECTED다")
	@Test
	void reissue_withoutCookie_rejects() throws Exception {
		assertRejected(perform(post("/auth/reissue")));
	}

	@DisplayName("TTL이 지나 키가 없어진 로그인의 재발급은 REFRESH_TOKEN_REJECTED이고 다른 로그인은 재발급된다")
	@Test
	void reissue_whenLoginKeyExpired_rejects() throws Exception {
		// given
		String expiring = refreshToken(perform(signUp("ttl@example.com", "ttler")));
		String other = refreshToken(perform(login("ttl@example.com")));
		String key = "auth:login:" + jwtPayload(expiring).get("sid").asText();
		redisTemplate.expire(key, Duration.ofMillis(1));
		await().atMost(Duration.ofSeconds(2)).until(() -> !redisTemplate.hasKey(key));

		// when
		MvcResult reissued = perform(reissue(expiring));

		// then
		assertRejected(reissued);
		reissueOk(other);
	}

	@DisplayName("DB에서 역할을 ROLE_ADMIN으로 바꾼 뒤 재발급하면 회원 정보의 역할이 ROLE_ADMIN이고 그 access token으로 관리자 기능이 처리된다")
	@Test
	void reissue_afterRoleChanged_carriesChangedRole() throws Exception {
		// given
		MvcResult signUp = perform(signUp("promoted@example.com", "promoted"));
		memberPersistence.changeRole(data(signUp).get("member").get("memberId").asLong(), MemberRole.ROLE_ADMIN);

		// when
		MvcResult reissued = perform(reissue(refreshToken(signUp)));

		// then
		assertThat(data(reissued).get("member").get("role").asText()).isEqualTo("ROLE_ADMIN");
		assertThat(perform(createProduct(data(reissued).get("accessToken").asText())).getResponse().getStatus())
			.isEqualTo(201);
	}

	@DisplayName("유효한 refresh token 쿠키를 실은 로그인·가입도 싣지 않았을 때처럼 받아들여지고 앞의 로그인도 재발급된다")
	@Test
	void loginAndSignUp_withValidCookie_acceptedAndPreviousLoginKept() throws Exception {
		// given
		String previous = refreshToken(perform(signUp("carry@example.com", "carrier")));

		// when
		MvcResult login = perform(login("carry@example.com").cookie(new Cookie("refreshToken", previous)));
		MvcResult signUp = perform(signUp("carry2@example.com", "carrier2").cookie(new Cookie("refreshToken", previous)));

		// then
		assertThat(login.getResponse().getStatus()).isEqualTo(200);
		assertThat(signUp.getResponse().getStatus()).isEqualTo(201);
		assertThat(jwtPayload(refreshToken(login)).get("sid").asText())
			.isNotEqualTo(jwtPayload(previous).get("sid").asText());
		reissueOk(previous);
		reissueOk(refreshToken(login));
	}

	@DisplayName("로그인 저장소가 명령을 실행하지 못한 재발급·로그아웃은 LOGIN_UNAVAILABLE이고 쿠키가 없으며, 돌아온 뒤 같은 쿠키로 재발급·로그아웃된다")
	@Test
	void reissueAndLogout_whenLoginStoreFailsBeforeExecuting_recoverWithSameCookie() throws Exception {
		// given
		String cookie = refreshToken(perform(signUp("down@example.com", "downer")));

		// when
		failRotateOnce();
		MvcResult reissueDown = perform(reissue(cookie));
		failDeleteOnce();
		MvcResult logoutDown = perform(logout(cookie));

		// then
		assertUnavailable(reissueDown);
		assertUnavailable(logoutDown);
		String latest = reissueOk(cookie);
		assertLoggedOut(perform(logout(latest)));
		assertRejected(perform(reissue(latest)));
	}

	@DisplayName("교체를 실행한 뒤 예외를 던진 재발급은 LOGIN_UNAVAILABLE이고, 그 뒤 앞 쿠키로 보낸 재발급은 거부된다")
	@Test
	void reissue_whenRotateExecutedThenFails_previousCookieRejected() throws Exception {
		// given
		String cookie = refreshToken(perform(signUp("halfway@example.com", "halfway")));
		willAnswer(invocation -> {
			invocation.callRealMethod();
			throw new QueryTimeoutException("Redis command timed out");
		}).willCallRealMethod().given(redisTemplate).execute(any(RedisScript.class), anyList(), any(Object[].class));

		// when
		MvcResult unavailable = perform(reissue(cookie));

		// then
		assertUnavailable(unavailable);
		assertRejected(perform(reissue(cookie)));
	}

	@DisplayName("DEL을 실행한 뒤 예외를 던진 로그아웃은 LOGIN_UNAVAILABLE이고, 다시 보낸 로그아웃은 200이며 그 쿠키의 재발급은 거부된다")
	@Test
	void logout_whenDeleteExecutedThenFails_retrySucceeds() throws Exception {
		// given
		String cookie = refreshToken(perform(signUp("deleted@example.com", "deleter")));
		willAnswer(invocation -> {
			invocation.callRealMethod();
			throw new QueryTimeoutException("Redis command timed out");
		}).willCallRealMethod().given(redisTemplate).delete(anyString());

		// when
		MvcResult unavailable = perform(logout(cookie));
		MvcResult retried = perform(logout(cookie));

		// then
		assertUnavailable(unavailable);
		assertLoggedOut(retried);
		assertRejected(perform(reissue(cookie)));
	}

	@DisplayName("회원을 읽다 DB가 실패한 재발급은 INTERNAL_ERROR이고 쿠키가 없으며 같은 쿠키로 다시 재발급된다")
	@Test
	void reissue_whenMemberLookupFails_respondsInternalErrorAndKeepsLogin() throws Exception {
		// given
		String cookie = refreshToken(perform(signUp("lookup@example.com", "lookuper")));
		willThrow(new DataAccessResourceFailureException("connection lost"))
			.given(jpaMemberRepository).findById(anyLong());

		// when
		MvcResult failed = perform(reissue(cookie));
		reset(jpaMemberRepository);

		// then
		assertThat(failed.getResponse().getStatus()).isEqualTo(500);
		assertThat(code(failed)).isEqualTo("INTERNAL_ERROR");
		assertThat(failed.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
		reissueOk(cookie);
	}

	@DisplayName("다른 기기가 재발급을 받고 10초가 지난 뒤 앞 쿠키로 재발급하면 10초 안의 거부와 같은 응답이고 그 로그인이 끝나며 재사용 WARN이 하나 남는다")
	@Test
	void reissue_whenPreviousCookieArrivesAfterGrace_endsLogin() throws Exception {
		// given
		MvcResult signUp = perform(signUp("stolen@example.com", "stolen"));
		String shared = refreshToken(signUp);
		String other = refreshToken(perform(login("stolen@example.com")));
		String deviceB = reissueOk(shared);
		MvcResult withinGrace = perform(reissue(shared));
		advance(Duration.ofSeconds(10).plus(redisCommandTimeout));

		// when
		MvcResult afterGrace = perform(reissue(shared));

		// then
		assertSameRejection(afterGrace, withinGrace);
		assertRejected(perform(reissue(deviceB)));
		reissueOk(other);
		assertThat(events(AuthReissueUseCase.class, Level.WARN)).singleElement().satisfies(event ->
			assertThat(event.getFormattedMessage())
				.contains("memberId=" + data(signUp).get("member").get("memberId").asLong(),
					"sid=" + jwtPayload(shared).get("sid").asText())
				.containsPattern("elapsedMillis=\\d+$")
				.doesNotContain(shared, deviceB));
	}

	@DisplayName("두 번 재발급한 직후 첫 쿠키로 재발급하면 10초 안이어도 같은 거부로 그 로그인이 끝나고 재사용 WARN의 지난 시간이 빈 값이다")
	@Test
	void reissue_whenOlderThanPreviousCookie_endsLoginWithinGrace() throws Exception {
		// given
		String first = refreshToken(perform(signUp("older@example.com", "older")));
		String other = refreshToken(perform(login("older@example.com")));
		String second = reissueOk(first);
		MvcResult heldRejection = perform(reissue(first));
		String third = reissueOk(second);

		// when
		MvcResult ended = perform(reissue(first));

		// then
		assertSameRejection(ended, heldRejection);
		assertRejected(perform(reissue(third)));
		reissueOk(other);
		assertThat(events(AuthReissueUseCase.class, Level.WARN)).singleElement()
			.satisfies(event -> assertThat(event.getFormattedMessage()).endsWith("elapsedMillis="));
	}

	@DisplayName("만료된 앞 refresh token은 로그인을 끝내지 못한다. a의 exp 이상 b의 exp 미만에서 a는 거부되고 b는 재발급된다")
	@Test
	void reissue_whenPreviousCookieExpired_rejectsWithoutEnding() throws Exception {
		// given
		String first = refreshToken(perform(signUp("expire@example.com", "expirer")));
		advance(Duration.ofMinutes(1));
		String second = reissueOk(first);
		Instant firstExp = Instant.ofEpochSecond(jwtPayload(first).get("exp").asLong());
		Instant secondExp = Instant.ofEpochSecond(jwtPayload(second).get("exp").asLong());
		now.set(firstExp);

		// when
		MvcResult expired = perform(reissue(first));

		// then
		assertThat(firstExp).isBefore(secondExp);
		assertRejected(expired);
		reissueOk(second);
		assertThat(events(AuthReissueUseCase.class, Level.WARN)).isEmpty();
	}

	@DisplayName("재발급·로그아웃의 성공·거부·실패 로그에 비밀번호·refresh token·access token·이메일이 없다")
	@Test
	void reissueAndLogout_neverLogCredentialsOrTokens() throws Exception {
		// given
		String email = "Secret.Reissue@Example.com";
		MvcResult signUp = perform(signUp(email, "secreter"));
		List<String> tokens = new ArrayList<>(List.of(refreshToken(signUp), data(signUp).get("accessToken").asText()));

		// when
		MvcResult reissued = perform(reissue(refreshToken(signUp)));
		tokens.add(refreshToken(reissued));
		tokens.add(data(reissued).get("accessToken").asText());
		perform(reissue(refreshToken(signUp)));
		perform(reissue(tampered(refreshToken(reissued))));
		failRotateOnce();
		perform(reissue(refreshToken(reissued)));
		failDeleteOnce();
		perform(logout(refreshToken(reissued)));
		perform(logout(tampered(refreshToken(reissued))));
		advance(Duration.ofSeconds(10).plus(redisCommandTimeout));
		perform(reissue(refreshToken(signUp)));
		perform(logout(refreshToken(reissued)));

		// then
		String logged = String.join("\n", logs.list.stream().map(this::render).toList());
		assertThat(events(AuthReissueUseCase.class, Level.WARN)).hasSize(1);
		assertThat(logged).doesNotContain(PASSWORD, email, email.toLowerCase());
		tokens.forEach(token -> assertThat(logged).doesNotContain(token));
	}

	private String reissueOk(String cookie) throws Exception {
		MvcResult result = perform(reissue(cookie));
		assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
		return refreshToken(result);
	}

	private void assertRejected(MvcResult result) {
		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		assertThat(codeUnchecked(result)).isEqualTo("REFRESH_TOKEN_REJECTED");
		assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
	}

	private void assertSameRejection(MvcResult actual, MvcResult expected) throws Exception {
		assertRejected(actual);
		assertRejected(expected);
		assertThat(actual.getResponse().getContentAsString(StandardCharsets.UTF_8))
			.isEqualTo(expected.getResponse().getContentAsString(StandardCharsets.UTF_8));
		assertThat(actual.getResponse().getHeaderNames()).isEqualTo(expected.getResponse().getHeaderNames());
	}

	private void assertUnavailable(MvcResult result) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(503);
		assertThat(code(result)).isEqualTo("LOGIN_UNAVAILABLE");
		assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
	}

	private void assertLoggedOut(MvcResult result) {
		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		JsonNode body = bodyUnchecked(result);
		assertThat(body.get("code").asText()).isEqualTo("SUCCESS");
		assertThat(body.get("data").isNull()).isTrue();
		assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE))
			.startsWith("refreshToken=;")
			.contains("Max-Age=0", "Path=/auth", "HttpOnly", "Secure", "SameSite=Strict");
	}

	private void failRotateOnce() {
		willThrow(new QueryTimeoutException("Redis command timed out")).willCallRealMethod()
			.given(redisTemplate).execute(any(RedisScript.class), anyList(), any(Object[].class));
	}

	private void failDeleteOnce() {
		willThrow(new QueryTimeoutException("Redis command timed out")).willCallRealMethod()
			.given(redisTemplate).delete(anyString());
	}

	private void advance(Duration duration) {
		now.updateAndGet(instant -> instant.plus(duration));
	}

	private List<ILoggingEvent> events(Class<?> source, Level level) {
		return logs.list.stream()
			.filter(event -> event.getLoggerName().equals(source.getName()) && event.getLevel() == level)
			.toList();
	}

	private String render(ILoggingEvent event) {
		StringBuilder text = new StringBuilder(event.getFormattedMessage()).append(event.getMDCPropertyMap());
		for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
			text.append('\n').append(proxy.getClassName()).append(": ").append(proxy.getMessage());
		}
		return text.toString();
	}

	private String unsignedRefreshToken(String issued) throws Exception {
		JsonNode claims = jwtPayload(issued);
		return Jwts.builder()
			.setSubject(claims.get("sub").asText())
			.claim("sid", claims.get("sid").asText())
			.setId(claims.get("jti").asText())
			.claim("type", "REFRESH_TOKEN")
			.setExpiration(Date.from(now.get().plusSeconds(600)))
			.signWith(Keys.hmacShaKeyFor("someoneElsesSecretKey0123456789abcdef!!".getBytes(StandardCharsets.UTF_8)))
			.compact();
	}

	private String tampered(String issued) {
		String[] parts = issued.split("\\.");
		String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
		String changed = payload.replaceFirst("\"exp\":\\d+", "\"exp\":4102444800");
		assertThat(changed).isNotEqualTo(payload);
		return parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
			.encodeToString(changed.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];
	}

	private MvcResult perform(MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request).andReturn();
	}

	private MockHttpServletRequestBuilder reissue(String cookie) {
		return post("/auth/reissue").cookie(new Cookie("refreshToken", cookie));
	}

	private MockHttpServletRequestBuilder logout(String cookie) {
		return post("/auth/logout").cookie(new Cookie("refreshToken", cookie));
	}

	private MockHttpServletRequestBuilder signUp(String email, String username) throws Exception {
		Map<String, String> body = new HashMap<>();
		body.put("email", email);
		body.put("password", PASSWORD);
		body.put("username", username);
		return post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
	}

	private MockHttpServletRequestBuilder login(String email) throws Exception {
		return post("/auth/login").contentType(MediaType.APPLICATION_JSON)
			.content(objectMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD)));
	}

	private MockHttpServletRequestBuilder createProduct(String accessToken) {
		return post("/admin/products")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
				{"name": "역할 확인 상품", "price": 1000, "status": "ON_SALE"}
				""");
	}

	private JsonNode data(MvcResult result) throws Exception {
		return body(result).get("data");
	}

	private String code(MvcResult result) throws Exception {
		return body(result).get("code").asText();
	}

	private String codeUnchecked(MvcResult result) {
		return bodyUnchecked(result).get("code").asText();
	}

	private JsonNode bodyUnchecked(MvcResult result) {
		try {
			return body(result);
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private JsonNode body(MvcResult result) throws Exception {
		return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
	}

	private String refreshToken(MvcResult result) {
		String cookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
		assertThat(cookie).as("refresh token 쿠키").isNotNull();
		return cookie.substring("refreshToken=".length(), cookie.indexOf(';'));
	}

	private JsonNode jwtPayload(String token) throws Exception {
		return objectMapper.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
	}
}
