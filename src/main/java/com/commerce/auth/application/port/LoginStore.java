package com.commerce.auth.application.port;

import java.time.Instant;

import com.commerce.auth.application.port.vo.LoginRotation;

/**
 * 로그인마다 최신 refresh token의 토큰 번호를 둔다. 각 메서드는 저장소 명령 하나로 판정과 변경을 함께 해,
 * 겹친 재발급과 로그아웃이 어느 순서로 와도 결과가 하나로 정해진다.
 * 저장소에 닿지 못하면 {@code AuthException(LOGIN_UNAVAILABLE)}을 던진다.
 */
public interface LoginStore {

	/** {@code exp}는 함께 발급한 refresh token의 만료 시각이고, 로그인도 그때 끝난다 */
	void create(String sid, String jti, Instant exp);

	/**
	 * 쿠키의 토큰 번호가 최신이면 새 토큰 번호로 바꾸고 만료 시각을 {@code exp}로 옮긴다.
	 * 바로 직전 토큰 번호면 바뀐 지 10초 안에 닿았을 때 보류하고 아니면 로그인을 끝낸다.
	 * 그보다 앞의 토큰 번호면 바로 끝낸다. 로그인이 없으면 보류한다.
	 *
	 * @param arrivedAt 재발급 요청이 서버에 닿은 때
	 */
	LoginRotation rotate(String sid, String cookieJti, String newJti, Instant arrivedAt, Instant exp);

	/** 토큰 번호를 보지 않고 로그인을 끝낸다. 이미 없어도 성공이다 */
	void end(String sid);
}
