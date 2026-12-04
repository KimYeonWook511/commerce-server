# Plan: member-f03-v5

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 입력: `spec.md` (미확정 마커가 해소된 상태). plan은 spec을 바꾸지 않는다 — 충돌이 있으면 Clarify로 되돌아간다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Accepted

---

## Summary

- 가입·로그인·재발급·로그아웃을 F03-v5 계약에 맞춘다. 로그인마다 refresh token을 두고, 겹친 재발급은 하나만 받아들이며, refresh token은 쿠키로만 주고받는다.
- 로그인은 Redis에 로그인마다 키 하나로 두고 재발급은 Lua 한 번으로 교체·보류·끝냄을 정한다. 이메일·이름 다듬기는 member 도메인에 두고, 공통 오류 코드를 계약 이름으로 바꾼다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음. Lua 스크립트는 지금 쓰는 `StringRedisTemplate`으로 돌린다.
- **성능·제약**: Redis 명령 제한 시간 200ms(`docs/adr/20261124-pr391-redis-command-timeout.md`)를 그대로 쓴다.
- **규모·범위**: 해당 없음.
- **미해결 기술 선택**: 없음.

## 원칙 점검

- **위험영역 점검**: 인증·데이터 모델·상태 전이에 닿는다. `spec.md`에 미확정 마커가 없다.
- **트랜잭션**: 가입은 회원 등록 트랜잭션이 커밋된 뒤 Redis에 로그인을 만든다. 트랜잭션 안에서 Redis를 부르지 않는다.
- **예외**: 동시 가입의 유일 제약 위반은 persistence adapter가 제약 이름으로 도메인 예외로 바꾼다(`docs/conventions/exception.md` "유일 제약 위반을 도메인 예외로 바꾸는 경우"). Redis 실패는 adapter가 도메인 예외로 바꾼다.
- **ddd `state-or-time-rule-in-domain`**: 이메일·이름 다듬기와 형식은 member 도메인에 둔다. 7일은 같은 시각으로 맞춘 Redis TTL과 refresh token `exp`가 세고(`data-model.md` "상태 전이") 앱 코드가 판정하지 않는다.
- **ddd `invariants-at-factory`**: `Member.createUser`가 값 객체를 받아 다듬은 값만 저장한다.
- **규칙과 다른 점** (아래 "Root Sync 목록"에서 규칙 문서에 더한다. 동작은 `architecture.md` "예외 및 실패 처리")
  - 가입의 로그인 저장소 장애: `docs/conventions/exception.md` "Redis 캐시 장애"는 대신할 경로가 없는 장애를 잡지 않고 503으로 답하게 한다. 가입은 계약이 `MEMBER_CREATED_WITHOUT_LOGIN`(500)을 정해 usecase가 잡아 바꾸고, adapter WARN과 처리기 ERROR가 함께 남는다. `docs/conventions/logging.md` "처리 위치"에 없는 갈래다.
  - 토큰 검증 실패 로그: 필터·재발급·로그아웃의 토큰 검증 실패는 원인마다 JWT 검증기(infrastructure)가 WARN 하나로 남긴다. 필터의 401은 예외 처리기에 닿지 않고, 로그아웃은 실패를 삼키며, 응답 코드로는 원인을 가를 수 없기 때문이다. `logging.md`의 "처리 위치", "레이어별 로그 정책"의 Infrastructure 칸, 일상 401은 남기지 않는다는 "4xx"와 "로그 레벨 기준"의 WARN 줄, "Stack trace 포함 정책"의 운영 주목 4xx 필드(`code`·`memberId`를 싣지 않는다)와 다르다.
  - 재사용으로 끝낸 로그인: 응답은 401 거부지만 재발급 usecase(application)가 WARN 하나에 `memberId`·로그인 번호·지난 시간을 남긴다. 응답으로는 다른 거부와 가를 수 없어, 이미 재발급으로 바뀐 refresh token으로 재발급이 와서 그 로그인을 끝냈다는 것은 이 WARN으로만 안다. `logging.md`의 "처리 위치", "레이어별 로그 정책"의 Application 칸, "4xx"와 "로그 레벨 기준"의 WARN 줄, "Stack trace 포함 정책"의 운영 주목 4xx 필드(`code`를 싣지 않는다)와 다르다.
  - 5xx 로그 필드: `logging.md` "Stack trace 포함 정책"은 5xx에 `code`를 남기게 한다. 응답 코드가 `INTERNAL_ERROR` 하나로 모이므로 enum 상수 이름을 남긴다.

## 구조 결정

