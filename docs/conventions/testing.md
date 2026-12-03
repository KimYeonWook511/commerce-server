# 테스트 컨벤션

## 기본 원칙

- 기능을 더하거나 동작을 바꾸면 그 테스트를 함께 쓰거나 고친다.
- 비즈니스 로직은 단위 테스트로 덮고, 통합 테스트는 단위 테스트로 확인할 수 없는 인프라 연계의 핵심 경로만 쓴다. 통합 테스트는 느리고 비싸다.
- `@SpringBootTest`처럼 전체 컨텍스트를 띄우는 테스트보다 목적에 맞는 슬라이스·단위 테스트를 쓴다.
- 시스템 테스트(E2E)와 부하 테스트는 테스트 코드로 하지 않는다(맨 아래 "시스템·부하 테스트").

| 종류 | 도구 | 특징 |
|---|---|---|
| 단위 테스트 | JUnit5, Mockito | 외부 의존성 없음, 가장 빠름 |
| 슬라이스 테스트 | `@WebMvcTest`, `@DataJpaTest` | 특정 레이어 빈만 로드, 중간 속도 |
| 통합 테스트 | Testcontainers | 실제 외부 시스템 연동, 가장 느림 |

---

## 테스트 패키지 구조

테스트 패키지는 운영 코드의 패키지 구조를 그대로 따른다(`application/{usecase,service}`, `infrastructure/{persistence,cache,...}` 등). 아래는 구조 예시이고 실제 클래스 목록은 코드가 정본이다.

```
src/test/java/
└── com/commerce/
    ├── support/                                          ← 공통 인프라
    │   ├── TestcontainersSupport.java                    ← 컨테이너 싱글턴 관리
    │   ├── PersistenceTestSupport.java                   ← 도메인별 cleanup 계약 (interface)
    │   ├── PersistenceCleanupTestSupport.java            ← FK 순서대로 정렬 후 일괄 삭제
    │   └── CleanupOrder.java                             ← FK 안전 삭제 순서 (enum)
    │
    ├── architecture/                                     ← 구조 규칙 검증 (도메인 무관, 전체 검사)
    │   └── ArchitectureRulesTest.java                    ← ArchUnit (규칙 상세는 architecture.md)
    │
    └── order/
        ├── domain/
        │   └── OrderTest.java                            ← 단위 테스트
        ├── application/
        │   ├── usecase/                                  ← orchestrator(흐름/정책) 테스트
        │   │   ├── CreateOrderUseCaseTest.java            ← 단위 (흐름·정책)
        │   │   └── CreateOrderUseCaseIntegrationTest.java ← 통합
        │   └── service/                                  ← tx 단위작업 테스트
        │       └── CreateOrderServiceTest.java            ← 단위
        ├── presentation/
        │   └── OrderControllerTest.java                  ← 슬라이스 테스트
        └── infrastructure/
            ├── persistence/
            │   ├── support/
            │   │   └── OrderPersistenceTestSupport.java  ← 도메인별 삭제 + 테스트 데이터 헬퍼
            │   └── OrderRepositoryJpaAdapterTest.java    ← 슬라이스 or 통합 테스트
            └── cache/
                └── RedisOrderIdempotencyStoreTest.java   ← 단위 테스트
```

---

## 레이어별 테스트 전략

### Domain — 단위 테스트

- Mock 없이 순수 자바 객체만 쓰고 도메인 로직 자체를 검증한다.
- 가장 빠르고 가장 많아야 한다.

### Application — 단위 테스트 + 통합 테스트

**단위 테스트 (Mockito)**: Repository·Port 같은 외부 의존성만 mock하고 흐름을 검증한다. 예: 이 순서대로 호출되는가, 캐시 HIT 시 도메인 로직을 실행하지 않는가.

**통합 테스트 (Testcontainers)**: 단위 테스트로 확인할 수 없는 트랜잭션·인프라 연계를 검증한다. 예: 트랜잭션이 롤백되면 DB도 실제로 롤백되는가, 예외가 나면 트랜잭션이 의도대로 처리되는가.

