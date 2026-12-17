# Step 1 — idempotency-key-binary-collation

## 목표

주문·결제·환불의 `idempotency_key` 컬럼을 바이트 그대로 비교하는 `utf8mb4_0900_bin`으로 바꾸는 Flyway 스크립트를 더하고, 기존 행이 있는 스키마와 빈 데이터베이스 모두에 적용되는지 실제 MySQL로 확인한다.

## 관련 문서

- `docs/spec-harness/specs/idempotency-key-case-sensitive/spec.md`
- `docs/spec-harness/specs/idempotency-key-case-sensitive/scenarios.md`
- `docs/spec-harness/specs/idempotency-key-case-sensitive/db-schema.md` — 세 컬럼의 지금 정의와 바뀐 뒤 정의
- `docs/conventions/persistence.md`
- `docs/conventions/testing.md`
- `src/main/resources/db/migration/V1__init.sql`, `src/main/resources/db/migration/V12__create_payment_and_refund.sql`, `src/main/resources/db/migration/V19__add_refund_member_key_and_pg_cancel_columns.sql`, `src/main/resources/db/migration/V20__add_refund_retry_columns.sql`
- `src/test/java/com/commerce/payment/infrastructure/persistence/RefundMemberKeyMigrationIntegrationTest.java` — 직전 버전에 행을 심고 마이그레이션을 적용해 확인하는 기존 방식

## 검증 대상

- SCN-005 마이그레이션 뒤 세 테이블이 대소문자만 다른 키를 받고 같은 키는 거절한다 (FR-005, SC-002)
- SCN-006 기존 행이 있는 스키마에 마이그레이션이 적용된다 (FR-005, SC-002)
- SCN-007 빈 데이터베이스에 처음부터 적용해도 같은 스키마가 된다 (FR-005, SC-002)
- 기존 동작 유지: 지금 통합 테스트가 모두 통과한다

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 키 값(`abcDEF`·`abcdef`)과 경계를 그대로 쓴다.
2. `src/main/resources/db/migration/V21__make_idempotency_keys_case_sensitive.sql`을 더한다. `tbl_order`·`tbl_payment`·`tbl_refund`의 `idempotency_key`를 `MODIFY`로 다시 정의하되 `db-schema.md`의 "지금 정의"(타입·길이·NULL 허용·기본값)를 그대로 옮기고 `CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin`만 더한다. 스크립트 머리 주석에는 왜 바이트 비교인지와, 이 변경이 테이블을 복사하며 쓰기를 막지만 배포가 앱을 내린 뒤 적용해 기다리는 요청이 없다는 것을 짧게 적는다.
3. 마이그레이션 통합 테스트는 다른 통합 테스트와 별도의 MySQL 컨테이너에서, 직전 버전(V20)까지 적용한 상태에 세 테이블의 행을 하나씩 심은 뒤 이 스크립트를 적용해 확인한다.
   - 기존 행과 그 키 값이 남는다.
   - 세 컬럼의 비교 방식이 `utf8mb4_0900_bin`이고, 컬럼 타입·NULL 허용이 적용 전과 같다.
   - 네 유일 제약(`uk_order_member_idempotency`·`uk_payment_member_idempotency`·`uk_refund_payment_idempotency`·`uk_refund_member_idempotency`)의 컬럼 구성이 그대로다.
   - 같은 회원의 대소문자만 다른 키 행은 들어가고 같은 키 행은 유일 제약 위반으로 거절된다. 환불은 회원 취소 환불(회원 번호를 채운 행)로 확인한다.
4. 빈 데이터베이스에 처음부터 모두 적용해도 세 컬럼이 `utf8mb4_0900_bin`인지 확인한다.
5. 엔티티(`Order`·`Payment`·`Refund`)는 바꾸지 않는다.
6. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/idempotency-key-case-sensitive/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 이미 적용된 V 스크립트를 고치는 것. 이유: Flyway가 checksum으로 거부해 운영 기동이 실패한다.
- 하지 마라: `MODIFY`에서 NULL 허용·기본값·길이를 빠뜨리는 것. 이유: `MODIFY`는 컬럼 정의 전체를 바꿔 빠진 속성이 조용히 기본값으로 바뀐다. 주문의 키는 NULL을 허용해야 멱등 키 없이 만든 기존 주문이 남는다.
- 하지 마라: `utf8mb4_bin`을 쓰는 것. 이유: 끝 공백을 무시하고 비교해 Redis 키·Java 비교와 어긋난다.
- 하지 마라: 엔티티에 `columnDefinition`으로 비교 방식을 적는 것. 이유: `docs/conventions/persistence.md`가 SQL을 엔티티에 적지 않게 하고, `ddl-auto: validate`는 비교 방식을 보지 않아 적지 않아도 부팅이 깨지지 않는다.
- 하지 마라: `pg_idempotency_key`·`payment_number`·`refund_key`의 비교 방식을 바꾸는 것. 이유: 이 작업의 범위가 아니다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다.
- 하지 마라: `docs/`의 루트 문서(`architecture.md`, `api-spec.md`, `db-schema.md`, `conventions/`, `adr/`)를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
```
