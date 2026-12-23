package com.commerce.member.infrastructure.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.exception.MemberErrorCode;
import com.commerce.member.domain.exception.MemberException;
import com.commerce.member.domain.repository.MemberRepository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class MemberRepositoryAdapter implements MemberRepository {

	private static final String UK_MEMBER_EMAIL = "uk_member_email";

	private final JpaMemberRepository jpaMemberRepository;

	/**
	 * 먼저 찾은 뒤에도 같은 이메일의 가입이 동시에 저장되면 이메일 유일 제약 위반만 이미 가입된 이메일로 바꾼다.
	 * 필수값 누락 같은 다른 무결성 위반은 회원이 할 수 있는 일이 없는 결함이라 그대로 올려 안전망이 받게 한다.
	 */
	@Override
	public Member save(Member member) {
		try {
			return jpaMemberRepository.saveAndFlush(member);
		} catch (DataIntegrityViolationException ex) {
			if (violates(ex, UK_MEMBER_EMAIL)) {
				throw new MemberException(MemberErrorCode.DUPLICATE_EMAIL);
			}
			throw ex;
		}
	}

	private boolean violates(DataIntegrityViolationException ex, String constraintName) {
		return ex.getCause() instanceof ConstraintViolationException cause
			&& cause.getConstraintName() != null
			&& cause.getConstraintName().toLowerCase().contains(constraintName);
	}

	@Override
	public Optional<Member> findById(Long memberId) {
		return jpaMemberRepository.findById(memberId);
	}

	@Override
	public List<Member> findAllByIds(Collection<Long> memberIds) {
		return jpaMemberRepository.findAllById(memberIds);
	}

	@Override
	public Optional<Member> findByEmail(MemberEmail email) {
		return jpaMemberRepository.findByEmail(email.getValue());
	}

	@Override
	public boolean existsByEmail(MemberEmail email) {
		return jpaMemberRepository.existsByEmail(email.getValue());
	}
}
