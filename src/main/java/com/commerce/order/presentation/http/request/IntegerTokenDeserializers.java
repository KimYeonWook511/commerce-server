package com.commerce.order.presentation.http.request;

import java.io.IOException;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;

/**
 * JSON 정수만 받는다. 기본 설정은 {@code 1.5}를 1로, {@code "1"}을 1로 바꿔 받아, 정수가 아닌 수량이
 * 다른 취소로 실행된다. 받지 않은 값은 읽기 실패로 올라가 잘못된 요청으로 답한다.
 */
public final class IntegerTokenDeserializers {

	private IntegerTokenDeserializers() {
	}

	public static class ForLong extends JsonDeserializer<Long> {

		@Override
		public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
			if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
				return (Long)context.handleUnexpectedToken(Long.class, parser);
			}
			return parser.getLongValue();
		}
	}

	public static class ForInteger extends JsonDeserializer<Integer> {

		@Override
		public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
			if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
				return (Integer)context.handleUnexpectedToken(Integer.class, parser);
			}
			return parser.getIntValue();
		}
	}
}
