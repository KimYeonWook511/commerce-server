package com.commerce.auth.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;

import com.commerce.auth.application.port.vo.TokenClaims;
import com.commerce.auth.infrastructure.cache.RedisLoginStore;
import com.commerce.auth.infrastructure.jwt.JwtProperties;
import com.commerce.auth.infrastructure.jwt.JwtTokenIssuer;
import com.commerce.common.exception.GlobalExceptionHandler;
import com.commerce.member.domain.Member;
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

/**
 * 실제 MySQL·Redis 위에서 가입·로그인을 HTTP로 보내 응답·쿠키·저장 결과를 본다. 로그인 저장소와 회원 DB의 실패는
 * 실제 빈을 spy로 감싸 한 번만 일으키고, 다음 요청은 실제 저장소로 간다.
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
class AuthApiIntegrationTest {

	private static final String LOGIN_KEY_PATTERN = "auth:login:*";
	private static final String PASSWORD = "password123";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JwtProperties jwtProperties;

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

	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private Logger appLogger;
	private Level appLoggerLevel;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@BeforeEach
	void captureLogs() {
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

	@DisplayName("처음 쓰는 이메일로 가입하면 access token·유효 시간·일반 회원 정보를 받고 그 access token으로 로그인이 필요한 요청이 처리된다")
	@Test
	void signUp_whenNewEmail_logsInAsUser() throws Exception {
		// when
		MvcResult signUp = perform(signUp("new@example.com", PASSWORD, "newbie"));

		// then
		assertThat(signUp.getResponse().getStatus()).isEqualTo(201);
		JsonNode data = data(signUp);
		assertThat(data.get("expiresIn").asLong()).isEqualTo(1800L);
		assertThat(data.get("member").get("role").asText()).isEqualTo("ROLE_USER");
		assertThat(data.get("member").get("email").asText()).isEqualTo("new@example.com");
		assertThat(redisTemplate.hasKey("auth:login:" + refreshTokenClaim(signUp, "sid"))).isTrue();
		MvcResult orders = perform(get("/orders").header(HttpHeaders.AUTHORIZATION, bearer(signUp)));
		assertThat(orders.getResponse().getStatus()).isEqualTo(200);
	}

	@DisplayName("가입 본문에 운영자 역할을 실어도 일반 회원으로 가입된다")
	@Test
	void signUp_whenBodyCarriesAdminRole_joinsAsUser() throws Exception {
		// when
		MvcResult signUp = perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
			{"email": "role@example.com", "password": "password123", "username": "roler", "role": "ROLE_ADMIN"}
			"""));

		// then
		assertThat(signUp.getResponse().getStatus()).isEqualTo(201);
		assertThat(data(signUp).get("member").get("role").asText()).isEqualTo("ROLE_USER");
		assertThat(memberPersistence.findByEmail("role@example.com").orElseThrow().getRole())
			.isEqualTo(MemberRole.ROLE_USER);
	}

	@DisplayName("이미 가입된 이메일은 대소문자·앞뒤 공백이 달라도 EMAIL_ALREADY_REGISTERED이고 먼저 가입한 회원이 그대로다")
	@ParameterizedTest(name = "[{0}]")
	@ValueSource(strings = {"dup@example.com", "DUP@Example.COM", "  dup@example.com  "})
	void signUp_whenEmailAlreadyRegistered_keepsFirstMember(String sameEmail) throws Exception {
		// given
		perform(signUp("dup@example.com", PASSWORD, "first"));

		// when
		MvcResult duplicate = perform(signUp(sameEmail, "otherpass99", "second"));

		// then
		assertThat(duplicate.getResponse().getStatus()).isEqualTo(409);
		assertThat(code(duplicate)).isEqualTo("EMAIL_ALREADY_REGISTERED");
		assertThat(memberPersistence.count()).isEqualTo(1L);
		MvcResult login = perform(login("dup@example.com", PASSWORD));
		assertThat(login.getResponse().getStatus()).isEqualTo(200);
		assertThat(data(login).get("member").get("username").asText()).isEqualTo("first");
		assertThat(perform(login("dup@example.com", "otherpass99")).getResponse().getStatus()).isEqualTo(401);
	}

	@DisplayName("입력 제약을 어긴 가입은 회원과 로그인을 만들지 않고, 같은 이메일로 고쳐 보내면 가입된다")
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedSignUps")
	void signUp_whenInputRejected_createsNothingUntilCorrected(String reason, String email, String password,
		String username) throws Exception {
		// given
		int loginKeysBefore = loginKeyCount();

		// when
		MvcResult rejected = perform(signUp(email, password, username));

		// then
		assertThat(rejected.getResponse().getStatus()).isEqualTo(400);
		assertThat(code(rejected)).isEqualTo("INVALID_REQUEST");
		assertThat(memberPersistence.count()).isZero();
		assertThat(loginKeyCount()).isEqualTo(loginKeysBefore);
		assertThat(perform(signUp("fix@example.com", PASSWORD, "fixer")).getResponse().getStatus()).isEqualTo(201);
	}

	static Stream<Arguments> rejectedSignUps() {
		return Stream.of(
			Arguments.of("@ 뒤에 점이 없는 이메일", "fix@example", PASSWORD, "fixer"),
			Arguments.of("ASCII가 아닌 글자가 있는 이메일", "fix@exämple.com", PASSWORD, "fixer"),
			Arguments.of("가운데 공백이 있는 이메일", "fi x@example.com", PASSWORD, "fixer"),
			Arguments.of("51자 이메일", "a".repeat(39) + "@example.com", PASSWORD, "fixer"),
			Arguments.of("7자 비밀번호", "fix@example.com", "1234567", "fixer"),
			Arguments.of("21자 비밀번호", "fix@example.com", "123456789012345678901", "fixer"),
			Arguments.of("빈 이름", "fix@example.com", PASSWORD, ""),
			Arguments.of("공백뿐인 이름", "fix@example.com", PASSWORD, "   "),
			Arguments.of("13자 이름", "fix@example.com", PASSWORD, "가나다라마바사아자차카타파")
		);
	}

	@DisplayName("앞뒤 공백을 떼면 50자인 이메일과 12자인 이름은 가입되고 다듬은 값으로 답한다")
	@Test
	void signUp_whenTrimmedValuesAtLimit_accepted() throws Exception {
		// given
		String email = "b".repeat(38) + "@example.com";
		String username = "가나다라마바사아자차카타";

		// when
		MvcResult signUp = perform(signUp("  " + email.toUpperCase() + "  ", PASSWORD, "  " + username + "  "));

		// then
		assertThat(email).hasSize(50);
		assertThat(username).hasSize(12);
		assertThat(signUp.getResponse().getStatus()).isEqualTo(201);
		assertThat(data(signUp).get("member").get("email").asText()).isEqualTo(email);
		assertThat(data(signUp).get("member").get("username").asText()).isEqualTo(username);
	}

	@DisplayName("가입한 이메일을 대문자로, 앞뒤 공백을 붙여 로그인해도 가입 때와 같은 회원 정보를 받는다")
	@Test
	void login_whenEmailCaseAndSpacesDiffer_returnsSameMember() throws Exception {
		// given
		MvcResult signUp = perform(signUp("same@example.com", PASSWORD, "samer"));

		// when
		MvcResult login = perform(login("  SAME@EXAMPLE.COM  ", PASSWORD));

		// then
		assertThat(login.getResponse().getStatus()).isEqualTo(200);
		assertThat(data(login).get("member")).isEqualTo(data(signUp).get("member"));
		assertThat(data(login).get("expiresIn").asLong()).isEqualTo(1800L);
		assertThat(data(login).get("accessToken").asText()).isNotBlank();
	}

	@DisplayName("가입·로그인 쿠키는 7일 동안 /auth 아래 같은 사이트의 HTTPS 요청에만 실리고 스크립트가 읽지 못한다")
	@Test
	void signUpAndLogin_setRefreshTokenCookieForSevenDays() throws Exception {
		// when
		MvcResult signUp = perform(signUp("cookie@example.com", PASSWORD, "cookier"));
		MvcResult login = perform(login("cookie@example.com", PASSWORD));

		// then
		for (MvcResult result : List.of(signUp, login)) {
			assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE))
				.startsWith("refreshToken=")
				.contains("Max-Age=604800", "Path=/auth", "HttpOnly", "Secure", "SameSite=Strict");
			assertThat(result.getResponse().getHeader(HttpHeaders.AUTHORIZATION)).isNull();
			assertThat(result.getResponse().getContentAsString()).doesNotContain("refreshToken", "password");
		}
	}

	@DisplayName("가입·로그인의 access token은 exp - iat가 1800초이고 expiresIn과 같다")
	@Test
	void signUpAndLogin_accessTokenLastsExpiresIn() throws Exception {
		// when
		MvcResult signUp = perform(signUp("exp@example.com", PASSWORD, "exper"));
		MvcResult login = perform(login("exp@example.com", PASSWORD));

		// then
		for (MvcResult result : List.of(signUp, login)) {
			JsonNode payload = jwtPayload(data(result).get("accessToken").asText());
			assertThat(payload.get("exp").asLong() - payload.get("iat").asLong())
				.isEqualTo(1800L)
				.isEqualTo(data(result).get("expiresIn").asLong());
		}
	}

	@DisplayName("유효 시간이 지난 access token을 실은 로그인이 필요한 요청은 UNAUTHORIZED다")
	@Test
	void protectedRequest_whenAccessTokenExpired_respondsUnauthorized() throws Exception {
		// given
		MvcResult signUp = perform(signUp("expired@example.com", PASSWORD, "expirer"));
		long memberId = data(signUp).get("member").get("memberId").asLong();
		Clock issuedLongAgo = Clock.fixed(Instant.now().minusSeconds(1801), ZoneOffset.UTC);
		String expired = new JwtTokenIssuer(jwtProperties, issuedLongAgo)
			.createAccessToken(TokenClaims.of(memberId, MemberRole.ROLE_USER)).value();

		// when
		MvcResult orders = perform(get("/orders").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired));

		// then
		assertThat(orders.getResponse().getStatus()).isEqualTo(401);
		assertThat(code(orders)).isEqualTo("UNAUTHORIZED");
	}

	@DisplayName("DB에서 운영자 역할을 준 뒤 로그인하면 운영자로 관리자 기능이 처리되고, 거둔 뒤 로그인하면 일반 회원으로 FORBIDDEN이다")
	@Test
	void login_afterRoleChanged_carriesChangedRole() throws Exception {
		// given
		MvcResult signUp = perform(signUp("admin@example.com", PASSWORD, "adminer"));
		Long memberId = data(signUp).get("member").get("memberId").asLong();

		// when
		memberPersistence.changeRole(memberId, MemberRole.ROLE_ADMIN);
		MvcResult asAdmin = perform(login("admin@example.com", PASSWORD));
		memberPersistence.changeRole(memberId, MemberRole.ROLE_USER);
		MvcResult asUser = perform(login("admin@example.com", PASSWORD));

		// then
		assertThat(data(asAdmin).get("member").get("role").asText()).isEqualTo("ROLE_ADMIN");
		assertThat(perform(createProduct(bearer(asAdmin))).getResponse().getStatus()).isEqualTo(201);
		assertThat(data(asUser).get("member").get("role").asText()).isEqualTo("ROLE_USER");
		MvcResult forbidden = perform(createProduct(bearer(asUser)));
		assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
		assertThat(code(forbidden)).isEqualTo("FORBIDDEN");
	}

	@DisplayName("앞뒤 공백이 있는 이름은 뗀 값으로 답하고, 앞뒤 공백이 있는 비밀번호는 같은 값으로만 로그인된다")
	@Test
	void signUp_whenValuesHaveSurroundingSpaces_trimsUsernameKeepsPassword() throws Exception {
		// given
		MvcResult signUp = perform(signUp("space@example.com", " pass word1 ", "  spacer  "));

		// when
		MvcResult same = perform(login("space@example.com", " pass word1 "));
		MvcResult trimmed = perform(login("space@example.com", "pass word1"));

		// then
		assertThat(data(signUp).get("member").get("username").asText()).isEqualTo("spacer");
		assertThat(same.getResponse().getStatus()).isEqualTo(200);
		assertThat(data(same).get("member").get("username").asText()).isEqualTo("spacer");
		assertThat(trimmed.getResponse().getStatus()).isEqualTo(401);
		assertThat(code(trimmed)).isEqualTo("INVALID_CREDENTIALS");
	}

	@DisplayName("회원이 커밋된 뒤 로그인 저장소가 실패한 가입은 MEMBER_CREATED_WITHOUT_LOGIN이고 쿠키가 없으며 adapter WARN과 처리기 ERROR가 하나씩 남는다")
	@Test
	void signUp_whenLoginStoreFailsAfterCommit_respondsMemberCreatedWithoutLogin() throws Exception {
		// given
		failLoginStoreOnce();

		// when
		MvcResult signUp = perform(signUp("half@example.com", PASSWORD, "halfer"));

		// then
		assertThat(signUp.getResponse().getStatus()).isEqualTo(500);
		assertThat(code(signUp)).isEqualTo("MEMBER_CREATED_WITHOUT_LOGIN");
		assertThat(signUp.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
		assertThat(memberPersistence.findByEmail("half@example.com")).isPresent();
		assertThat(events(RedisLoginStore.class, Level.WARN)).hasSize(1);
		assertThat(events(GlobalExceptionHandler.class, Level.ERROR)).hasSize(1);
	}

	@DisplayName("회원만 생긴 가입의 이메일·비밀번호로 저장소가 돌아온 뒤 로그인되고, 그 이메일로 다시 가입하면 EMAIL_ALREADY_REGISTERED다")
	@Test
	void signUp_afterMemberCreatedWithoutLogin_canLoginButNotSignUpAgain() throws Exception {
		// given
		failLoginStoreOnce();
		perform(signUp("half@example.com", PASSWORD, "halfer"));

		// when
		MvcResult login = perform(login("half@example.com", PASSWORD));
		MvcResult again = perform(signUp("half@example.com", PASSWORD, "halfer"));

		// then
		assertThat(login.getResponse().getStatus()).isEqualTo(200);
		assertThat(again.getResponse().getStatus()).isEqualTo(409);
		assertThat(code(again)).isEqualTo("EMAIL_ALREADY_REGISTERED");
	}

	@DisplayName("회원 저장이 커밋됐는지 모르는 DB 오류로 끝난 가입은 MEMBER_CREATED_WITHOUT_LOGIN이 아니라 INTERNAL_ERROR다")
	@Test
	void signUp_whenMemberSaveFails_respondsInternalError() throws Exception {
		// given
		willThrow(new DataAccessResourceFailureException("connection lost"))
			.given(jpaMemberRepository).saveAndFlush(any(Member.class));

		// when
		MvcResult signUp = perform(signUp("dbfail@example.com", PASSWORD, "dbfailer"));

		// then
		assertThat(signUp.getResponse().getStatus()).isEqualTo(500);
		assertThat(code(signUp)).isEqualTo("INTERNAL_ERROR");
		assertThat(signUp.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
	}

	@DisplayName("로그인 저장소가 명령을 실행하지 못한 로그인은 LOGIN_UNAVAILABLE이고 쿠키가 없으며 저장소가 돌아오면 다시 로그인된다")
	@Test
	void login_whenLoginStoreFails_respondsLoginUnavailableThenRecovers() throws Exception {
		// given
		perform(signUp("down@example.com", PASSWORD, "downer"));
		failLoginStoreOnce();

		// when
		MvcResult unavailable = perform(login("down@example.com", PASSWORD));
		MvcResult recovered = perform(login("down@example.com", PASSWORD));

		// then
		assertThat(unavailable.getResponse().getStatus()).isEqualTo(503);
		assertThat(code(unavailable)).isEqualTo("LOGIN_UNAVAILABLE");
		assertThat(unavailable.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
		assertThat(recovered.getResponse().getStatus()).isEqualTo(200);
		assertThat(recovered.getResponse().getHeader(HttpHeaders.SET_COOKIE)).startsWith("refreshToken=");
	}

	@DisplayName("회원 조회가 DB 오류로 실패한 로그인은 LOGIN_UNAVAILABLE이 아니라 INTERNAL_ERROR다")
	@Test
	void login_whenMemberLookupFails_respondsInternalError() throws Exception {
		// given
		perform(signUp("lookup@example.com", PASSWORD, "lookuper"));
		willThrow(new DataAccessResourceFailureException("connection lost"))
			.given(jpaMemberRepository).findByEmail(anyString());

		// when
		MvcResult login = perform(login("lookup@example.com", PASSWORD));

		// then
		assertThat(login.getResponse().getStatus()).isEqualTo(500);
		assertThat(code(login)).isEqualTo("INTERNAL_ERROR");
	}

	@DisplayName("가입·로그인의 성공·거부·실패 로그에 비밀번호·토큰·이메일이 없다")
	@Test
	void signUpAndLogin_neverLogCredentialsOrTokens() throws Exception {
		// given
		String email = "Secret.Mail@Example.com";
		String password = "pw-secret-77";
		List<String> tokens = new ArrayList<>();

		// when
		MvcResult signUp = perform(signUp(email, password, "secreter"));
		MvcResult login = perform(login(email, password));
		perform(login(email, "pw-wrong-77"));
		perform(signUp(email, password, "secreter"));
		failLoginStoreOnce();
		perform(login(email, password));
		failLoginStoreOnce();
		perform(signUp("other." + email, password, "secreter"));
		for (MvcResult result : List.of(signUp, login)) {
			tokens.add(data(result).get("accessToken").asText());
			tokens.add(refreshToken(result));
		}

		// then
		String logged = String.join("\n", logs.list.stream().map(this::render).toList());
		assertThat(logs.list).isNotEmpty();
		assertThat(logged).doesNotContain(password, "pw-wrong-77", email, email.toLowerCase());
		tokens.forEach(token -> assertThat(logged).doesNotContain(token));
	}

	private void failLoginStoreOnce() {
		willThrow(new QueryTimeoutException("Redis command timed out")).willCallRealMethod()
			.given(redisTemplate).execute(any(RedisScript.class), anyList(), any(Object[].class));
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

	private int loginKeyCount() {
		return redisTemplate.keys(LOGIN_KEY_PATTERN).size();
	}

	private MvcResult perform(RequestBuilder request) throws Exception {
		return mockMvc.perform(request).andReturn();
	}

	private RequestBuilder signUp(String email, String password, String username) throws Exception {
		Map<String, String> body = new HashMap<>();
		body.put("email", email);
		body.put("password", password);
		body.put("username", username);
		return post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
	}

	private RequestBuilder login(String email, String password) throws Exception {
		Map<String, String> body = new HashMap<>();
		body.put("email", email);
		body.put("password", password);
		return post("/auth/login").contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
	}

	private RequestBuilder createProduct(String authorization) {
		return post("/admin/products")
			.header(HttpHeaders.AUTHORIZATION, authorization)
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
				{"name": "역할 확인 상품", "price": 1000, "status": "ON_SALE"}
				""");
	}

	private String bearer(MvcResult result) throws Exception {
		return "Bearer " + data(result).get("accessToken").asText();
	}

	private JsonNode data(MvcResult result) throws Exception {
		return body(result).get("data");
	}

	private String code(MvcResult result) throws Exception {
		return body(result).get("code").asText();
	}

	private JsonNode body(MvcResult result) throws Exception {
		return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
	}

	private String refreshToken(MvcResult result) {
		String cookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
		return cookie.substring("refreshToken=".length(), cookie.indexOf(';'));
	}

	private String refreshTokenClaim(MvcResult result, String claim) throws Exception {
		return jwtPayload(refreshToken(result)).get(claim).asText();
	}

	private JsonNode jwtPayload(String token) throws Exception {
		String payload = token.split("\\.")[1];
		return objectMapper.readTree(Base64.getUrlDecoder().decode(payload));
	}
}
