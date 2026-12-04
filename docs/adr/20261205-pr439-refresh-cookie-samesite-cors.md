# refresh token 쿠키는 `/auth` 경로에 `SameSite=Strict`로 두고 웹 origin만 CORS로 허용한다

- Status: accepted
- Date: 2026-12-05

## Context

웹과 서버는 같은 사이트의 다른 origin이다. 기능 spec은 refresh token을 HTTPS에서만, 같은 사이트의 요청에만 실리는 쿠키로 주고받기를 요구한다. 쿠키 경로를 `/`로 두면 모든 API 요청에 refresh token이 실리고, `SameSite=Lax`면 다른 사이트에서 들어오는 이동에도 실려 택하지 않았다.

## Decision

- 쿠키는 `HttpOnly; Secure; SameSite=Strict; Path=/auth; Max-Age=7일`이다.
- CORS 필터를 인증 필터 앞에 두고 `cors.allowed-origins`의 origin에만 credentials를 허용한다. 목록 밖 Origin은 403이다.

## Consequences

- 쿠키는 `/auth` 아래 요청에만 실린다. 가입·로그인에도 실리지만 읽지 않는다.
- 401 응답에도 CORS 헤더가 있어 웹이 오류 코드를 읽는다.
- 서버 주소에 경로 접두어가 생기면 쿠키 경로도 바꾼다. 웹 주소가 바뀌면 허용 origin 설정을 바꾼다.
