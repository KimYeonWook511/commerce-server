package com.commerce.payment.presentation.http;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.commerce.common.security.Role;
import com.commerce.common.security.config.SecurityWebMvcConfig;
import com.commerce.common.security.context.AuthenticationContext;
import com.commerce.common.security.filter.TokenAuthenticationFilter;
import com.commerce.common.security.interceptor.AuthorizationInterceptor;
import com.commerce.common.security.port.TokenValidator;
import com.commerce.common.security.resolver.AuthenticatedMemberIdArgumentResolver;
import com.commerce.payment.application.dto.RefundRetryResult;
import com.commerce.payment.application.dto.ReviewRefundPageResult;
import com.commerce.payment.application.dto.ReviewRefundResult;
import com.commerce.payment.application.usecase.GetReviewRefundsUseCase;
import com.commerce.payment.application.usecase.RetryRefundUseCase;
import com.commerce.payment.domain.RefundReviewReason;
import com.commerce.payment.domain.exception.PaymentErrorCode;
import com.commerce.payment.domain.exception.PaymentException;

@WebMvcTest(AdminRefundController.class)
@AutoConfigureMockMvc(addFilters = true)
@ActiveProfiles("test")
@Import({
	SecurityWebMvcConfig.class,
	AuthenticatedMemberIdArgumentResolver.class,
	AuthorizationInterceptor.class,
	TokenAuthenticationFilter.class
})
class AdminRefundControllerTest {

	private static final String TOKEN = "access-token";

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private GetReviewRefundsUseCase getReviewRefundsUseCase;

	@MockitoBean
	private RetryRefundUseCase retryRefundUseCase;

	@MockitoBean
	private TokenValidator tokenValidator;

