# 여러 컬럼을 묶은 유일 제약의 컬럼은 길이를 명시한다

- Status: accepted
- Date: 2026-12-01

## Context

길이를 적지 않은 컬럼 넷을 묶은 유일 제약이 utf8mb4에서 InnoDB 키 한도를 넘어, MySQL이 제약을 만들지 않은 채 운영된 적이 있다(→ PR#179).

이 ADR은 그때의 길이 명시 결정(→ PR#179)을 대체한다. 그 결정은 로컬에 `hibernate.hbm2ddl.halt_on_error`를 켰는데, Flyway를 들이며 Hibernate가 DDL을 실행하지 않게 되어 설정이 필요 없어졌다(→ PR#184). 스키마 변경 실패는 Flyway가 부팅을 막아 드러낸다.

## Decision

multi-column `@UniqueConstraint`에 포함되는 String/Enum 컬럼은 `@Column(length=...)`을 명시한다. 합계 바이트가 InnoDB unique key 한도(3072 bytes)를 넘지 않도록 산정한다. 이 규칙은 enum 컬럼의 길이를 적지 않는 결정의 좁은 예외다.

길이 규칙을 정할 때 이미 있던 제약은 한도 안에 드는 것을 확인했으므로 그대로 둔다(→ PR#179). `Order.idempotencyKey`와 `ProcessedEvent`의 `eventId`·`consumerType`이 여기에 든다.

## Consequences

- 제약이 조용히 빠지는 사고를 막는다. `validate`는 유일 제약이 없는 것을 검사하지 않는다.
- 새 제약을 만들 때마다 길이를 계산해야 한다.
- 새 entity에서 뜻이 같은 컬럼은 같은 길이로 맞춘다(→ PR#179).