- DB·Redis 같은 우리 쪽 인프라는 Testcontainers로 실제로 띄운다.
- 테스트에서 부를 수 없는 외부 시스템(결제사, 알림 등)의 port는 mock한다.
- 실제 인프라로는 일으키기 어려운 실패(저장 실패 등)는 실제 빈을 spy로 감싸 주입할 수 있다.
- 동시성 테스트에서 race와 무관한 인프라를 mock하는 기준은 아래 "동시성 테스트 작성 규칙"을 따른다.

### Presentation — 슬라이스 테스트 (`@WebMvcTest`)

Controller 관련 빈만 띄우고 Service는 `@MockitoBean`으로 대체한다. URL·HTTP Method 매핑, 요청/응답 직렬화, `@Valid` 검증, 예외별 HTTP 상태 코드를 본다.

### Infrastructure — 슬라이스 테스트 + 통합 테스트

DB·Redis의 실제 동작은 mock하지 않고 H2나 Testcontainers로 확인한다. 어댑터 자체의 분기(예외 변환 등)는 Mockito 단위 테스트로 볼 수 있다(예: `RedisOrderIdempotencyStoreTest`). 테스트 클래스 이름은 구현체(Adapter) 이름을 따른다(예: `OrderRepositoryJpaAdapterTest`).

- **슬라이스 (`@DataJpaTest`, H2)**: DB 방언과 무관한 것. 연관관계 매핑, 영속성 컨텍스트 동작(Lazy/Eager), JPQL, Spring Data 메서드 이름 쿼리. 낙관 락(`@Version`)의 충돌 발생과 버전 증가도 JPA 동작이라 여기서 본다.
- **통합 (Testcontainers)**: 실제 DB·Redis 고유 특성에 기대는 것. 인덱스·실행 계획, 비관 락(`FOR UPDATE`)·격리 수준·데드락, DB 전용 문법·타입, Flyway 마이그레이션, Redis TTL·직렬화.

---

## TestSupport 사용 규칙

### 컨테이너 — `TestcontainersSupport`

`TestcontainersSupport`가 JVM 전체에서 컨테이너를 한 번만 띄우고 공유한다. 각 테스트는 `@DynamicPropertySource`에서 필요한 컨테이너만 등록한다. 슬라이스·통합 테스트 모두 공통 베이스 클래스는 두지 않는다. 테스트마다 무엇에 의존하는지 드러나게 하려는 것이다.

```java
@DynamicPropertySource
static void registerProperties(DynamicPropertyRegistry registry) {
    TestcontainersSupport.registerMySql(registry);
    TestcontainersSupport.registerRedis(registry);
}
```

**예외는 하나다 — 마이그레이션을 단계까지 지정해 돌리는 검증.** 공유 컨테이너는 첫 컨텍스트에서 마이그레이션을 최신까지 적용하므로 특정 스크립트 **직전** 상태를 만들 수 없고 그 컨테이너의 계정에는 검증용 데이터베이스를 새로 만들 권한도 없다. 그 테스트만 자기 컨테이너를 띄우고 왜 공유할 수 없는지를 테스트 문서 주석에 남긴다. 다른 이유로 전용 컨테이너를 만들지 않는다.

### 통합 테스트 격리 — `PersistenceCleanupTestSupport`

통합 테스트에 `@Transactional`을 붙이면 커밋이 일어나지 않아 커밋 이후 동작을 검증할 수 없다. 그래서 각 테스트가 `tearDown`에서 데이터를 직접 지운다.

```
테스트 클래스의 tearDown()
  └── PersistenceCleanupTestSupport.deleteAllInBatch(support1, support2, ...)
        └── CleanupOrder 값으로 정렬
              └── XxxPersistenceTestSupport.deleteAllInBatch() × 순서대로
                    └── 도메인 내부 FK 순서대로 테이블 삭제
```

`CleanupOrder` enum이 도메인 간 FK 안전 삭제 순서를 정한다. 테스트는 사용한 도메인의 support만 `tearDown`에 넘기면 되고 순서는 신경 쓰지 않는다.

```
PAYMENT(10) → OUTBOX(20) → ORDER(30) → STOCK(40) → PRODUCT(50) → MEMBER(60)
```