	@DisplayName("운영자가 목록을 보면 한 쪽의 환불과 전체 수·페이지 수가 계약의 필드 이름으로 오고, 환불 거절 사유가 없으면 null로 온다")
	@Test
	void getReviewRefunds_whenAdmin_returnsPageWithContractFields() throws Exception {
		signedInAs(Role.ROLE_ADMIN);
		given(getReviewRefundsUseCase.get(2L)).willReturn(new ReviewRefundPageResult(21, 2, List.of(
			new ReviewRefundResult(7L, 3L, "PAY-000003", 30_000L, LocalDateTime.of(2026, 12, 17, 9, 30, 15),
				RefundReviewReason.PG_REJECTED, "환불 가능한 기간이 초과했습니다."),
			new ReviewRefundResult(8L, 4L, "PAY-000004", 10_000L, LocalDateTime.of(2026, 12, 17, 9, 31),
				RefundReviewReason.NOT_COMPLETED, null))));

		mockMvc.perform(get("/admin/refunds").param("page", "2").header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.totalCount").value(21))
			.andExpect(jsonPath("$.data.totalPages").value(2))
			.andExpect(jsonPath("$.data.refunds.length()").value(2))
			.andExpect(jsonPath("$.data.refunds[0].refundId").value(7))
			.andExpect(jsonPath("$.data.refunds[0].orderId").value(3))
			.andExpect(jsonPath("$.data.refunds[0].paymentNumber").value("PAY-000003"))
			.andExpect(jsonPath("$.data.refunds[0].refundedAmount").value(30_000))
			.andExpect(jsonPath("$.data.refunds[0].openedAt").value(Matchers.startsWith("2026-12-17T09:30:15")))
			.andExpect(jsonPath("$.data.refunds[0].reviewReason").value("PG_REJECTED"))
			.andExpect(jsonPath("$.data.refunds[0].rejectReason").value("환불 가능한 기간이 초과했습니다."))
			.andExpect(jsonPath("$.data.refunds[1].reviewReason").value("NOT_COMPLETED"))
			.andExpect(jsonPath("$.data.refunds[1].rejectReason").value(Matchers.nullValue()))
			.andExpect(jsonPath("$.data.refunds[1]", Matchers.hasKey("rejectReason")));
	}

	@DisplayName("페이지 번호를 주지 않으면 1쪽을 본다")
	@Test
	void getReviewRefunds_whenPageMissing_readsFirstPage() throws Exception {
		signedInAs(Role.ROLE_ADMIN);
		given(getReviewRefundsUseCase.get(1L)).willReturn(new ReviewRefundPageResult(0, 0, List.of()));

		mockMvc.perform(get("/admin/refunds").header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.totalCount").value(0))
			.andExpect(jsonPath("$.data.totalPages").value(0))
			.andExpect(jsonPath("$.data.refunds").isEmpty());

		then(getReviewRefundsUseCase).should().get(1L);
	}

	@DisplayName("페이지 번호가 1 이상의 정수가 아니면 INVALID_REQUEST이고 목록을 읽지 않는다")
	@ParameterizedTest(name = "page={0}")
	@ValueSource(strings = {"0", "-1", "abc", "1.5", "", "99999999999999999999"})
	void getReviewRefunds_whenPageInvalid_returnsInvalidRequest(String page) throws Exception {
		signedInAs(Role.ROLE_ADMIN);

		mockMvc.perform(get("/admin/refunds").param("page", page).header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(getReviewRefundsUseCase).should(never()).get(anyLong());
	}

	@DisplayName("로그인하지 않고 목록을 보면 잘못된 페이지 번호여도 UNAUTHORIZED이고 목록을 읽지 않는다")
	@ParameterizedTest(name = "page={0}")
	@ValueSource(strings = {"1", "0", "abc"})
	void getReviewRefunds_whenNotSignedIn_returnsUnauthorized(String page) throws Exception {
		mockMvc.perform(get("/admin/refunds").param("page", page))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		then(getReviewRefundsUseCase).should(never()).get(anyLong());
	}

	@DisplayName("운영자가 아닌 회원이 목록을 보면 잘못된 페이지 번호여도 FORBIDDEN이고 목록을 읽지 않는다")
	@ParameterizedTest(name = "page={0}")
	@ValueSource(strings = {"1", "0", "abc"})
	void getReviewRefunds_whenNotAdmin_returnsForbidden(String page) throws Exception {
		signedInAs(Role.ROLE_USER);

		mockMvc.perform(get("/admin/refunds").param("page", page).header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"))
			.andExpect(jsonPath("$.data").value(Matchers.nullValue()));

		then(getReviewRefundsUseCase).should(never()).get(anyLong());
	}

	@DisplayName("운영자 환불하면 완료되지 않았어도 200으로 환불 번호·환불 상태·이유·환불 거절 사유가 계약의 필드 이름으로 온다")
	@Test
	void retryRefund_whenAdmin_returnsResultWithContractFields() throws Exception {
		signedInAs(Role.ROLE_ADMIN);
		given(retryRefundUseCase.retry(7L)).willReturn(new RefundRetryResult(7L, RefundRetryResult.Status.PENDING,
			RefundReviewReason.PG_REJECTED, "환불 가능한 기간이 초과했습니다."));

		mockMvc.perform(post("/admin/refunds/7/retry").header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value("SUCCESS"))
			.andExpect(jsonPath("$.data.refundId").value(7))
			.andExpect(jsonPath("$.data.refundStatus").value("PENDING"))
			.andExpect(jsonPath("$.data.reviewReason").value("PG_REJECTED"))
			.andExpect(jsonPath("$.data.rejectReason").value("환불 가능한 기간이 초과했습니다."));
	}

	@DisplayName("운영자 환불로 완료되면 이유와 환불 거절 사유가 null로 온다")
	@Test
	void retryRefund_whenSucceeded_returnsNullReasons() throws Exception {
		signedInAs(Role.ROLE_ADMIN);
		given(retryRefundUseCase.retry(7L))
			.willReturn(new RefundRetryResult(7L, RefundRetryResult.Status.SUCCEEDED, null, null));

		mockMvc.perform(post("/admin/refunds/7/retry").header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"))
			.andExpect(jsonPath("$.data", Matchers.hasKey("reviewReason")))
			.andExpect(jsonPath("$.data.reviewReason").value(Matchers.nullValue()))
			.andExpect(jsonPath("$.data", Matchers.hasKey("rejectReason")))
			.andExpect(jsonPath("$.data.rejectReason").value(Matchers.nullValue()));
	}

	@DisplayName("환불 번호가 1 이상의 정수가 아니면 INVALID_REQUEST이고 운영자 환불하지 않는다")
	@ParameterizedTest(name = "refundId={0}")
	@ValueSource(strings = {"0", "-1", "abc", "1.5", "99999999999999999999"})
	void retryRefund_whenRefundIdInvalid_returnsInvalidRequest(String refundId) throws Exception {
		signedInAs(Role.ROLE_ADMIN);

		mockMvc.perform(post("/admin/refunds/" + refundId + "/retry").header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		then(retryRefundUseCase).should(never()).retry(anyLong());
	}

	@DisplayName("없는 환불은 REFUND_NOT_FOUND(404), 아직 서버가 진행하는 환불은 REFUND_NOT_RETRYABLE(409)이다")
	@Test
	void retryRefund_whenNotFoundOrNotRetryable_returnsContractErrors() throws Exception {
		signedInAs(Role.ROLE_ADMIN);
		given(retryRefundUseCase.retry(8L)).willThrow(new PaymentException(PaymentErrorCode.REFUND_NOT_FOUND));
		given(retryRefundUseCase.retry(9L)).willThrow(new PaymentException(PaymentErrorCode.REFUND_NOT_RETRYABLE));

		mockMvc.perform(post("/admin/refunds/8/retry").header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("REFUND_NOT_FOUND"));
		mockMvc.perform(post("/admin/refunds/9/retry").header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("REFUND_NOT_RETRYABLE"));
	}

	@DisplayName("로그인하지 않고 운영자 환불하면 잘못된 환불 번호여도 UNAUTHORIZED이고, 운영자가 아니면 FORBIDDEN이며 운영자 환불하지 않는다")
	@ParameterizedTest(name = "refundId={0}")
	@ValueSource(strings = {"7", "0", "abc"})
	void retryRefund_whenNotAdmin_rejectsBeforeReadingRefundId(String refundId) throws Exception {
		mockMvc.perform(post("/admin/refunds/" + refundId + "/retry"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		signedInAs(Role.ROLE_USER);
		mockMvc.perform(post("/admin/refunds/" + refundId + "/retry").header("Authorization", "Bearer " + TOKEN))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("FORBIDDEN"));

		then(retryRefundUseCase).should(never()).retry(anyLong());
	}

	private void signedInAs(Role role) {
		given(tokenValidator.validate(TOKEN)).willReturn(new AuthenticationContext(1L, role));
	}
}