- member 도메인: 이메일·이름 다듬기와 형식 판정, 동시 가입의 유일 제약 변환.
- auth: 로그인 저장 port를 `LoginStore`로 바꾸고, refresh token에 로그인 번호와 토큰 번호를 싣고, 로그아웃을 더한다.
- common: 공통 오류 코드 이름, 인증 필터의 401 코드, CORS 필터, `Clock` bean.
- 상세는 `architecture.md`.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md` — 흐름, 오류 코드, 쿠키, CORS, 필터, 테스트 주입
- [x] `data-model.md` — 회원 다듬기, 로그인 상태 전이, refresh token
- [x] `db-schema.md` — 변경 없음
- [x] `api-spec.md` — 인증 엔드포인트와 오류 코드 변경
- [x] `adr.md` — 채택한 설계 결정과 대체하는 루트 ADR
- [ ] `research.md` — 해당 없음

## Root Sync 목록

- `docs/api-spec.md`: "인증"과 공통 오류 코드.
- `docs/db-schema.md`: `tbl_member`의 저장값이 다듬은 값.
- `docs/architecture.md`: auth, 필터 순서(재발급 시각 필터, CORS), Redis 로그인 저장, `common/time`의 `Clock` bean.
- `docs/conventions/exception.md`
  - "공통 처리를 먼저 고른다"의 목록.
  - "기본 흐름 — find-first"의 적용처에서 회원 가입을 빼고, `COMMON-500-1` 표기를 상수 이름으로.
  - "유일 제약 위반을 도메인 예외로 바꾸는 경우"의 표와 머리말에 회원 가입.
  - "GlobalExceptionHandler 안전망"의 `COMMON-500-*` 표기를 상수 이름으로.
  - "Redis 캐시 장애"에 "계약이 다른 응답을 정한 경로는 잡아 그 응답으로 바꾼다" 갈래와, 같은 절의 로그 목록에 그때의 로그(adapter WARN과 처리기 ERROR).
- `docs/conventions/logging.md`
  - "처리 위치"와 "레이어별 로그 정책"에 위 "규칙과 다른 점"의 가입 갈래, 토큰 검증 실패 WARN(Infrastructure), 재사용으로 끝낸 로그인 WARN(Application).
  - "4xx"와 "로그 레벨 기준"의 WARN 줄, "Stack trace 포함 정책"의 운영 주목 4xx 줄에 토큰 검증 실패 WARN과 재사용으로 끝낸 로그인 WARN과 그 필드.
  - "Stack trace 포함 정책"의 5xx 남길 필드를 `code` 대신 enum 상수 이름으로.
  - "레이어별 로그 정책"의 refresh token 조회 실패 예시.
- `docs/conventions/package-structure.md` "캐시(Redis 등) — port와 구현": 정본이 Redis인 저장소(로그인 저장소)는 장애를 캐시 미스로 보지 않고 port 예외로 바꾼다는 것과 `exception.md` "Redis 캐시 장애"를 가리키는 줄.
- `docs/conventions/package-structure.md` "infrastructure — 외부 대상으로 나눈다": "기술 예외를 도메인 예외로 바꾸는 일은 `persistence/` adapter에서만 한다"를, 캐시 adapter가 장애를 port 예외로 바꾸는 것(같은 문서 "캐시(Redis 등)")과 함께 서게 고친다.
- 루트 ADR: `adr.md`의 "대체하는 루트 ADR"대로.

## Phase 구성 *(필수)*

공통 오류 코드 변경은 모든 API의 응답과 많은 테스트를 바꾸고 회원 흐름과 따로 검증할 수 있어 먼저 끊는다.

- **`1-error-codes`**: `architecture.md` "오류 코드" 표의 phase 1 행을 바꾸고 서버 오류의 로그에 enum 상수 이름을 남긴다. 이 phase 끝에 "P-SCN-001이 통과하고, 응답 코드 문자열 말고는 상태 코드와 흐름이 그대로다"가 검증된다.
- **`2-member-auth`**: phase 2 행의 오류 코드, 회원 다듬기, 로그인 저장소, 가입·로그인·재발급·로그아웃, 쿠키, CORS. 이 phase 끝에 "`verification.md`의 서버 확인이 모두 통과한다"가 검증된다.

## 복잡도·예외 기록

| 위반 항목 | 왜 필요한가 | 더 단순한 대안을 왜 못 쓰는가 |
| --- | --- | --- |
| 로그인 전이 규칙(교체, 10초 판정, 끝내기)을 도메인 객체가 아니라 `LoginStore`의 Lua에 둔다 | 비교와 교체·삭제가 Redis 명령 하나여야 겹친 재발급과 로그아웃의 결과가 하나로 정해진다 | 도메인 객체로 읽고 판정한 뒤 쓰면 읽기와 쓰기 사이에 다른 요청이 끼어든다. port 메서드 이름이 전이를 드러내고, 규칙은 실제 Redis 통합·동시성 테스트로 확인한다 |
