package com.commerce.auth.presentation.http.request.validation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import com.commerce.member.domain.MemberPasswordPolicy;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

/** 비밀번호가 회원 비밀번호 길이를 지킨다. null도 어긴 것으로 본다 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = SignUpPassword.Validator.class)
public @interface SignUpPassword {

	String message() default "비밀번호는 8~20자여야 합니다";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	class Validator implements ConstraintValidator<SignUpPassword, String> {

		@Override
		public boolean isValid(String value, ConstraintValidatorContext context) {
			return MemberPasswordPolicy.hasValidLength(value);
		}
	}
}
