# Spec: exception-docs-archunit

- 상태: Draft
- 입력(이 spec의 출처): issue #432와 인터뷰 기록(`interview.md`)
- 변경 포인터: 없음

---

## 배경 (왜)

- `docs/conventions/exception.md`가 ArchUnit과 다르다. application이 `DataIntegrityViolationException`을 다뤄도 된다고 예로 들고, 저장한 뒤 예외를 잡는 방식을 계층을 밝히지 않고 권한다. 이 문서를 따라 usecase에서 잡으면 `ArchitectureRulesTest.integrityViolationIsTranslatedInAdapter`가 실패한다.
- 같은 문서의 도메인 예외 변환 기준과 재시도 소진 문장은 먼저 대체한 ADR(PR#433)과 다르다.
- `docs/adr/README.md`의 "대체를 적는 법"은 나중 결정이 되살린 결정을 새 ADR에 적지 못하게 읽힌다.
- `docs/architecture.md`의 주문 취소 설명이 없는 메서드 `order.cancel()`을 부른다고 적는다.

## 사용자 시나리오 & 테스트

### 시나리오 1 — 개발자가 예외 처리 문서를 따라 코드를 쓴다 (우선순위: P1)

새 usecase를 쓰는 개발자가 `exception.md`를 읽고 유일 제약 위반과 낙관 락 충돌을 어디서 어떻게 다룰지 정한다.

**인수 시나리오(Given/When/Then)**:

1. **Given** 고친 `exception.md`, **When** 유일 제약 위반을 어디서 잡을지 찾는다, **Then** persistence adapter에서 제약 이름으로 가른다고 읽히고 application에서 잡으라는 문장이 없다.
2. **Given** 고친 `exception.md`, **When** 낙관 락 충돌을 usecase가 잡아도 되는지 찾는다, **Then** 잡아도 된다고 읽힌다.

### Edge Cases

- 도메인 예외로 바꾸는 유일 제약(환불 요청 멱등키, 결제 테이블의 유일 제약)은 find-first의 안전망 500에서 빠진다.
- 재고 복구 메시지 소비는 HTTP 요청이 아니라 500 대신 예외가 그대로 전파된다.
- 요청 흐름의 재시도와 주문 만료 배치는 끝내 실패했을 때의 처리가 다르다.

## 범위

- **포함**: `docs/conventions/exception.md`, `docs/adr/README.md`의 한 문장, `docs/architecture.md`의 주문 취소 문장에서 `order.cancel()`이 든 부분.
- **제외**: `src/`, `build.gradle`, ArchUnit 규칙, 기존 ADR, 그 밖의 컨벤션과 루트 문서. 다른 잘못을 발견하면 고치지 않고 사용자에게 알린다.

## 요구사항

### 기능 요구사항

- **FR-001**: `exception.md`의 "예외의 노출 범위" 절은 application과 domain이 무결성 위반(`DataIntegrityViolationException`과 그 하위 타입)을 참조하지 않고 persistence adapter가 제약 이름으로 가른다고 적는다. application이 다뤄도 되는 DAO 추상 예외의 예는 `OptimisticLockingFailureException`이다.
- **FR-002**: 영속성(DB) 예외를 도메인 예외로 바꾸는 기준을 다음 둘 중 하나일 때로 적는다. application이 그 예외에 따라 처리를 달리해야 할 때, 또는 회원에게 답할 사실로 정해 둔 유일 제약 위반일 때다. 정해 둔 유일 제약은 "유일 제약 위반을 도메인 예외로 바꾸는 경우" 절의 표(환불 저장·결제 저장)가 정본이다. "예외의 노출 범위" 절과 이 절이 같은 기준을 말한다. Redis 장애를 바꾸는 규칙은 "Redis 캐시 장애" 절이 정하고 이 기준의 대상이 아니며 그 절은 고치지 않는다.
- **FR-003**: "기본 흐름 — find-first" 절은 도메인 예외로 바꾸지 않은 유일 제약 위반만 안전망 500(`GlobalExceptionHandler`가 `COMMON-500-1`로 답하는 것)으로 간다고 적는다. 적용 경로를 "위 두 조건을 만족하는 경로"(그 절이 이미 적은 짧은 트랜잭션과 드문 충돌)로 이어 회원 가입·주문 생성·장바구니 담기·재고 복구 메시지 소비로 적고, 식별자의 종류는 예로만 둔다. 재고 복구 메시지 소비는 HTTP 요청이 아니라 500 대신 예외를 그대로 전파한다고 적는다. 저장한 뒤 예외를 잡는 방식(try-save-catch)은 persistence adapter에서 하며 잡는 타입은 `DataIntegrityViolationException`이고, 잡은 뒤의 처리는 "유일 제약 위반을 도메인 예외로 바꾸는 경우" 절을 따른다고 적는다.
- **FR-004**: "낙관 락(@Version) 충돌" 절은 요청 흐름의 재시도가 끝내 실패하면 원래 예외를 그대로 올리고 `GlobalExceptionHandler`가 409로 답하며, 주문 만료 배치는 건너뛴다고 적는다.
- **FR-005**: `docs/adr/README.md`의 "대체를 적는 법"에서 "그 줄에 대체됐다고 적힌 결정은 새 ADR에 옮기지 않는다." 뒤에 "나중 결정이 되살렸으면 나중 결정의 내용으로 적는다."를 더한다.
- **FR-006**: `docs/architecture.md`의 주문 취소 설명은 `order.cancel()` 대신 `Order.checkCancellable()` → `Order.planCancellation()` → 환불 의도 생성과 저장 → `Order.applyCancellation()` → 재고 복구의 순서로 적는다. 그 문장의 다른 부분은 바꾸지 않는다.
- **FR-007**: `exception.md`의 다른 절에는 위 요구와 모순되는 문장을 남기지 않는다. 모순은 FR-001~FR-004의 새 문장과 동시에 참일 수 없는 것이다. 그 밖의 잘못과 "도메인 예외의 타입과 상속" 절의 전용 타입 기준, "Redis 캐시 장애" 절은 고치지 않고 사용자에게 알린다. "유일 제약 위반은 500인데 낙관 락 충돌은 409인 이유" 문단도 도메인 예외로 바꾼 유일 제약 위반은 409로 나간다는 사실과 어긋나지 않게 적는다.

## 핵심 엔티티 / 데이터 모델

- 해당 없음. 문서만 바꾸고 데이터·상태 전이·코드를 바꾸지 않는다. 방법론이 요구하는 용어집과 aggregate 경계도 모델을 바꾸지 않아 해당 없음.

## 완료 기준

- **SC-001**: step의 확인 명령에 적은 옛 문구가 `exception.md`에 없고 새 문구가 있다. 문구로 가를 수 없는 두 곳은 reviewer가 문서를 읽고 확인한다. "유일 제약 위반은 500인데 낙관 락 충돌은 409인 이유" 문단이 409로 나가는 경우와 어긋나지 않는 것, 나머지 절에 새 문장과 동시에 참일 수 없는 문장이 없는 것이다.
- **SC-002**: `ArchitectureRulesTest`를 바꾸지 않고 통과한다.
- **SC-003**: 바뀐 파일이 포함 범위와 이 spec 폴더뿐이다.

## 확인 방법

`scenarios.md`에 적는다.

## 제약사항

- 코드와 ArchUnit 규칙을 바꾸지 않는다. 기존 ADR을 고치지 않는다.
- `docs/architecture.md`와 `docs/adr/README.md`는 구현 step에서 고친다. `CLAUDE.md`는 spec-harness 작업 중 루트 문서를 Root Sync에서 한 번에 갱신하라고 하지만, 이 둘은 이 작업이 고치려는 대상이라 사용자가 확인한 이번 작업의 예외로 둔다.

## 가정 (Assumptions)

- 없음

## Clarifications

### Session 2026-12-01
- Q: `docs/architecture.md`를 구현 step에서 고칠지 Root Sync에서 고칠지 → A: 구현 step에서 고친다. 리뷰를 받게 하려는 것이다 (근거: 사용자 확인)
- Q: `docs/adr/README.md`도 구현 step에서 고칠지 → A: 구현 step에서 고친다 (근거: 사용자 확인)
- Q: 도메인 예외로 바꾸는 기준이 Redis 장애도 덮는지 → A: 덮지 않는다. DB 예외로 좁히고 "Redis 캐시 장애" 절이 정한다 (근거: 사용자 확인)
- Q: 재시도를 다 썼을 때의 문장을 어느 쪽에 맞출지 → A: 코드대로 원래 예외를 올린다 (근거: 사용자 확인, ADR PR#433)
