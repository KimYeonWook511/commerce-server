# enum 필드는 `@JdbcTypeCode(SqlTypes.VARCHAR)`로 매핑하고 유일 제약에 묶인 것만 길이를 적는다

- Status: accepted
- Date: 2026-12-01

## Context

Hibernate 6의 MySQL dialect는 `@Enumerated(EnumType.STRING)`을 MySQL `ENUM` 컬럼으로 매핑한다. 그러면 INSERT에서 컬럼을 빠뜨려도 첫 번째 값이 조용히 들어가, `VARCHAR`였다면 `NOT NULL` 위반으로 드러났을 결함이 묻힌다. 스키마 검증(`ddl-auto: validate`)도 enum과 varchar의 차이를 잡지 못한다.

이 ADR은 enum 매핑 결정(→ PR#155)을 대체한다. 그 결정은 모든 enum 컬럼의 길이를 적지 않았는데, 여러 컬럼을 묶은 유일 제약에서는 기본 길이가 InnoDB 키 한도를 넘길 수 있어 예외가 생겼다(→ PR#179).

## Decision

모든 entity의 `@Enumerated(EnumType.STRING)` 필드에 `@JdbcTypeCode(SqlTypes.VARCHAR)`를 함께 부착한다. 컬럼 길이는 명시하지 않고 Hibernate 기본값(VARCHAR(255))을 사용하되, 여러 컬럼을 묶은 유일 제약에 들어가는 enum 컬럼은 길이를 명시한다. 길이 규칙 전부터 있던 `ProcessedEvent.consumerType`은 한도 안이라 그대로 둔다(→ PR#179). 신규로 추가되는 entity의 `@Enumerated(EnumType.STRING)` 필드도 동일 패턴을 따른다.

## Consequences

- 컬럼을 빠뜨린 INSERT가 `NOT NULL` 위반으로 드러난다. 테스트(H2)와 운영(MySQL)의 동작도 같아진다.
- Hibernate 전용 애너테이션에 기댄다. `columnDefinition`은 SQL을 직접 적어 dialect에 묶이므로 쓰지 않는다.
- 빠뜨려도 부팅이나 스키마 검증에서 드러나지 않으므로 리뷰에서 확인한다. 테스트 지원 entity도 따른다.
