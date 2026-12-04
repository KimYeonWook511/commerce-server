package com.commerce.auth.application.dto;

import com.commerce.member.domain.Member;
import com.commerce.member.domain.MemberRole;

import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;

@Getter
public class AuthMemberResult {

	private Long memberId;
	private String email;
	private String username;
	private MemberRole role;

	@Builder(access = AccessLevel.PRIVATE)
	private AuthMemberResult(Long memberId, String email, String username, MemberRole role) {
		this.memberId = memberId;
		this.email = email;
		this.username = username;
		this.role = role;
	}

	public static AuthMemberResult from(Member member) {
		return AuthMemberResult.builder()
			.memberId(member.getId())
			.email(member.getEmail())
			.username(member.getUsername())
			.role(member.getRole())
			.build();
	}

}
