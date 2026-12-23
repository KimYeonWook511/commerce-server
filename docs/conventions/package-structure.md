# 패키지 배치 기준

코드를 4계층(`presentation`·`application`·`domain`·`infrastructure`) 중 어느 레이어, 어느 패키지에 두는지 정한다. 의존 방향은 `presentation → application → domain ← infrastructure`이고 모든 의존은 가장 안쪽인 domain을 향한다.

- **인터페이스(port)는 그것을 필요로 하는 안쪽 레이어에, 구현(adapter)은 기술에 의존하는 바깥 레이어에 둔다.** port와 구현은 항상 다른 레이어에 있다.
- **처음부터 잘게 나누지 않는다.** 단순 CRUD 도메인(product·cart 등)은 평평하게 두고 책임과 경계가 실제로 여럿인 도메인(payment 등)만 나눈다. 나누는 시점은 맥락이 달라질 때다.

---

## application — 책임으로 나눈다

tx를 여는 클래스와 열지 않는 클래스를 패키지로 갈라 self-invocation 함정을 구조로 막는다. `@Transactional`은 `service/`에만 단다.

```
payment/application/
├── usecase/        # 진입점이 부르는 흐름. tx 없음. 흐름 조립과 정책 선택
│   ├── ApprovePaymentUseCase
│   ├── SendApprovalUseCase             # 승인 요청과 대사가 함께 쓰는 승인 보내기와 답 반영
│   ├── ResolveLookupUseCase            # 승인 요청과 대사가 함께 쓰는 다시 확인
│   └── ReconcilePaymentUseCase         # skip은 이 안의 private 메서드로
├── service/        # tx 단위작업. @Transactional. 충돌은 잡지 않고 전파
│   ├── PaymentService                  # 결제 안에서 끝나는 전이
│   ├── RefundService                   # 접수된 환불 하나를 고친다. 결제사 취소로 완료할 때만 결제도 고친다
│   └── PaymentApprovalService          # complete: order와 payment를 한 tx로
├── support/        # 한 도메인 안 여러 usecase가 함께 쓰는 헬퍼. tx 없음
│   └── PaymentContention               # 결제 요청이 경합에 졌는지 가른다
├── port/           # 외부 시스템 인터페이스(outbound)
├── dto/            # 입력 command와 result
└── config/         # 설정값을 읽어 도메인 정책을 빈으로 등록
```

**여러 tx 단위작업을 한 tx로 묶어야 할 때**(예: `payment.succeed()`와 `order.completePayment()`가 함께 커밋돼야 할 때)는 usecase에 `@Transactional`을 달지 않는다. 달면 외부 호출이 tx 안으로 들어오고 위 규칙도 깨진다. 대신 둘을 감싸는 전용 메서드를 `service/`에 만들고 거기에만 tx를 단다(`PaymentApprovalService.complete`). 그 메서드는 다른 tx 서비스를 부르지 않고 리포지토리와 도메인 객체를 직접 다뤄 한 메서드 안에서 끝낸다.

`usecase/`의 클래스는 `…UseCase`(`@Component`), `service/`의 클래스는 `…Service`(`@Service`)로 짓는다. import·스택 트레이스·로그처럼 패키지 경로가 보이지 않는 곳에서도 흐름인지 tx 단위작업인지 구분하려는 것이다. 두 어노테이션의 기능은 같지만 역할을 알리는 신호로 쓴다.

### 서비스를 무엇으로 가르나 — 도메인 경계

기준은 하나다. 한 트랜잭션이 이 도메인 안에서 끝나는가, 다른 도메인까지 바꾸는가. 가드가 있는지, 시각을 찍는지, 누가 부르는지는 보지 않는다. 그것은 도메인과 usecase가 신경 쓸 일이고 서비스는 트랜잭션 경계에 이름을 붙인 껍데기다.