### 도메인별 support — `XxxPersistenceTestSupport`

- 도메인 안의 FK 삭제 순서를 감춰 테스트가 알 필요 없게 한다.
- 도메인 Repository에는 도메인 의도에 맞는 메서드만 있으므로, JPA Repository를 감싸 `save`·`saveAndFlush`·`findById`·`count` 같은 테스트용 헬퍼를 준다. 테스트는 구현체가 아니라 이 support만 보므로 구현체를 바꿔도 테스트 코드가 바뀌지 않는다.

새 도메인을 더하면 `{domain}/infrastructure/persistence/support/`에 `XxxPersistenceTestSupport`를 만들어 `PersistenceTestSupport`를 구현하고, `CleanupOrder`에 FK 순서에 맞게 추가한다.

### 그 밖의 격리

- JPA 슬라이스 테스트는 `@Transactional`로 매 테스트 후 롤백한다.
- Redis를 쓰는 통합 테스트는 테스트마다 다른 키를 써서 서로 겹치지 않게 한다.
- 비동기 동작은 Awaitility(`await().atMost(...).untilAsserted(...)`)로 기다린다.

---

## 태그 규칙

`@Tag`로 테스트를 나누고 `build.gradle`에서 태그별로 실행을 나눈다. 한 클래스에 환경 축과 격리 축 태그를 함께 붙일 수 있다(예: `docker` + `concurrency`).

| 태그 | 축 | 부여 대상 | 실행 명령 |
|---|---|---|---|
| `docker` | 환경 | Testcontainers(MySQL/Redis/Kafka) 사용 | `./gradlew integrationTest` |
| `sandbox` | 환경 | 외부 sandbox API | `./gradlew sandboxTest` (수동) |
| `concurrency` | 격리 | 동시성 / 데드락 | `./gradlew concurrencyTest` |
| `batch` | 격리 | Spring Batch 통합 | `./gradlew batchTest` |
| `learning` | 격리 | 학습/디버그 (`@Disabled`) | 실행 안 됨 |

### task와 CI

한 클래스는 task 하나에서만 실행되거나 어디서도 실행되지 않는다. 각 task의 `includeTags`·`excludeTags`는 `build.gradle`이 정본이다. 기본 `test` task는 단위·슬라이스 테스트만 돌려 Docker가 필요 없고 가장 빠르다.

CI가 무엇을 돌리는지는 `.github/workflows/ci.yml`이 정본이다. 지금은 `test`와 `integrationTest`·`batchTest`·`concurrencyTest`를 돌리고 `sandboxTest`는 돌리지 않는다.

`sandboxTest`는 외부 PG sandbox를 실제로 호출한다. **PG 어댑터나 응답 코드 표를 고쳤을 때** 손으로 돌린다 — 다른 테스트는 결제사를 흉내 낸 응답을 쓰므로, 명세를 잘못 읽었다면 그 흉내도 똑같이 틀린 채로 통과한다.

환경변수가 없을 때의 처리를 두 갈래로 가른다.

- **자격증명·API URL이 없으면 실패한다.** `sandboxTest`를 돌린 것은 확인하겠다는 뜻인데 전부 skip되면 아무것도 안 부르고 빌드가 성공한다. 확인이 안 됐다는 사실을 모르는 것이 가장 나쁘다. 무엇이 없어 못 불렀는지 단언 메시지에 담는다.
- **오래 가지 않는 값(결제창 인증으로 받은 샌드박스 결제 키 등)이 없으면 그 테스트만 skip한다.** 한 번 쓰면 소모되거나 일정 기간 뒤 사라지므로 비어 있는 것이 정상이다. JUnit `assumeTrue`로 건너뛰고 리포트에 skipped로 남긴다. 그런 값을 쓰는 확인은 상설 검증이 아니라 **결제 키를 새로 받은 뒤 그 유효 기간 안에** 쓰는 도구로 여긴다.

결제 키를 소모하는 확인(승인·취소를 실제로 태우는 것)은 **명시적 게이트 뒤에** 둔다. 매번 사람이 결제창 인증을 마쳐야 하므로 평소에는 skip 되어야 하고 돈을 움직이는 호출이라 의도 없이 도는 일이 없어야 한다. 게이트는 환경변수 하나로 두고 기본값을 꺼진 상태로 남긴다.

