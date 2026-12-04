# API Spec: member-f03-v5

형태의 정본은 `upstream/openapi.yaml`, 뜻은 `upstream/contract.md`다. 여기는 지금 서버와 달라지는 것만 적는다.

## 개요

가입·로그인·재발급의 응답을 계약 모양으로 바꾸고, 로그아웃을 더하며, 공통 오류 코드를 계약 이름으로 바꾼다.

## 엔드포인트

| 엔드포인트 | 지금 | 바뀐 뒤 |
| --- | --- | --- |
| `POST /auth/signup` | 201, 본문에 `refreshToken`, `Authorization` 헤더 | 201, `LoginEnvelope`, refresh token은 쿠키로만 |
| `POST /auth/login` | 200, 위와 같음 | 200, `LoginEnvelope`, refresh token은 쿠키로만 |
| `POST /auth/reissue` | 쿠키나 본문의 refresh token. 본문에 `accessToken`·`refreshToken` | 쿠키만 읽는다. 200, `LoginEnvelope` |
| `POST /auth/logout` | 없음 | 200, `data: null`, 쿠키를 지운다 |

## 요청

- 가입: `email`, `password`, `username`. 그 밖의 필드는 무시한다.
- 로그인: `email`, `password`.
- 재발급·로그아웃: 본문 없음. 쿠키 `refreshToken`.

## 응답

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "accessToken": "…",
    "expiresIn": 1800,
    "member": { "memberId": 1, "email": "kim@a.com", "username": "김", "role": "ROLE_USER" }
  }
}
```

refresh token 쿠키의 속성과 어느 응답이 쿠키를 싣는지는 `architecture.md` "쿠키".

## 검증 규칙

`upstream/contract.md` "입력 제약"과 `architecture.md` "요청 검증".

## 오류 코드

| 엔드포인트 | 코드 |
| --- | --- |
| 가입 | `INVALID_REQUEST`(400), `EMAIL_ALREADY_REGISTERED`(409), `MEMBER_CREATED_WITHOUT_LOGIN`(500), `INTERNAL_ERROR`(500) |
| 로그인 | `INVALID_REQUEST`(400), `INVALID_CREDENTIALS`(401), `LOGIN_UNAVAILABLE`(503), `INTERNAL_ERROR`(500) |
| 재발급 | `REFRESH_TOKEN_REJECTED`(401), `LOGIN_UNAVAILABLE`(503), `INTERNAL_ERROR`(500) |
| 로그아웃 | `LOGIN_UNAVAILABLE`(503), `INTERNAL_ERROR`(500) |
| 모든 API의 공통 | `INVALID_REQUEST`(400), `UNAUTHORIZED`(401), `FORBIDDEN`(403), `INTERNAL_ERROR`(500) |

## 비고

웹이 알아야 할 것:

- 공통 오류 코드 이름이 모든 API에서 바뀐다.
- 재발급은 본문의 refresh token을 받지 않는다.
- 로그인 저장소 장애는 로그인·재발급·로그아웃에서 `LOGIN_UNAVAILABLE`(503)이다.
