package com.commerce.member.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.domain.exception.MemberErrorCode;
import com.commerce.member.domain.exception.MemberException;
import com.commerce.member.domain.repository.MemberRepository;
import com.commerce.support.TestcontainersSupport;

/**
 * 저장 adapter는 제약 이름으로 위반을 가르므로 실제 MySQL이 돌려주는 제약 이름 위에서 확인한다.
 */
@Tag("docker")
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({JpaConfig.class, MemberRepositoryAdapter.class})
class MemberRepositoryAdapterIntegrationTest {

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		TestcontainersSupport.registerMySql(registry);
	}

	@Autowired
	private MemberRepository memberRepository;

	@DisplayName("다듬으면 같은 이메일의 회원을 저장하면 이미 가입된 이메일 예외로 바뀐다")
	@Test
	void save_whenEmailUniqueConstraintViolated_throwDuplicateEmail() {
		// given
		memberRepository.save(member("dup@example.com", "user1"));

		// when & then
		assertThatThrownBy(() -> memberRepository.save(member(" DUP@Example.com ", "user2")))
			.isInstanceOf(MemberException.class)
			.satisfies(exception -> assertThat(((MemberException) exception).getErrorCode())
				.isEqualTo(MemberErrorCode.DUPLICATE_EMAIL));
	}

	@DisplayName("이메일 유일 제약이 아닌 무결성 위반은 바꾸지 않고 그대로 올린다")
	@Test
	void save_whenOtherIntegrityViolated_rethrowDataIntegrityViolation() {
		// given
		Member member = member("not-null@example.com", "user1");
		ReflectionTestUtils.setField(member, "password", null);

		// when & then
		assertThatThrownBy(() -> memberRepository.save(member))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@DisplayName("다듬은 이메일로 저장한 회원을 다듬은 이메일로 찾는다")
	@Test
	void findByEmail_whenSavedWithNormalizedEmail_returnMember() {
		// given
		memberRepository.save(member("  Find@Example.com ", " finder "));

		// when
		Member result = memberRepository.findByEmail(MemberEmail.from("FIND@example.COM")).orElseThrow();

		// then
		assertThat(result.getEmail()).isEqualTo("find@example.com");
		assertThat(result.getUsername()).isEqualTo("finder");
	}

	private Member member(String email, String username) {
		return Member.createUser(MemberEmail.from(email), "hashed-password", MemberUsername.from(username));
	}
}