실패 갈래는 결제 키를 소모하지 않아 반복 실행이 된다. 매핑에서 위험한 쪽도 실패 코드이므로 그쪽을 두텁게 둔다.

### 학습용 테스트

학습·실험용 테스트는 운영 검증 대상이 아니지만 나중에 돌아볼 수 있게 남긴다.

- `@Tag("learning")`과 `@Disabled("학습용 — {무엇을 실험했고 결론이 무엇이었는지}. 운영 검증 대상 아님")`을 붙인다. 모든 test task의 `excludeTags`에 `learning`이 있어 `@Disabled`와 함께 이중으로 막힌다.
- Docker가 필요하면 `docker` 태그도 붙인다.
- 학습용 도메인도 `src/test`에 둔다. 운영 코드를 고치면 컴파일 오류로 바로 드러난다.

---

## 작성 규칙

- **이름**: 영어 메서드명 `행위_조건_결과`와 한국어 `@DisplayName`을 함께 쓴다.

  ```java
  @Test
  @DisplayName("주문 생성 시 재고가 없으면 예외를 던진다")
  void createOrder_whenOutOfStock_throwsException()
  ```

- **구조**: Given - When - Then으로 나누고, 한 테스트에서 한 행위만 검증한다.
- **단언**: AssertJ `assertThat` 체이닝을 쓰고, 예외는 `assertThatThrownBy`로 검증한다.
- **Mock**: `@ExtendWith(MockitoExtension.class)`와 BDD 스타일(`BDDMockito.given()`, `then().should()`)을 쓴다. Spring 빈을 mock할 때는 `@MockitoBean`/`@MockitoSpyBean`을 쓰고 deprecated된 `@MockBean`/`@SpyBean`은 쓰지 않는다. 단위 테스트의 `@Mock`·`@InjectMocks`는 그대로 쓴다.

---

## 동시성 테스트 작성 규칙

**핵심 원칙: 타이밍을 운에 맡기지 않는다.**

방법은 두 갈래다.

- **결과를 인터리빙과 무관하게 만든다** (패턴 1, "제거")
- **인터리빙을 결정론적으로 확정한다** (패턴 2, "통제")

### 허용 패턴

**1. 불변식 단언 패턴 (기본)** — 광범위 race 검증

- **검증하려는 race가 일어나는 컴포넌트는 진짜를 쓴다.** DB, 락, 트랜잭션 경계, application service의 분기 — 그 race가 거기서 발생한다면 stub하지 않는다. stub하는 순간 race의 무대가 사라져 검증이 무의미해진다.
- **그 race와 무관한 외부 의존만 mock한다.** 보통 외부 서드파티(PG gateway 등). idempotency store 같은 인프라도 race 검증 대상이 아니면 mock 가능. 판단 기준은 "이 컴포넌트가 race의 무대인가?"이지 컴포넌트 종류가 아니다.
- **mock이 race를 *관찰*하면 OK, race의 결과를 *대신 결정*하면 금지.** `willAnswer` 안에서 `AtomicInteger`로 호출 횟수를 세는 건 외부 호출의 *관찰*이라 OK. `doReturn(false).when(service).hasStock()`은 race 무대의 결과를 가짜로 정하는 거라 금지. 같은 `willAnswer`라도 관찰이냐 결정이냐로 갈린다.
- **mock 응답은 thread-safe하게 작성한다.** 외부 상태(`AtomicInteger` 등)를 참조하면 동시 호출 안전성을 직접 챙긴다.
- N thread 동시 진입, 모든 종료 후 **인터리빙 무관 불변식**만 단언한다.
- 예: "재고는 음수 안 됨", "성공은 정확히 1건", "결제 완료 시 PG cancel 0회".
- 낙관 락(`@Version`) 충돌도 같은 패턴으로 검증한다 — 같은 행을 동시 전이할 때 누가 이기는지는 비결정론적이므로 winner를 단언하지 말고 "성공 전이는 정확히 1건", "진 요청은 다시 판정해 계약의 답을 받는다" 같은 **불변식**을 단언한다. 충돌 정책(skip/retry/전파)이 application 흐름에서 의도대로 갈리는지도 이 패턴의 동시성 테스트로 본다. 정책의 의미는 `docs/conventions/optimistic-lock.md`가 정본이다.
- `CountDownLatch`는 "타이밍 맞추기" 가 아니라 "모든 thread 동시 시작 / 종료 대기" 동기화 장치로만 쓴다.

