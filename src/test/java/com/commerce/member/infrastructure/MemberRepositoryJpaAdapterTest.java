package com.commerce.member.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import com.commerce.common.jpa.JpaConfig;
import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;
import com.commerce.member.infrastructure.persistence.MemberRepositoryAdapter;
import com.commerce.member.domain.repository.MemberRepository;

@DataJpaTest
@ActiveProfiles("test")
@Import({JpaConfig.class, MemberRepositoryAdapter.class})
class MemberRepositoryJpaAdapterTest {

	@Autowired
	private MemberRepository memberRepository;

	@DisplayName("이메일로 회원을 조회하면 해당 회원을 반환한다")
	@Test
	void findByEmail_whenMemberExists_returnMember() {
		// given
		Member member = Member.createUser(MemberEmail.from("test@example.com"), "hashed-pass", MemberUsername.from("user1"));
		memberRepository.save(member);

		// when
		Member result = memberRepository.findByEmail(MemberEmail.from("test@example.com")).orElseThrow();

		// then
		assertThat(result.getEmail()).isEqualTo("test@example.com");
	}

	@DisplayName("이메일로 존재 여부를 확인하면 결과를 반환한다")
	@Test
	void existsByEmail_whenMemberExists_returnTrue() {
		// given
		Member member = Member.createUser(MemberEmail.from("exists@example.com"), "hashed-pass", MemberUsername.from("user2"));
		memberRepository.save(member);

		// when
		boolean exists = memberRepository.existsByEmail(MemberEmail.from("exists@example.com"));

		// then
		assertThat(exists).isTrue();
	}

	@DisplayName("번호 목록으로 회원을 조회하면 목록에 있는 회원만 반환하고 없는 번호는 빠진다")
	@Test
	void findAllByIds_whenSomeMissing_returnsExistingListedMembers() {
		// given
		Member first = memberRepository.save(member("first@example.com", "first"));
		Member second = memberRepository.save(member("second@example.com", "second"));
		memberRepository.save(member("other@example.com", "other"));

		// when
		List<Member> results = memberRepository.findAllByIds(List.of(first.getId(), second.getId(), Long.MAX_VALUE));

		// then
		assertThat(results).extracting(Member::getUsername).containsExactlyInAnyOrder("first", "second");
		assertThat(memberRepository.findAllByIds(List.of())).isEmpty();
	}

	private static Member member(String email, String username) {
		return Member.createUser(MemberEmail.from(email), "hashed-pass", MemberUsername.from(username));
	}
}
