# Step 1 — exception-doc

## 목표

`docs/conventions/exception.md`를 ArchUnit과 확정된 ADR에 맞춘다.

## 관련 문서

- `docs/spec-harness/specs/exception-docs-archunit/spec.md` — FR-001~FR-004, FR-007
- `docs/adr/20261201-pr433-persistence-exception-exposure-boundary.md`
- `docs/adr/20261201-pr433-unique-violation-translation-in-adapter.md`
- `docs/adr/20261201-pr431-unique-violation-find-first.md`
- `src/test/java/com/commerce/architecture/ArchitectureRulesTest.java` — 예외 노출 경계 규칙
- `docs/conventions/optimistic-lock.md` — 낙관 락 충돌의 정본

## 검증 대상

- SCN-001 노출 범위의 예 (FR-001, SC-001)
- SCN-002 바꾸는 기준 (FR-002, SC-001)
- SCN-003 잡는 자리와 타입 (FR-003, SC-001)
- SCN-004 적용 경로 (FR-003)
- SCN-005 재시도 소진 (FR-004, SC-001)
- SCN-008 ArchUnit 통과 (FR-001, SC-002)
- SCN-010 다른 절과의 어긋남 (FR-007, SC-001)

## 구현 지시

1. 위 시나리오를 문서 글로 옮기는 것부터 한다. 시나리오에 적힌 값을 그대로 쓴다.
2. "예외의 노출 범위" 절의 첫 항목: application이 다뤄도 되는 예에서 `DataIntegrityViolationException`을 빼고 `OptimisticLockingFailureException`만 남긴다. application과 domain은 무결성 위반(`DataIntegrityViolationException`과 그 하위 타입)을 참조하지 않고 persistence adapter가 제약 이름으로 가른다고 적는다. 어느 테스트가 막는지는 적지 않는다(`package-structure.md`가 정본이다).
3. 같은 절의 둘째 항목과 "유일 제약 위반을 도메인 예외로 바꾸는 경우" 절의 첫 문단: DB 예외를 도메인 예외로 바꾸는 기준을 둘 중 하나일 때로 같게 적는다. application이 그 예외에 따라 처리를 달리해야 할 때, 또는 "회원에게 답할 사실로 정해 둔 유일 제약 위반"일 때다. 정해 둔 것은 이미 있는 표(환불 저장·결제 저장)가 정본이라고 가리킨다. 두 절 모두 "회원에게 답할 사실로 정해 둔 유일 제약 위반"이라는 문구를 쓴다. "그대로 올려 보내면 되는 경우는 바꾸지 않는다"는 정해 둔 유일 제약 위반이 아닌 경우로 한정한다. Redis 장애를 바꾸는 "Redis 캐시 장애" 절은 이 기준의 대상이 아니므로 고치지 않는다.
4. "기본 흐름 — find-first" 절: 안전망 500(`COMMON-500-1`)으로 가는 것은 도메인 예외로 바꾸지 않은 유일 제약 위반이라고 적는다. "이런 식별자를 쓰는 경로"를 "위 두 조건을 만족하는 경로"(바로 위의 짧은 트랜잭션과 드문 충돌 조건)로 바꾸고 적용 경로를 회원 가입·주문 생성·장바구니 담기·재고 복구 메시지 소비로 고친다. 식별자의 종류는 예로 읽히게 한다. 재고 복구 메시지 소비는 HTTP 요청이 아니라 500 대신 예외를 "그대로 전파"한다고 적는다. 저장한 뒤 예외를 잡는 방식은 "persistence adapter에서 `DataIntegrityViolationException`을 잡"는다고 적고, 잡은 뒤의 처리는 "유일 제약 위반을 도메인 예외로 바꾸는 경우" 절을 따른다고 가리킨다. 이 문장에서 잡는 타입의 예만 바꾸고, 구현에 묶인 타입(`org.hibernate.*`·`org.springframework.orm.*`)을 잡지 않는다는 부분은 그대로 둔다.
5. "낙관 락(@Version) 충돌" 절의 마지막 문장: 요청 흐름에서 끝내 실패하면 "원래 예외를 그대로" 올려 `GlobalExceptionHandler`가 409로 답하고, 주문 만료 배치는 건너뛴다고 고친다.
6. "유일 제약 위반은 500인데 낙관 락 충돌은 409인 이유" 문단: 도메인 예외로 바꾼 유일 제약 위반은 409로 나가므로, 500 쪽을 "도메인 예외로 바꾸지 않은 유일 제약 위반"으로 한정한다.
7. 나머지 절에서 위 2~6의 새 문장과 동시에 참일 수 없는 문장을 고친다. 그 밖의 잘못과 "도메인 예외의 타입과 상속"·"Redis 캐시 장애" 절은 고치지 말고 보고에 적는다.

