# Step 1 — member-normalization

## 목표

회원의 이메일·이름을 member 도메인에서 다듬고 형식을 판정해, 다듬은 값만 저장되게 한다. 동시 가입의 유일 제약 위반을 이미 가입된 이메일로 답하게 한다.

## 관련 문서

- `docs/spec-harness/implementations/member-f03-v5/data-model.md` — "회원"
- `docs/spec-harness/implementations/member-f03-v5/architecture.md` — "변경 대상"의 `member/domain`·`member/infrastructure/persistence` 행, "가입"의 회원 등록 단계, "요청 검증", "예외 및 실패 처리"의 "동시 가입"
- `docs/spec-harness/implementations/member-f03-v5/adr.md` — 유일 제약 위반 변환
- `docs/spec-harness/implementations/member-f03-v5/upstream/contract.md` — "입력 제약"
- `docs/conventions/exception.md` — "유일 제약 위반을 도메인 예외로 바꾸는 경우", "도메인 예외의 타입과 상속"
- `docs/conventions/package-structure.md`, `docs/conventions/testing.md`, `docs/conventions/logging.md` — "민감 정보 마스킹"
- `src/main/java/com/commerce/member/` — `Member`, `MemberErrorCode`, `RegisterMemberService`, `MemberRepositoryAdapter`
- `src/main/java/com/commerce/auth/application/usecase/AuthSignUpUseCase.java` — 지금 `Member.createUser`를 거치는 가입 흐름

## 검증 대상

- F03-SCN-005 이메일·이름 다듬기와 형식 판정의 경계값: 형식 아님, ASCII 아닌 글자, 가운데 공백, `@` 뒤 점 없음, 51자 이메일, 빈 이름·공백뿐인 이름·13자 이름은 거부. 앞뒤 공백을 떼면 50자인 이메일과 12자인 이름은 통과 (F03-FR-003). 이 step은 단위 부분이다
- F03-SCN-004의 바탕: persistence adapter가 `uk_member_email` 위반만 `EMAIL_ALREADY_REGISTERED`로 바꾸고, 다른 무결성 위반은 그대로 올린다 (F03-FR-002). 동시 가입 자체는 step 3이 확인한다
- 기존 동작 유지: 가입·로그인이 지금처럼 동작한다. 저장되는 이메일·이름만 다듬은 값이다

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 한다. 시나리오에 적힌 값과 경계를 그대로 쓴다. adapter 변환은 실제 MySQL에서 확인한다.
2. 값 객체 `MemberEmail`·`MemberUsername`을 member 도메인에 둔다. 다듬기·형식·길이는 `data-model.md` "회원" 표를 따른다. 내놓는 함수(다듬기, 예외 없는 판정, 받은 값을 다듬은 뒤 판정을 통과하면 만드는 팩토리)와 팩토리가 던지는 예외는 `data-model.md` "회원"의 표 아래 문단대로 한다. `MemberUsername`도 같은 모양이다.
3. 비밀번호 길이 판정(8~20자, 공백도 센다)을 member 도메인 한 곳에 둔다. 저장하지 않으므로 엔티티 필드가 아니라 판정 함수다.
4. `Member.createUser`는 문자열 대신 두 값 객체를 받는다. `MemberRepository`·`FindMemberService`의 이메일 조회는 `MemberEmail`을 받는다. 가입 흐름은 다듬은 이메일로 먼저 찾고 저장한다.
5. `MemberErrorCode.DUPLICATE_EMAIL`은 상수 이름을 그대로 두고 응답 코드만 `EMAIL_ALREADY_REGISTERED`로 바꾼다.
6. `MemberRepositoryAdapter`가 저장 중 `DataIntegrityViolationException`의 제약 이름이 `uk_member_email`이면 `MemberException(DUPLICATE_EMAIL)`로 바꾸고, 아니면 그대로 올린다. 제약 이름을 꺼내는 방법은 `docs/conventions/exception.md`의 그 절을 따른다.
7. 구현 중 이 문서와 설계 문서에 없는 예외를 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/member-f03-v5/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: `String.trim()`·`toLowerCase()`를 쓰지 마라. 이유: 앞의 것은 제어 문자까지 떼고 뒤의 것은 ASCII 밖 글자도 바꿔 `data-model.md`의 다듬기와 다르다.
- 하지 마라: 다듬기·형식·비밀번호 길이 판정을 member 도메인 밖에서 다시 만들지 마라. 이유: 두 곳이 갈라지면 같은 입력이 경로마다 다르게 판정된다.
- 하지 마라: 비밀번호를 다듬지 마라. 이유: 기능 spec이 비밀번호의 공백도 그대로 센다.
- 하지 마라: Flyway 마이그레이션을 더하지 마라. 이유: 운영 데이터가 없어 이미 저장된 값을 다듬지 않는다(`spec.md` "가정").
- 하지 마라: 응답 모양·쿠키·토큰을 바꾸지 마라. 이유: step 3이 가입·로그인과 함께 바꾼다.
- 하지 마라: 루트 문서와 `upstream/`을 고치지 마라. 이유: 루트 문서는 Root Sync에서 한 번에 고치고, `upstream/`은 읽기만 한다.
- 하지 마라: `docs/conventions/exception.md` "공통 처리를 먼저 고른다"가 멈추고 물으라고 한 예외(돈이 오가는 흐름, `docs/conventions/spec-constitution.md`의 위험영역 넷, 기능 spec·계약과 부딪힘, 돈·데이터·권한에 피해가 남음)를 공통 처리로 두지 마라. 이유: 사용자 확인이 필요하다. `blocked`로 끝낸다.
- 하지 마라: 코드·테스트 이름·주석에 `FR-###`·`SCN-###` 같은 식별자를 남기지 마라. 이유: spec이 `_archive`로 옮겨지면 뜻을 잃는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
```