- **한 도메인 안에서 끝나는 것은 한 클래스에 모은다.** 같은 타입의 인스턴스를 여럿 다루거나 같은 도메인의 다른 타입을 함께 저장해도 클래스를 가르지 않는다. 갈라 놓으면 클래스만 늘고 드러나는 것이 없다.
- **다른 도메인까지 바꾸는 것만 클래스를 따로 둔다.** 같은 클래스에 두면 다른 도메인을 건드리는 코드가 하나둘 섞여 들어와, 어느 클래스가 밖에 닿는지 알 수 없게 된다. 파일이 갈려 있으면 밖에 닿는 곳이 파일 단위로 보이고 나중에 모듈을 쪼갤 때도 그 파일만 보면 된다.
- **미리 잘게 나누지 않는다.** 클래스가 늘면 서비스끼리 부를 일이 늘고 그 호출은 막혀 있지 않아 그대로 의존이 된다. 커져서 읽기 어려워지면 그때 나눈다.
- **판별법**: 껍데기가 `find → 도메인 메서드 → save` 세 줄을 넘으면 여러 작업을 묶고 있다는 신호다.

불려 가는 서비스가 `@Transactional`을 갖고 있어도 부르는 쪽 트랜잭션에 참여한다. 독립 트랜잭션이 필요하면 그렇게 선언해야 하고 그러지 않으면 바깥이 롤백될 때 함께 롤백된다.

### 유스케이스를 무엇으로 가르나 — 조회 조건

- **대상을 고르는 조건이 다르면 다른 유스케이스다.**
- **유스케이스가 다른 유스케이스를 부르는 것은 여러 진입점이 같은 작업을 공유할 때뿐이다.** 순서를 이어 붙이려는 것이면 그 유스케이스 안에서 한다. 부르기 전에는 지금까지의 사실이 커밋돼 있어야 한다. 그래야 뒤 작업이 실패해도 앞선 사실이 남아 후처리가 이어서 처리할 수 있다. 예외가 하나 있다. 승인 요청이 결제사를 부른 뒤 결과 불명 전이를 커밋하지 못해도 다시 확인 유스케이스를 부른다. 호출 전에 진행 중 전이가 이미 커밋돼 있어, 다시 확인이 실패해도 시도는 대사가 회수한다.

### config/ — 도메인 정책을 빈으로 등록하는 자리

- 정책이 운영 설정값을 받아야 할 때만 둔다. `domain/policy/`의 정책 클래스에 `@Component`를 붙이면 설정값을 읽는 일까지 domain이 맡게 되고 값을 바꿀 때마다 domain을 고쳐야 한다. 등록하는 쪽이 값을 읽어 생성자로 넘기면 정책은 받은 값으로 판단만 한다(`payment/application/config/PaymentPolicyConfig`).
- 그 이상으로 넓히지 않는다. 흐름 조립이나 tx가 들어오면 `usecase/`·`service/`와 책임이 겹친다. 기술 클라이언트 설정(RestTemplate 등)은 그 기술을 쓰는 `infrastructure/` 아래에 둔다.

### 충돌 반응(skip·retry)을 두는 자리

`policy/` 같은 별도 레이어를 만들지 않는다.

- **skip**(충돌이면 조용히 넘어간다)은 그것을 쓰는 흐름 하나에만 의미가 있다. 그 클래스 안의 private 메서드로 둔다(예: 결제 대사가 "집었다" 기록의 충돌을 흡수하고 이번 주기에서 물러나는 자리). 흐름 옆에 맥락이 남고 클래스·빈·주입이 늘지 않는다. 여러 Service가 같은 skip을 쓰게 되면 그때 별도 클래스로 뺀다.
- **retry**(충돌이면 다시 시도한다)도 같은 기준이다. 한 곳에서만 쓰면 그 클래스의 private 메서드로, 한 도메인 안 여러 usecase가 함께 쓰면 그 도메인의 `application/support/` 헬퍼로, 여러 도메인이 함께 쓰면 `common/`에 헬퍼로 뺀다(`common/retry/ContentionRetry`). retry는 트랜잭션 밖의 usecase에서 불러야 매번 새 트랜잭션으로 행을 새로 읽는다. retry 루프가 부르는 tx 단위작업은 별도 빈이어야 프록시가 적용된다. 공용 retry 헬퍼는 tx 단위작업이 아니므로 `Service`를 붙이지 않고 메커니즘 이름으로 짓는다.

