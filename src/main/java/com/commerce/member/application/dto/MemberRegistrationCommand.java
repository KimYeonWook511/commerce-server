package com.commerce.member.application.dto;

import com.commerce.member.domain.MemberEmail;
import com.commerce.member.domain.MemberUsername;

import lombok.Builder;
import lombok.Getter;

@Getter
public class MemberRegistrationCommand {

	private final MemberEmail email;
	private final String passwordHash;
	private final MemberUsername username;

	@Builder
	private MemberRegistrationCommand(MemberEmail email, String passwordHash, MemberUsername username) {
		this.email = email;
		this.passwordHash = passwordHash;
		this.username = username;
	}
}
