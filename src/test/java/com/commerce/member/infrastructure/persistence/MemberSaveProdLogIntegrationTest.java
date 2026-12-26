package com.commerce.member.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.commerce.common.ApiResponse;
import com.commerce.common.exception.GlobalExceptionHandler;
import com.commerce.common.jpa.JpaConfig;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.domain.exception.MemberErrorCode;
import com.commerce.member.domain.exception.MemberException;
import com.commerce.member.domain.repository.MemberRepository;
import com.commerce.support.TestcontainersSupport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;

/**
 * 운영 로그 설정에서 회원 저장 실패가 무엇을 남기는지, MySQL이 실제로 돌려주는 문구로 확인한다.
 * 로거 수준은 logback-spring.xml의 prod 프로필에서 읽어, 운영 설정이 바뀌면 이 테스트도 함께 바뀐다.
 */
@Tag("docker")
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({JpaConfig.class, MemberRepositoryAdapter.class})
class MemberSaveProdLogIntegrationTest {

	private static final String EMAIL = "dup@example.com";

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@Autowired
	private MemberRepository memberRepository;

	private final Logger rootLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
	private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
	private final Map<Logger, Level> originalLevels = new LinkedHashMap<>();

	@BeforeEach
	void setUp() throws Exception {
		readProdLevels().forEach((logger, level) -> {
			originalLevels.put(logger, logger.getLevel());
			logger.setLevel(level);
		});
		appender.start();
		rootLogger.addAppender(appender);
	}

	@AfterEach
	void tearDown() {
		rootLogger.detachAppender(appender);
		originalLevels.forEach(Logger::setLevel);
	}

	@DisplayName("겹친 가입이 이미 가입된 이메일로 거절돼도 운영 로그에 이메일이 남지 않는다")
	@Test
	void save_whenEmailDuplicated_leaveNoEmailInLogs() {
		// given
		memberRepository.save(member("user1"));

		// when
		assertThatThrownBy(() -> memberRepository.save(member("user2")))
			.isInstanceOf(MemberException.class)
			.satisfies(exception -> assertThat(((MemberException) exception).getErrorCode())
				.isEqualTo(MemberErrorCode.DUPLICATE_EMAIL));

		// then
		assertThat(collectedLogs())
			.extracting(this::messageAndThrowable)
			.noneMatch(text -> text.contains(EMAIL));
	}

	@DisplayName("처리하지 않은 DB 오류는 500으로 답하고 운영 로그에 DB 문구가 실린 ERROR 하나로 남는다")
	@Test
	void save_whenDbErrorUnhandled_leaveSingleErrorWithDbMessage() {
		// given
		Member member = member("user1");
		ReflectionTestUtils.setField(member, "password", null);
		DataIntegrityViolationException exception = catchThrowableOfType(
			DataIntegrityViolationException.class, () -> memberRepository.save(member));

		// when
		ResponseEntity<ApiResponse<Void>> response = new GlobalExceptionHandler()
			.handleDataIntegrityViolationException(exception, new MockHttpServletRequest());

		// then
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
		// 같은 JVM에 남아 있는 다른 테스트 컨텍스트의 배경 스레드가 남긴 ERROR는 세지 않는다.
		assertThat(collectedLogs())
			.filteredOn(event -> event.getThreadName().equals(Thread.currentThread().getName()))
			.filteredOn(event -> event.getLevel() == Level.ERROR)
			.singleElement()
			.satisfies(event -> assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy().getCause()))
				.contains("Column 'password' cannot be null"));
	}

	private Map<Logger, Level> readProdLevels() throws Exception {
		Document document;
		try (InputStream input = getClass().getResourceAsStream("/logback-spring.xml")) {
			document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(input);
		}
		NodeList nodes = (NodeList) XPathFactory.newInstance().newXPath().evaluate(
			"//springProfile[@name='prod']/*[self::logger or self::root]", document, XPathConstants.NODESET);
		assertThat(nodes.getLength()).as("prod 프로필의 logger와 root").isPositive();

		Map<Logger, Level> levels = new LinkedHashMap<>();
		for (int i = 0; i < nodes.getLength(); i++) {
			Element element = (Element) nodes.item(i);
			String name = element.getTagName().equals("root") ? Logger.ROOT_LOGGER_NAME : element.getAttribute("name");
			levels.put((Logger) LoggerFactory.getLogger(name), Level.valueOf(element.getAttribute("level")));
		}
		return levels;
	}

	private List<ILoggingEvent> collectedLogs() {
		appender.stop();
		return List.copyOf(appender.list);
	}

	private String messageAndThrowable(ILoggingEvent event) {
		String message = event.getFormattedMessage();
		return event.getThrowableProxy() == null
			? message
			: message + "\n" + ThrowableProxyUtil.asString(event.getThrowableProxy());
	}

	private Member member(String username) {
		return Member.createUser(MemberEmail.from(EMAIL), "hashed-password", MemberUsername.from(username));
	}
}