`usecase → service` 호출은 늘 다른 빈을 부르므로 프록시가 적용된다. skip을 담은 private 메서드가 부르는 Service도 별도 빈이다.

---

## domain — 엔티티로 나눈다

엔티티가 적으면 엔티티별 하위 패키지를 만들지 않고 `domain/` 아래에 평평하게 둔다. 엔티티 하나에 딸린 타입이 여럿이라 섞여 보이기 시작하면 그때 하위 패키지를 만든다.

**도메인 정책과 동시성 정책은 다르다.**

- `domain/policy/`는 상태와 시각으로 판정을 계산하는 순수 도메인 규칙이다(후처리 대상 판정, 재시도 간격표 등). tx를 모른다.
- 동시성 정책(skip·retry)은 domain에 두지 않는다. 위 "충돌 반응(skip·retry)을 두는 자리"대로 흐름 Service의 private 메서드나 `support/` 헬퍼에 둔다. domain에 섞으면 domain이 tx를 알게 된다.

**다른 Aggregate는 ID로 참조한다.** 같은 Aggregate 안의 관계만 객체로 참조한다. 예를 들어 `tbl_order_item`은 Order와 같은 Aggregate라 객체로 참조하지만 Payment·Stock·Product는 각각 다른 Aggregate라 `order_id`·`product_id` 같은 ID로만 참조한다. DB에서 다른 Aggregate 사이에 FK를 두지 않는 것과 짝을 이룬다(`docs/db-schema.md`).

**엔티티는 이름 있는 정적 팩토리로만 만든다.** `create`·`createPending`·`createReserved`처럼 의도를 드러내는 정적 팩토리로 생성하고 생성자는 `private`로 닫는다. 불변식 검증을 생성의 한 관문에 모으고 필수 필드 누락을 컴파일 시점에 막기 위해서다.

- 엔티티에 lombok `@Builder`를 붙이지 않는다. 빌더는 필드 누락을 컴파일 시점에 막지 못하고 생성 의도도 이름에 드러나지 않는다. 빌더는 필드가 많고 선택 항목이 많은 객체(요청·응답 DTO, Command, 테스트 픽스처)에만 쓴다.
- public setter를 두지 않는다. 상태 변경은 규칙을 담은 도메인 메서드로만 한다.
- JPA 기본 생성자는 `@NoArgsConstructor(access = PROTECTED)`로 닫는다. 프레임워크만 쓰고 애플리케이션 코드는 팩토리를 거치게 한다.

**상태에 따른 분기는 enum과 필요한 필드로 표현한다.** sealed interface와 record 조합 같은 구조는 새로 들이지 않는다. 코드베이스에 쓰는 곳이 없어 읽는 사람에게 낯설고 분기가 적으면 그 구조가 주는 타입 안전성도 작다. 분기 누락을 컴파일러가 잡아야 할 만큼 위험이 큰 곳이라면 근거를 들어 따로 정한다.

---

## infrastructure — 외부 대상으로 나눈다

```
payment/infrastructure/
├── persistence/    # DB 경계: JpaXxxRepository + XxxRepositoryAdapter
│   ├── PaymentRepositoryAdapter        # save / saveChecked / saveFlushed
│   └── RefundRepositoryAdapter         # save / saveChecked
├── pg/             # PG 경계: 결제사 Gateway·Client 구현
├── cache/          # Redis 캐시 구현
├── messaging/      # Kafka producer 구현
└── notification/   # NotificationPort 구현
```

이렇게 나누면 충돌 규칙을 지키기 쉽다.

- **DB 기술 예외를 도메인 예외로 바꾸는 일은 `persistence/` adapter에서만 한다.** PG 경계(`pg/`)와 캐시 경계(`cache/`)도 예외를 바꾸지만 성격이 다르다. HTTP 타임아웃이나 결제사 에러 코드, Redis 장애를 바꾸지 `OptimisticLockException`을 다루지 않는다(캐시는 아래 "캐시(Redis 등) — port와 구현").
- **`saveAndFlush`를 부르는 곳이 `persistence/` 한곳에 모인다.** 저장 메서드는 구현이 아니라 부르는 쪽이 무엇에 기대는지로 가른다. 충돌을 이 호출 안에서 확정하기를 기대하면 `saveChecked`, 이 저장이 뒤 저장보다 먼저 나가기를 기대하면 `saveFlushed`, 아무것도 기대하지 않으면 `save`다. 자세한 내용은 [optimistic-lock.md](optimistic-lock.md)의 "flush를 언제 당겨오나, 저장 메서드를 무엇으로 가르나"에 있다.
- **락 전략이 adapter 메서드 이름으로 드러난다.** 비관 락을 거는 `findByIdForUpdate`가 `persistence/`에 있다.

