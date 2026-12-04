# Step 5 — cors

## 목표

웹 origin에서 온 요청이 `Authorization` 헤더와 쿠키를 실어도 허용되고, 목록 밖 Origin의 요청은 처리되지 않게 한다.

## 관련 문서

- `docs/spec-harness/implementations/member-f03-v5/architecture.md` — "변경 대상"의 `common/web` 행, "CORS"
- `docs/spec-harness/implementations/member-f03-v5/spec.md` — "가정"의 웹 origin
- `docs/spec-harness/implementations/member-f03-v5/upstream/contract.md` — 요청 규칙
- `docs/spec-harness/implementations/member-f03-v5/verification.md` — 아래 검증 대상의 확인 방법
- `docs/conventions/package-structure.md`, `docs/conventions/testing.md`
- `src/main/java/com/commerce/common/security/filter/TokenAuthenticationFilterConfig.java` — 인증 필터 순서
- `src/main/resources/application.yml`과 프로필별 설정

## 검증 대상

- P-SCN-006 웹 origin에서 온 preflight(`OPTIONS`)와 요청은 `Authorization` 헤더와 쿠키를 실어도 허용되고 401 응답에도 CORS 헤더가 있다. 목록 밖 Origin을 단 요청은 처리하지 않고 403이다. 목록 밖 Origin으로 보낸 로그아웃 뒤에도 같은 쿠키로 재발급된다. 모두 필터 체인을 거치는 API 통합 (F03-FR-006)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 한다. 시나리오에 적힌 경우를 그대로 쓰고, 필터 체인을 거치는 API 통합으로 확인한다.
2. `common/web`이 Spring `CorsFilter`를 `TokenAuthenticationFilter`보다 앞(`HIGHEST_PRECEDENCE + 25`)에 등록한다. 허용 규칙은 `architecture.md` "CORS"를 따른다.
3. 허용 origin은 `cors.allowed-origins` 목록으로 읽는다. 운영 프로필은 `https://kyw511.ddns.net`, 로컬 프로필은 `http://localhost:5173`이다(`spec.md` "가정"). 테스트 프로필은 테스트가 쓰는 origin을 둔다.
4. 구현 중 이 문서와 설계 문서에 없는 예외를 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/member-f03-v5/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: origin에 `*`나 패턴을 쓰지 마라. 이유: credentials를 허용하므로 다른 origin의 페이지가 쿠키를 실어 재발급·로그아웃을 부를 수 있다.
- 하지 마라: 목록 밖 Origin의 403을 계약의 `FORBIDDEN` 본문으로 바꾸지 마라. 이유: `architecture.md` "CORS"가 Spring 기본의 본문 없는 응답으로 정했다.
- 하지 마라: `Origin`이 없는 요청을 막지 마라. 이유: CORS 대상이 아니다.
- 하지 마라: 루트 문서와 `upstream/`을 고치지 마라. 이유: 루트 문서는 Root Sync에서 한 번에 고치고, `upstream/`은 읽기만 한다.
- 하지 마라: `docs/conventions/exception.md` "공통 처리를 먼저 고른다"가 멈추고 물으라고 한 예외(돈이 오가는 흐름, `docs/conventions/spec-constitution.md`의 위험영역 넷, 기능 spec·계약과 부딪힘, 돈·데이터·권한에 피해가 남음)를 공통 처리로 두지 마라. 이유: 사용자 확인이 필요하다. `blocked`로 끝낸다.
- 하지 마라: 코드·테스트 이름·주석에 `FR-###`·`SCN-###` 같은 식별자를 남기지 마라. 이유: spec이 `_archive`로 옮겨지면 뜻을 잃는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
```
