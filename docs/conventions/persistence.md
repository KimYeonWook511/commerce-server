# 영속성 컨벤션

JPA로 DB를 다룰 때 따르는 규칙이다. 세 규칙이 서로의 빈틈을 막는다. 스키마 검증(3장)이 잡지 못하는 것을 enum 매핑(1장)과 unique 컬럼 길이(2장)가 막는다.

---

## 1. enum 매핑 — `@JdbcTypeCode(SqlTypes.VARCHAR)`

`@Enumerated(EnumType.STRING)` 필드에는 `@JdbcTypeCode(SqlTypes.VARCHAR)`를 함께 붙인다.

```java
@Enumerated(EnumType.STRING)
@JdbcTypeCode(SqlTypes.VARCHAR)
private PaymentStatus status;
```

Hibernate 6의 MySQL dialect는 enum 문자열을 MySQL `ENUM` 컬럼으로 매핑한다. 그러면 INSERT에서 컬럼을 빠뜨려도 MySQL이 enum의 첫 값을 조용히 넣고 기존 행도 자동으로 채운다. VARCHAR였다면 `NOT NULL` 위반으로 바로 드러났을 결함이 숨는다. `@JdbcTypeCode`로 VARCHAR 매핑을 강제해 이를 막는다.

- `columnDefinition="varchar(N)"`은 쓰지 않는다. SQL을 직접 적는 방식이라 dialect에 묶인다. `@JdbcTypeCode`는 dialect와 무관하다.
- enum 컬럼 길이는 적지 않는다(Hibernate 기본값 `VARCHAR(255)`). 코드 상수만 저장하므로 길이 검증이 의미 없다. 단 여러 컬럼을 묶은 unique 제약에 들어가는 enum 컬럼은 2장을 따른다.
- enum 값에 DB CHECK 제약을 두지 않는다.

---

## 2. 여러 컬럼을 묶은 unique 제약 — `@Column(length=...)` 명시

여러 컬럼을 묶은 `@UniqueConstraint`에 들어가는 `String`·`Enum` 컬럼은 `length`를 적는다. 묶인 컬럼의 바이트 합이 InnoDB unique key 한도(3072바이트)를 넘지 않게 잡는다.

길이를 적지 않으면 `VARCHAR(255)`로 만들어진다. utf8mb4는 한 글자가 최대 4바이트라 여러 컬럼을 묶으면 합이 쉽게 3072를 넘는다. MySQL이 제약 생성을 거부해도 Hibernate 기본 처리는 경고 로그만 남기고 부팅을 계속해서, unique 제약이 빠진 채 운영될 수 있다.

---

## 3. 스키마 마이그레이션 — Flyway + `ddl-auto: validate`

DB 스키마 변경은 Flyway 마이그레이션 스크립트로 관리한다.

- 위치: `src/main/resources/db/migration/`
- 이름: `V{번호}__{snake_case_설명}.sql`
- 엔티티(`@Entity`)를 바꾸는 PR은 같은 PR에 대응하는 V 스크립트를 넣는다. local·prod 프로필은 `ddl-auto: validate`라 빠뜨리면 부팅이 실패한다.
- 이미 적용된 V 스크립트는 고치지 않고 새 V 스크립트로 보정한다. Flyway가 checksum으로 변경을 거부한다.

`ddl-auto: update`는 일부 변경을 빠뜨리고 실패를 경고 로그로만 남겨, 코드와 스키마가 조용히 어긋난다. `validate`는 엔티티와 실제 스키마의 컬럼·타입 불일치를 부팅 실패로 드러낸다.

다만 `validate`는 unique 제약·인덱스가 빠진 것은 검사하지 않고 enum과 varchar의 차이도 비교하지 않는다. 그래서 2장과 1장의 코드 규칙으로 막는다.

---

## 4. unique 위반 처리

unique 제약이 걸린 작업은 먼저 조회해서 분기하고(find-first), unique 위반 예외는 안전망에 맡긴다. 적용 조건과 예외 처리 방식은 [exception.md](exception.md)가 정본이다. 낙관 락(@Version) 충돌은 [optimistic-lock.md](optimistic-lock.md)를 따른다.