결제사별로 코드를 묶어도 레이어는 유지한다. 결제사 연동 코드는 `infrastructure/pg/<결제사>`에, 그 결제사의 controller는 `presentation`에 둔다.

---

## presentation — 진입 방식으로 나눈다

위임만 하는 얇은 레이어다. tx도 로직도 로그도 두지 않는다. `http/`·`scheduler/`·`batch/`·`consumer/`로 진입 방식에 따라 나누고, 결제사별 controller는 `http/<결제사>/`에 둔다.

- **충돌을 HTTP 응답으로 바꾸는 일은 common의 `GlobalExceptionHandler`가 맡는다.** Controller는 충돌을 모르고 전파만 한다(`OptimisticLockingFailureException → 409` 등).
- 결제사별 controller를 나누는 데까지만 나눈다. command·query 분리처럼 그 이상 나누지 않는다.

---

## 판단이 갈리는 경우

### 예외를 어느 레이어에 두나

| 종류 | 위치 | 이유 |
| --- | --- | --- |
| 도메인 예외(`PAYMENT_CONCURRENTLY_MODIFIED`, `PAYMENT_STATUS_TRANSITION_NOT_ALLOWED` 등) | `domain/exception/` | 엔티티 가드, adapter 변환, application catch, `GlobalExceptionHandler`가 모두 의존하므로 가장 안쪽에 둔다 |
| Slack 전송 예외(`SlackWebhookException`) | `common.alert.slack` | 여러 도메인의 알림 adapter가 함께 쓰는 Slack 보내기가 던지는 기술 신호라 그 옆에 두고, application·domain·presentation은 모른다 |

adapter가 바꾼 결과물(도메인 예외)은 domain 소유이고 바꾸기 전의 기술 예외와 fallback 신호는 infrastructure 소유다. `exception/`을 레이어와 같은 높이에 두지 않고 `domain/exception/`에 둔다.

### scheduler·batch도 inbound adapter다

Controller는 HTTP가, Scheduler는 cron이, Batch는 배치 런타임이, Consumer는 메시지가 유스케이스를 깨운다. 깨우는 것만 다를 뿐 모두 inbound adapter라 `presentation/` 아래에 두고 진입 트리거만 갖고 application에 위임한다.

```java
@Component
class PaymentPostProcessScheduler {           // presentation/scheduler/
    private final ReconcilePaymentUseCase reconciliation;  // application/usecase/
    private final ScheduledJobRunner scheduledJobRunner;   // common/scheduling/

    @Scheduled(cron = "...")
    void reconcile() { scheduledJobRunner.run("결제 대사", reconciliation::reconcile); }  // 위임만 한다
}
```

- `@Scheduled` 메서드는 작업 이름과 함께 `ScheduledJobRunner`를 거친다. 회차의 성공·실패를 여기서만 기록해, 실패가 이어지면 운영자에게 알린다. 예외 없이 실패로 끝날 수 있는 작업은 `runWithResult`로 실패를 돌려준다.
- 유스케이스가 조회 조건으로 갈려도 진입점 클래스를 같은 수로 나누지 않는다. 나누면 유스케이스 하나만 부르는 껍데기 클래스가 늘고 한 클래스에 모여 있어야 무엇이 언제 도는지 한눈에 보인다. 주기를 따로 정해야 하면 메서드마다 붙인다.
- cron 없이 `reconcile()`을 직접 불러 테스트할 수 있고 진입점에 tx가 없어 "건별 독립 tx는 service, 루프 격리는 usecase" 구조가 유지된다.
- batch도 같다. `presentation/batch/`에 Job·Step을 정의하고 실제 처리는 application에 위임한다.
- `@Scheduled`를 application의 `…Service`에 직접 달지 않는다. 진입과 흐름이 한 클래스에 붙어 버린다.

