# Step 3 — rule-docs-order-contention

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

이번 phase가 바꾼 주문 생성의 경합 처리와, 이번 spec이 정한 포기·장바구니 빼기의 락 방식을 저장소 규칙 문서에 반영한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-order-creation/spec.md` — 이번 범위, 플랫폼 요구, Edge Cases, Clarifications
- `docs/spec-harness/implementations/F07-v7-order-creation/verification.md` — 시나리오마다 확인하는 방법, 늦게 반영되는 결과를 기다리는 시간
- `docs/spec-harness/implementations/F07-v7-order-creation/upstream/scenarios.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/contract.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/openapi.yaml` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F07-v7-order-creation/plan.md` — '원칙 점검'의 '고칠 규칙 문서'(정본 목록)
- `docs/spec-harness/implementations/F07-v7-order-creation/adr.md` — ADR-L3(장바구니 빼기의 비관적 락), ADR-L5(다시 판정과 유일 제약 위반)
- `docs/conventions/exception.md`, `docs/conventions/optimistic-lock.md`, `docs/conventions/package-structure.md`, `docs/conventions/testing.md` — 고칠 문서
- `CLAUDE.md` — '문서 작성'

## 검증 대상

- 기존 동작 유지. 코드는 바꾸지 않는다
- 규칙 문서가 이번 spec의 결정과 같은 말을 한다: 주문 생성과 기존 주문 포기도 경합에 지면 처음부터 다시 판정한다, 주문 테이블의 두 유일 제약 위반은 `DuplicateOrderAttemptException`이다, 재고·장바구니 차감은 비관적 락이다 (ADR-L3, ADR-L5)

## 구현 지시

1. `docs/spec-harness/implementations/F07-v7-order-creation/plan.md` '고칠 규칙 문서'의 목록대로 고친다. 절 이름은 그 목록에 있다.
2. 두 문서(`exception.md`·`optimistic-lock.md`) 전체에서 "결제 API와 주문 취소"·"결제 API·주문 취소"를 열거한 문장을 찾아 주문 생성과 기존 주문 포기를 함께 적는다. 문장이 길어지면 열거를 '이 흐름들'처럼 정본 한 곳을 가리키게 줄인다.
3. 지우는 Redis 주문 멱등 클래스(`OrderIdempotencyStore`·`RedisOrderIdempotencyStore`·`OrderIdempotencyStoreUnavailableException`·`RedisOrderIdempotencyStoreTest`)를 예로 든 곳과, 이름 없이 "멱등 선점 저장소"·"Redis 멱등 저장소"로 가리킨 곳을 모두 찾는다. 같은 성격의 클래스가 지금 코드에 있으면 그것으로 바꾸고(예외 위치 표는 `SlackWebhookException` 같은 인프라 기술 예외, 어댑터 단위 테스트 예는 `RedisLoginStoreTest`), 없으면 예만 지우고 규칙 문장은 남긴다.
4. 고친 문장은 규칙 자체를 적고, 이 spec이나 PR을 근거로 들지 않는다.

## 주의사항

- 하지 마라: 결제사 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F07-v7-order-creation/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌이나 유일 제약 위반을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다. 다시 판정은 트랜잭션 밖 usecase의 `ContentionRetry`가 한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: application 계층에서 `jakarta.persistence` 예외를 참조하거나 서비스에서 `EntityManager.flush()`를 직접 부르는 것. 이유: `docs/conventions/exception.md` '예외의 노출 범위'와 `docs/conventions/package-structure.md`. 먼저 DB에 써야 하는 저장은 저장 port의 `saveChecked`로 한다.
- 하지 마라: `docs/spec-harness/implementations/F07-v7-order-creation/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API를 부르거나 `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 주문·결제는 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 규칙 문서에 spec ID(`ADR-L…`, `F07-…`)나 이 구현 spec 경로를 적는 것. 이유: spec은 `_archive`로 옮겨지고 규칙 문서는 그 자체로 읽혀야 한다.
- 하지 마라: 예를 성격이 다른 클래스로 바꿔 같은 절의 다른 규칙과 어긋나게 하는 것. 이유: 예를 들어 캐시가 죽으면 DB로 물러나는 예로 `LoginStore`를 들면, 정본이 Redis라 port 예외로 바꾼다는 같은 절의 문장과 부딪힌다.
- 하지 마라: 목록에 없는 규칙을 새로 만들거나 기존 규칙을 넓히는 것. 이유: 이번 결정이 바꾸는 문장만 고친다.

## Acceptance Criteria

```bash
# expect: 1
grep -rqE "OrderIdempotencyStore|RedisOrderIdempotencyStore" docs/conventions
# expect: 1
grep -rqE "멱등 선점 저장소|Redis 멱등 저장소" docs/conventions
grep -q "DuplicateOrderAttemptException" docs/conventions/exception.md
grep -q "기존 주문 포기" docs/conventions/exception.md
grep -q "기존 주문 포기" docs/conventions/optimistic-lock.md
# expect: 1
grep -qF "차감) | 낙관 락 + retry" docs/conventions/optimistic-lock.md
grep -q "uk_order_in_progress_member" docs/conventions/exception.md
./gradlew test
```