**2. 결정론적 제어 패턴 (예외적)** — 특정 race 시나리오를 회귀로 박제

- 알려진 race 버그를 잠그는 용도와, 결제 경합처럼 진 쪽이 이긴 쪽 커밋 전·후 어느 쪽에서 읽었는지에 따라 답이 달라지는 경우에 쓴다. 결제 경합은 두 순서를 모두 이 패턴으로 만든다.
- **응답을 강제하지 않는다.** 응답은 진짜 컴포넌트가 결정하고 외부 통제로는 **순서/타이밍만** 확정한다.
- 도구:
  - `@MockitoSpyBean` + `willAnswer`에서 `callRealMethod()`를 호출하면서 latch로 timing만 통제
  - 트랜잭션 수동 begin/commit으로 commit 순서 확정
- **결과 단언의 한계**: 데드락 / 락 타임아웃처럼 DB 스케줄러에 결과가 달린 경우, 어느 thread가 winner가 될지 결정론적으로 단언할 수 없다. 이때는 **window 자체는 결정론적으로 강제**하되 **결과는 invariant로 단언**한다. "양쪽 다 성공할 수는 없다", "재고 총합은 보존된다" 같은 식. `assertThatThrownBy`로 특정 예외를 결정론적으로 단언하면 flaky가 된다.
- 패턴 형태: latch로 "양쪽 thread가 각자 첫 락을 잡을 때까지 대기"라는 window만 결정론적으로 강제하고 결과는 `errors.isNotEmpty()` / `orderCount < 2` 같은 invariant로 단언한다(어느 쪽이 이기는지는 단언하지 않는다).

### 금지

- **race 무대 컴포넌트의 분기 결과를 stub으로 강제하기.** `doReturn(false).when(applicationService).someBranch()`, `doThrow(...).when(applicationService).businessMethod()` 같은 형태. 진짜 race의 무대를 가린 상태에서 다중 thread만 돌리는 건 동시성 검증이 아니다.
- **`Thread.sleep`으로 타이밍 맞추기.** 보조 thread의 polling이 필요하면 `Awaitility` 같은 조건 대기 도구를 우선 고려한다.
- **latch로 thread 간 *속도* 맞추기.** latch는 *순서 / 동시 시작 / 종료 대기* 동기화 용도다.
- **인터리빙 의존적 단언.** "Thread A가 먼저 와서 X" 같은 단언은 flaky의 근본 원인이다. 데드락 / DB 스케줄러 의존 결과도 마찬가지.

### 테스트로 해결할 일이 아닌 경우

타이밍에 따라 결과가 달라진다는 건 그 로직이 race에 노출돼 있다는 신호다. 답은 "모든 타이밍을 테스트하자" 가 아니라 **"타이밍과 무관하게 만들자"** 다. 낙관 락(`@Version`) / 비관 락(`FOR UPDATE`) / 유니크 제약 / 원자적·조건부 UPDATE(`SET qty = qty - 1 WHERE qty >= 1`, `SET status='X' WHERE status='Y'`) / 트랜잭션 경계 재설계로 위험한 인터리빙을 **불가능하게 설계**한다(이 선택 기준은 `docs/conventions/optimistic-lock.md`). 테스트는 그 설계가 작동하는지 불변식으로 확인하는 역할이다.

---

## 시스템·부하 테스트

시스템 테스트(E2E, 예: 주문 생성 → 결제 승인 → 재고 차감)와 부하·성능 테스트(처리량·응답 시간·포화 한계)는 테스트 코드가 아니라 k6 같은 전용 도구로 따로 한다. 세밀한 단언은 단위·슬라이스가 이미 하고, 전체 컨텍스트 테스트는 느리고 깨지기 쉬워서다.