### 캐시(Redis 등) — port와 구현

- 도메인 모델의 영속성은 `domain/repository/`의 Repository로, Service가 필요한 외부 기능은 `application/port/`의 Port로 둔다.
- 캐시는 Port다. 정본은 DB에 있고 캐시는 보조 장치다. 캐시가 비어 있거나 죽어도 정본은 DB에 남는다.
- 인터페이스는 `application/port/`에, 구현은 `infrastructure/cache/`에 두어 Redis 의존을 구현에 가둔다.

캐시 구현도 기술 예외를 경계에서 바꾼다. Redis 타임아웃이 그대로 application까지 올라가면 안 되고 구현이 잡아서 캐시 미스로 보고 DB로 넘기거나 port 예외로 바꾼다.

정본이 Redis인 저장소(로그인 저장소 `LoginStore`)는 대신할 DB가 없으므로 장애를 캐시 미스로 보지 않고 port 예외로 바꾼다. 그다음 처리는 [exception.md](exception.md)의 "Redis 캐시 장애"를 따른다.

### 메시지 브로커(Kafka) — 방향에 따라 위치가 갈린다

한 브로커가 보내기(producer)와 받기(consumer)를 모두 갖는다. 방향이 위치를 정한다.

| 방향 | 성격 | 인터페이스 | 구현·진입점 | port로 감싸나 |
| --- | --- | --- | --- | --- |
| producer | outbound | `application/port/` (`StockRestoreEventPublisher`) | `infrastructure/messaging/` | 감싼다 |
| consumer | inbound | - | `presentation/consumer/` (`@KafkaListener`) | 감싸지 않는다(위임만) |

- producer는 이벤트 발행이라는 외부 기능이다. 캐시·PG처럼 port와 infrastructure 구현으로 둔다. application은 `KafkaTemplate`을 몰라야 하고 브로커를 바꿔도 application은 그대로여야 한다.
- consumer는 메시지가 유스케이스를 깨우는 진입점이라 inbound adapter다. 위임만 한다.
- 역직렬화 실패와 브로커 예외는 adapter에서 처리한다(재시도·DLQ·변환). application까지 그대로 올리지 않는다.

### 프로세스 밖으로 보내는 이벤트

프로세스 경계를 넘고 유실되면 안 되는 이벤트는 Outbox와 Kafka로 보낸다. 이벤트를 같은 tx에서 DB에 저장하고 릴레이하므로 유실이 없다. Spring `ApplicationEventPublisher`의 AFTER_COMMIT 리스너는 커밋 뒤 리스너가 돌기 전에 프로세스가 죽으면 이벤트가 사라져 이 용도에 맞지 않는다.

`ApplicationEventPublisher`는 같은 프로세스 안에서 의존을 끊는 도구라 port로 감싸지 않고 application이 직접 발행한다. 리스너의 tx 시점은 명시한다. 기본 동기 리스너는 발행자 tx 안에서 돌아 예외를 던지면 발행자 tx가 롤백되고, AFTER_COMMIT 리스너는 tx가 끝난 뒤 돌아 DB에 쓰려면 새 tx(`REQUIRES_NEW` 등)가 필요하다.

---

## 전체 배치

```
<domain>/
├── presentation/                 # inbound adapter. 위임만 한다
│   ├── http/        Controller
│   ├── scheduler/   @Scheduled
│   ├── batch/       Spring Batch Job 정의
│   └── consumer/    @KafkaListener
├── application/
│   ├── usecase/     흐름 조립과 정책 선택. tx 없음. skip은 private 메서드
│   ├── service/     tx 단위작업. @Transactional. 충돌은 전파
│   ├── support/     한 도메인 안 여러 usecase가 함께 쓰는 헬퍼. tx 없음
│   ├── port/        outbound 인터페이스 (PG·cache·messaging·email)
│   ├── dto/
│   └── config/      설정값을 읽어 도메인 정책을 빈으로 등록
├── domain/
│   ├── <entity>/    엔티티와 전이 로직
│   ├── repository/  repository port
│   ├── policy/      순수 도메인 정책
│   └── exception/   도메인 예외
└── infrastructure/  outbound adapter. 외부 대상별로 나눈다
    ├── persistence/ JPA adapter (예외 변환·saveAndFlush·락)
    ├── pg/          PG 연동
    ├── cache/       Redis
    ├── messaging/   Kafka producer
    └── notification/
```