## 주의사항

- 하지 마라: `src/`와 ArchUnit 규칙, 기존 ADR, 다른 문서를 고치지 마라. 이유: 이 작업의 범위 밖이다.
- 하지 마라: 낙관 락 예외를 application이 다뤄도 된다는 규칙을 지우지 마라. 이유: 지금도 살아 있는 결정이다.
- 하지 마라: 절을 새로 만들거나 설명을 늘리지 마라. 이유: 문장만 고치면 되고 같은 규칙을 두 곳에 적으면 갈라진다.
- 하지 마라: 문서에 `FR-###`·`SCN-###`·`SC-###` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다.

## Acceptance Criteria

AC의 expect 값은 바로 다음 명령의 종료 코드다. 1이면 일치하는 줄이 없어야 하고, 없는 명령은 0이어야 한다. reviewer는 "500인데 409인 이유" 문단과, 나머지 절에 새 문장과 동시에 참일 수 없는 문장이 없는지를 읽고 확인한다.

```bash
# expect: 1
grep -nF 'OptimisticLockingFailureException`·`DataIntegrityViolationException' docs/conventions/exception.md
# expect: 1
grep -nF '횟수를 다 쓰면 회원에게 답해야 하므로' docs/conventions/exception.md
# expect: 1
grep -nF 'DuplicateKeyException' docs/conventions/exception.md
# expect: 1
grep -nF '결제 승인과 이력' docs/conventions/exception.md
# expect: 1
grep -nF '이런 식별자를 쓰는 경로' docs/conventions/exception.md
# expect: 1
grep -nF '안쪽이 그 예외에 따라 처리를 달리해야 할 때만' docs/conventions/exception.md
# expect: 1
grep -nF '안쪽이 그에 따라 처리를 달리하면' docs/conventions/exception.md
grep -nF '무결성 위반(`DataIntegrityViolationException`과 그 하위 타입)' docs/conventions/exception.md
test "$(grep -cF '회원에게 답할 사실로 정해 둔 유일 제약 위반' docs/conventions/exception.md)" -ge 2
grep -nF '위 두 조건을 만족하는 경로' docs/conventions/exception.md
grep -nF '재고 복구 메시지' docs/conventions/exception.md
grep -nF '장바구니 담기' docs/conventions/exception.md
grep -nF '주문 만료 배치' docs/conventions/exception.md
test "$(grep -cF '도메인 예외로 바꾸지 않은 유일 제약 위반' docs/conventions/exception.md)" -ge 2
grep -nF '그대로 전파' docs/conventions/exception.md
grep -nF 'persistence adapter에서 `DataIntegrityViolationException`을 잡' docs/conventions/exception.md
grep -nF '원래 예외를 그대로' docs/conventions/exception.md
test "$(sed -n '/^## Redis 캐시 장애/,/^---$/p' docs/conventions/exception.md)" = "$(git show origin/develop:docs/conventions/exception.md | sed -n '/^## Redis 캐시 장애/,/^---$/p')"
grep -nF 'OptimisticLockingFailureException' docs/conventions/exception.md
git diff --quiet origin/develop -- src build.gradle
./gradlew test --tests '*ArchitectureRulesTest'
```
