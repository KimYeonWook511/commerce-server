package com.commerce.auth.presentation.http.request.validation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import com.commerce.member.domain.MemberUsername;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

/** 다듬은 값이 회원 이름 길이를 지킨다. null도 어긴 것으로 본다 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = SignUpUsername.Validator.class)
public @interface SignUpUsername {

	String message() default "이름은 앞뒤 공백을 빼고 1~12자여야 합니다";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	class Validator implements ConstraintValidator<SignUpUsername, String> {

		@Override
		public boolean isValid(String value, ConstraintValidatorContext context) {
			return MemberUsername.isValid(value);
		}
	}
}
