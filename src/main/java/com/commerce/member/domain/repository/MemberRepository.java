package com.commerce.member.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;

public interface MemberRepository {

	Member save(Member member);

	Optional<Member> findById(Long memberId);

	/** 순서는 정해져 있지 않고, 없는 번호는 빠진다 */
	List<Member> findAllByIds(Collection<Long> memberIds);

	Optional<Member> findByEmail(MemberEmail email);

	boolean existsByEmail(MemberEmail email);
}
