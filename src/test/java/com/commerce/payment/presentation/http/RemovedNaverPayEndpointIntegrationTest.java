package com.commerce.payment.presentation.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.then;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.commerce.common.security.Role;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.payment.application.port.PaymentGatewayPort;
import com.commerce.support.TestcontainersSupport;

/**
 * 지운 네이버페이 경로를 로그인한 채 불러도 결제사에 닿지 않는지 실제 애플리케이션 위에서 확인한다. 그 경로를
 * 받던 처리가 남아 있으면 슬라이스 테스트로는 드러나지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("docker")
class RemovedNaverPayEndpointIntegrationTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private PaymentGatewayPort paymentGatewayPort;

	@MockitoSpyBean
	private TokenValidator tokenValidator;

	@DynamicPropertySource
	static void registerContainers(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
		TestcontainersSupport.registerRedis(registry);
	}

	@DisplayName("로그인한 채 지운 네이버페이 경로를 부르면 성공하지 못하고 결제사를 부르지 않는다")
	@Test
	void removedNaverPayPaths_whenLoggedIn_neverReachGateway() throws Exception {
		willReturn(new AuthenticationContext(1L, Role.ROLE_USER)).given(tokenValidator).validate("access-token");

		MvcResult returned = mockMvc.perform(get("/payments/naverpay/return")
				.header("Authorization", "Bearer access-token")
				.param("resultCode", "Success")
				.param("paymentId", "pg-payment-1"))
			.andReturn();
		MvcResult approved = mockMvc.perform(post("/payments/naverpay/approve")
				.header("Authorization", "Bearer access-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"merchantPayKey\":\"PAY-1\",\"paymentId\":\"pg-payment-1\"}"))
			.andReturn();

		assertThat(returned.getResponse().getStatus()).isGreaterThanOrEqualTo(400);
		assertThat(approved.getResponse().getStatus()).isGreaterThanOrEqualTo(400);
		then(paymentGatewayPort).shouldHaveNoInteractions();
	}
}
