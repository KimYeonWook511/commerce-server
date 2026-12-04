package com.commerce.member.infrastructure.persistence.support;

import java.util.Optional;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberRole;
import com.commerce.member.infrastructure.persistence.JpaMemberRepository;

import lombok.RequiredArgsConstructor;
import com.commerce.support.CleanupOrder;
import com.commerce.support.PersistenceTestSupport;

@TestComponent
@RequiredArgsConstructor
public class MemberPersistenceTestSupport implements PersistenceTestSupport {

	private final JpaMemberRepository memberRepository;
	private final JdbcTemplate jdbcTemplate;

	@Override
	public CleanupOrder cleanupOrder() {
		return CleanupOrder.MEMBER;
	}

	@Override
	public void deleteAllInBatch() {
		memberRepository.deleteAllInBatch();
	}

	public Member save(Member member) {
		return memberRepository.save(member);
	}

	public long count() {
		return memberRepository.count();
	}

	public Optional<Member> findByEmail(String email) {
		return memberRepository.findByEmail(email);
	}

	/** 역할은 API 밖에서 운영하는 사람이 주거나 거둔다 */
	public void changeRole(Long memberId, MemberRole role) {
		jdbcTemplate.update("UPDATE tbl_member SET role = ? WHERE id = ?", role.name(), memberId);
	}
}
