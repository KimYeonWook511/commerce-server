package com.commerce.auth.presentation.http.request.validation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import com.commerce.member.domain.MemberEmail;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

/** 다듬은 값이 회원 이메일 형식과 길이를 지킨다. null도 어긴 것으로 본다 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = SignUpEmail.Validator.class)
public @interface SignUpEmail {

	String message() default "이메일은 영문·숫자·기호로 된 50자 이하의 이메일 형식이어야 합니다";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	class Validator implements ConstraintValidator<SignUpEmail, String> {

		@Override
		public boolean isValid(String value, ConstraintValidatorContext context) {
			return MemberEmail.isValid(value);
		}
	}
}
