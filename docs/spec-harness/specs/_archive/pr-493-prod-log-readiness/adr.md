# ADR (staging): prod-log-readiness

> 이 파일은 이번 spec에서 **새로 채택된** 결정만 쌓는 staging 로그다.
> 여기 번호(L1, L2…)는 spec 내 임시 번호이며, Root Sync 단계에서 결정 하나를 파일 하나로 루트 ADR 폴더에 옮긴다.

---

## ADR-L1: 인증/인가 진입점은 common.security leaf가 소유하고, access token 검증 실패는 JWT 검증기가 만료만 INFO로 가려 남기고 common.security의 예외로 던진다

- 상태: accepted
- 대체하는 루트 ADR: `20261205-pr439-access-token-failure-security-exception.md`

### 배경

- 이 ADR이 대체하는 결정은 JWT 검증기가 원인마다 WARN을 남기게 했다. 만료는 로그인한 회원 누구에게나 정상으로 일어나, 만료 WARN이 쌓이면 위조된 토큰 같은 경고가 묻힌다.

### 고려한 대안

- 만료를 DEBUG로 남긴다: 운영은 INFO부터 남겨, 만료가 갑자기 늘어난 것을 로그로 알 수 없다.
- 만료 로그를 없앤다: 위와 같고, 응답 코드로도 만료와 무효를 가를 수 없어 원인을 알 방법이 없어진다.

### 결정 내용

바뀌는 것:

- JWT 검증기는 만료로 실패한 검증을 INFO로, 나머지 원인을 WARN으로 하나씩 남긴다. refresh token도 같다.

그대로 남는 것:

- security 전체를 `com.commerce.common.security`에 leaf로 둔다. 인증/인가를 웹 진입점에 강제하는 공통 모듈이며, 자기 웹 구성을 스스로 등록하고, 어떤 도메인·auth·토큰 기술(JWT)도 의존하지 않는다.
- "토큰 → 누구인가"라는 호출 하나만 port로 역전한다. `TokenValidator`(port, common.security)를 auth가 JWT로 구현한다(`JwtTokenValidator`, auth → common 한 방향).
- 인가 어휘 `Role`은 common.security가 소유한다. 도메인의 회원 분류(`member.MemberRole`)는 그대로 두고, 둘은 JWT의 role 문자열로만 오간다(발급 시 `name()`, 검증 시 `valueOf`).
- 필터가 스스로 판정하는 실패(토큰 없음·권한 부족)는 `SecurityErrorCode`가 낸다. 코드는 `UNAUTHORIZED`·`FORBIDDEN`이다.
- 토큰을 검증해야 아는 access token 실패는 JWT 검증기가 `SecurityException(SecurityErrorCode.UNAUTHORIZED)`로 port 호출을 넘어 전파한다. 필터가 공통 베이스 `CustomException`으로 받아 세부 사유 없이 `UNAUTHORIZED` 하나로 답한다. 그 밖의 예외는 잡지 않고 전파한다.
- ArchUnit이 "common은 leaf(도메인·auth 무의존)"를 강제한다.
- 클라이언트는 응답 코드로 토큰 만료와 무효를 가를 수 없다. 둘 다 다시 로그인하거나 토큰을 재발급받는다.

### 근거

- 서명은 만료보다 먼저 확인되므로 만료로 실패한 토큰은 서버가 서명한 것이다. 위조를 놓치지 않는다.

### 결과

- 검증 실패 WARN은 위조·형식 오류처럼 볼 것만 남는다.
- 만료를 세려면 INFO까지 찾아야 한다.

---

## ADR-L2: 운영에서는 Hibernate의 DB 오류 로거를 끄고, DB 오류는 예외를 받은 자리의 로그로만 남긴다

- 상태: accepted
- 대체하는 루트 ADR: 없음

### 배경

- Hibernate의 `org.hibernate.engine.jdbc.spi.SqlExceptionHelper`는 DB 오류가 나면 예외를 던지기 전에 DB 문구를 ERROR로 남긴다. 같은 이메일의 가입이 겹치면 `Duplicate entry '<이메일>' for key ...`가 로그에 남는다.
- 멱등 키처럼 예외로 이미 처리하는 유니크 제약 경합도 같은 ERROR를 남겨, 운영자가 볼 것이 없는 ERROR가 쌓인다.

### 고려한 대안

- 로그 메시지에서 이메일이나 `Duplicate entry '...'`의 값을 가린다: 볼 것이 없는 ERROR는 그대로 쌓이고, 가리는 정규식이 DB 문구의 형식에 기댄다.
- 가입 전에 잠가 겹친 저장이 제약에 걸리지 않게 한다: 로그를 위해 가입 흐름에 잠금을 더하게 된다.

### 결정 내용

- 운영 프로필에서 이 로거를 끈다. 로컬과 테스트에서는 켜 둔다.
- 처리하지 않은 DB 오류는 지금처럼 예외 처리기나 정기 작업이 예외를 실어 ERROR로 남긴다.

### 근거

- 처리하지 않은 DB 오류의 문구는 던져지는 예외의 원인에도 실린다. 로거를 끈 채 MySQL 오류를 내어 확인했다.

### 결과

- 이메일이 로그로 나가는 길이 막히고, 처리한 경합의 ERROR가 사라진다.
- DB 오류 번호와 SQLState는 따로 찍히지 않는다. DB 문구로 원인을 찾는다.
- 주문·결제·환불·재고 이력의 유니크 제약 경합은 저장 adapter가 DB 원인을 싣지 않은 예외로 바꾼다. 거듭 져 500으로 끝나면 ERROR에 어느 테이블의 제약인지까지만 남고 제약 이름은 남지 않는다.
- DB 예외를 잡아 삼키는 코드를 새로 쓰면 그 오류는 어디에도 남지 않으므로, 삼키는 자리가 로그를 남겨야 한다.