---

## 규칙을 강제하는 곳

기계로 검사할 수 있는 규칙은 `ArchitectureRulesTest`(ArchUnit)가 강제하고 나머지는 코드 리뷰로 지킨다. 정확한 검사 내용과 예외로 둔 클래스는 테스트 코드가 기준이다.

| 규칙 | 강제하는 곳 |
| --- | --- |
| domain은 바깥 레이어와 Spring 기술(`@Transactional`, `KafkaTemplate`, web 등)을 참조하지 않는다. JPA 매핑 어노테이션은 허용한다 | ArchUnit `domainDoesNotDependOnOuterLayers`, `domainDoesNotDependOnSpringTech` |
| `@Transactional`은 `application/service/`의 메서드에만 단다 | ArchUnit `transactionalOnlyInServicePackage`, `noClassLevelTransactionalInApplication`, `noTransactionalInPresentation` |
| 구현체에 묶인 예외(`org.springframework.orm`·`org.hibernate`·`jakarta.persistence`)는 application·domain·presentation이 참조하지 않는다. DAO 추상 예외(`org.springframework.dao`)는 application만 쓴다 | ArchUnit `implementationExceptionsDoNotLeakInward`, `domainReferencesNoDaoExceptions` |
| 무결성 위반은 persistence adapter에서 바꾼다 | ArchUnit `integrityViolationIsTranslatedInAdapter` |
| `saveAndFlush`는 `persistence/`에서만 부른다 | ArchUnit `saveAndFlushOnlyInPersistence` |
| `@Scheduled`는 presentation에, `@KafkaListener`는 `presentation/consumer/`에만 둔다 | ArchUnit `scheduledOnlyInPresentation`, `kafkaListenerOnlyInConsumer` |
| `@Scheduled` 메서드는 `ScheduledJobRunner`를 거친다 | ArchUnit `scheduledMethodsGoThroughScheduledJobRunner` |
| application은 기술 클라이언트와 PG 경계 타입을 직접 참조하지 않는다 | ArchUnit `applicationDoesNotDependOnTechClients`, `applicationAndPresentationDoNotDependOnPgBoundary` |
| application·domain·presentation은 운영자 알림 부품(`common.alert`)에 의존하지 않는다 | ArchUnit `innerLayersAndPresentationDoNotDependOnOpsAlert` |
| 환불은 결제 도메인 안에서만 만든다 | ArchUnit `refundIsOpenedOnlyInsidePaymentDomain` |
| 환불을 결제사 취소로 완료하는 전이(`Refund.confirmPgCancel`)는 결제 엔티티만 부른다 | ArchUnit `refundPgCancelIsConfirmedOnlyByPayment` |
| `usecase/`의 클래스는 `…UseCase`, `service/`의 클래스는 `…Service`로 끝난다 | ArchUnit `usecaseClassesShouldEndWithUseCase`, `serviceClassesShouldEndWithService` |
| Controller는 충돌 예외를 잡지 않는다 | ArchUnit `controllersDoNotCatchConflictExceptions` |
| common은 어떤 도메인에도 의존하지 않는다 | ArchUnit `commonIsLeaf` |
| 다른 Aggregate는 ID로 참조한다 | 코드 리뷰 |
| 엔티티는 정적 팩토리로만 만들고 `@Builder`와 public setter를 두지 않는다 | 코드 리뷰(`@Builder`는 컴파일 뒤 사라져 ArchUnit이 잡지 못한다) |
| 서비스는 도메인 경계로, 유스케이스는 조회 조건으로 가른다 | 코드 리뷰 |
| 상태 분기는 enum과 필드로 표현한다 | 코드 리뷰 |
