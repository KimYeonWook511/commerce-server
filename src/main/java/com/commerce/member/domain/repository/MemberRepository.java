package com.commerce.member.domain.repository;

import java.util.Optional;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;

public interface MemberRepository {

	Member save(Member member);

	Optional<Member> findById(Long memberId);

	Optional<Member> findByEmail(MemberEmail email);

	boolean existsByEmail(MemberEmail email);
}
