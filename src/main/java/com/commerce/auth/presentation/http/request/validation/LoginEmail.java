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

/**
 * 다듬은 이메일이 비지 않았다. 형식과 길이는 보지 않는다. 어긴 값은 로그인이 없는 이메일과 같은 거부로 답한다.
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = LoginEmail.Validator.class)
public @interface LoginEmail {

	String message() default "이메일을 입력해 주세요";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	class Validator implements ConstraintValidator<LoginEmail, String> {

		@Override
		public boolean isValid(String value, ConstraintValidatorContext context) {
			return value != null && !MemberEmail.normalize(value).isEmpty();
		}
	}
}
