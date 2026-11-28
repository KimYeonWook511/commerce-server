# 낙관 락(@Version) 충돌 처리

`@Version` 낙관 락이 일으키는 충돌(`OptimisticLockException`)을 트랜잭션 경계·예외 변환·충돌 정책과 맞물리게 처리하는 방법을 정한다. 원리는 모든 도메인에 같고 예시는 결제·환불 도메인에서 든다. 결제와 환불은 각자 `@Version`을 갖고 승인 확정·종결·결과 불명 표시 같은 전이에서 충돌이 난다.

용어: "orchestrator"는 `application/usecase/`의 클래스(`…UseCase`)가 맡는 역할이고 "tx 단위작업"은 `application/service/`의 클래스(`…Service`)다. 패키지 배치는 [package-structure.md](package-structure.md)를 따른다.

---

## 0. 결론

문제는 충돌을 흡수(skip)하는 것 자체가 아니라 흡수를 트랜잭션 안에서 하는 것이다. catch를 없앨 수는 없다(없애면 보상 흐름이 끊긴다). 대신 catch를 트랜잭션 경계 밖으로 옮기면 adapter 변환, 충돌 전파, 단계별 독립 커밋, 예외를 던지지 않는 보상 메서드 같은 기존 패턴과 모두 맞물린다.

1. **트랜잭션 경계 안**(`application/service/`): 충돌을 catch하지 않는다. 변환된 도메인 예외를 전파해 깨끗이 롤백한다.
2. **트랜잭션 경계 밖**(`application/usecase/`): 도메인 예외를 catch해서 skip·retry·전파 중 무엇을 할지 정한다.
3. catch가 경계 안에 있으면 `REQUIRES_NEW`를 붙여도 `UnexpectedRollbackException`이 난다.

---

## 1. 트랜잭션 안에서 catch하면 왜 깨지나

### 1.1 원리

- `OptimisticLockException`은 flush 시점에 던져진다.
- 그 순간 트랜잭션은 rollback-only로 표시된다. JPA 스펙상 `PersistenceException`이 난 뒤의 영속성 컨텍스트는 상태를 보장하지 않고 트랜잭션은 롤백 대상이 된다.
- 이 상태에서 메서드 안에서 예외를 잡고 정상 리턴하면 프록시가 커밋을 시도하고 rollback-only를 감지해 `UnexpectedRollbackException`을 던진다.
- `@Transactional(REQUIRES_NEW)`를 붙여도 같다. 새 트랜잭션이 rollback-only가 되고 그 트랜잭션의 인터셉터가 커밋을 시도하므로 똑같이 터진다. 경계의 위치만 바뀔 뿐 catch가 경계 안에 있는 한 결과는 같다.

### 1.2 전파하면

변환된 도메인 예외를 tx 메서드 밖으로 전파하면 인터셉터는 RuntimeException을 보고 커밋하지 않고 롤백한다. 깨끗이 롤백되고 도메인 예외가 프록시 밖으로 나오며 바깥 레이어가 그것을 잡는다. `UnexpectedRollbackException`은 rollback-only인데 커밋하려 할 때만 나므로 이 경로에서는 나지 않는다.

### 1.3 flush를 언제 당겨오나, 저장 메서드를 무엇으로 가르나

`SimpleJpaRepository`의 `save`·`saveAndFlush`에는 `@Transactional`(REQUIRED)이 붙어 있다. adapter가 충돌을 잡을 수 있는지는 flush가 어느 호출 프레임에서 일어나는지, 곧 트랜잭션 경계가 어디인지에 달렸다.

| 상황 | flush 시점 | adapter가 충돌을 잡나 |
| --- | --- | --- |
| 바깥에 tx 없음 | 즉시 flush를 안 해도 `save()`가 자기 tx를 열고 닫으며 커밋할 때 flush한다 | 잡는다 |
| 바깥에 tx 있음(tx 단위작업이 `@Transactional`) | 즉시 flush를 안 하면 기존 tx에 합류만 하고 flush는 바깥 경계에서 한다 | 못 잡는다. adapter 밖에서 터진다 |

그래서 tx 단위작업에 `@Transactional`을 둬 읽기·가드·쓰기를 한 tx로 묶고 그 안에서 adapter가 충돌을 변환하려면 `saveAndFlush`로 flush를 adapter 프레임 안으로 당겨와야 한다. `saveAndFlush`의 역할은 충돌을 잡을 수 있는 자리로 flush를 당겨오는 것이다.

tx 단위작업 없이 repository 자체의 `@Transactional`에만 맡기면 즉시 flush 없이도 충돌은 잡힌다. 하지만 `find`(읽기)와 `save`(쓰기)가 서로 다른 트랜잭션으로 쪼개져 읽고-고치고-쓰기의 원자성이 깨진다.

#### 저장 port 메서드는 부르는 쪽이 무엇에 기대는지로 가른다

즉시 flush가 필요한 이유는 충돌 변환만이 아니다. 한 트랜잭션 안에서 쓰기 순서를 강제해야 할 때도 그렇다. Hibernate는 코드에 적힌 순서와 상관없이 삽입을 갱신보다 먼저 내보낸다. 그래서 앞 행이 쥔 유일 제약 자리를 비우는 갱신을 먼저 적어도 새 행의 삽입이 먼저 도착해 아직 차 있는 자리에 부딪힌다.

그래서 저장 port 메서드는 구현이 같아도 이름을 가른다. 결제 리포지토리가 지금 이 모양이다.

| 이름 | 부르는 쪽이 기대하는 것 | 쓰는 자리 |
| --- | --- | --- |
| `save` | 없음. 구현이 즉시 flush를 하더라도 이 자리는 그것에 기대지 않는다 | 충돌을 그대로 전파해 409로 내보내는 경로 |
| `saveChecked` | 낙관 락 충돌이 이 호출 안에서 확정되는 것 | 충돌을 잡아 물러나야 하는 경로 |
| `saveFlushed` | 이 저장이 뒤 저장보다 먼저 DB에 나가는 것 | 앞 행의 유일 제약 자리를 비우고 새 행에 같은 값을 넣을 때 |

셋은 구현이 같아서 무엇에 기대는 자리인지가 이름으로만 드러난다. "여기는 충돌을 안 잡네" 하고 평범한 `save`로 바꾸면 쓰기 순서가 조용히 깨져 유일 제약에 걸린다. 주석은 지워져도 이름은 남는다.

한 자리가 둘 다 필요하면 `saveChecked`를 쓴다. 이미 flush를 당겨오므로 순서도 함께 얻는다. 다만 그 자리에 순서도 걸려 있다는 것을 주석 한 줄로 남긴다. 나중에 충돌 처리가 바뀌어 `saveChecked`를 빼면 순서까지 함께 사라지기 때문이다.

### 1.4 판정을 통과시키는 루트는 자기 행의 값을 실제로 바꿔야 한다

다른 aggregate를 만들거나 늘리는 일의 불변식을 어떤 루트가 판정한다면 판정을 통과시킬 때 그 루트도 자기 행의 값을 함께 바꿔야 한다. 바꾸지 않으면 그 판정에는 동시성 방어가 없다.

저장을 호출한다고 버전이 오르지는 않는다. 바뀐 값이 없는 엔티티를 저장하면 UPDATE가 나가지 않고 버전이 그대로라, 동시 트랜잭션끼리 서로를 감지하지 못한다. 둘이 각자 판정을 통과하면 둘 다 커밋된다.

```
T1: 루트를 읽어 한도를 판정 → 통과
T2: 같은 루트를 읽어 한도를 판정 → 통과            ← T1이 아직 커밋 전이라 보이지 않는다
T1: 새 행을 만들고 루트를 저장 → 바뀐 값이 없어 UPDATE 없음, version 그대로
T2: 같은 일을 한다 → 충돌하지 않는다               ← 합이 한도를 넘는다
```

판정을 통과시키면서 그 판정이 읽는 값을 루트가 함께 갱신하면(예: 누적 금액을 더한다) 루트 행이 실제로 바뀌어 버전이 오른다. 진 쪽은 그 버전에서 충돌해 방금 만든 것까지 함께 롤백된다.

- 변경할 때만 이렇게 한다. 읽기만 하는 조회에서 버전을 올리면 쓸데없는 충돌이 생긴다.
- 되돌리는 쪽에는 적용하지 않는다. 이미 만들어진 것의 상태를 바꾸는 일은 판정이 읽는 값을 건드리지 않으므로 루트를 올릴 이유가 없다. 올리면 배치가 한 바퀴 돌 때마다 회원 요청이 충돌로 밀린다.
- 루트에 다른 값을 남겨야 하는 전이는 있다. 그때는 그 값을 지키려고 루트를 저장한다(예: 환불 성공 확정이 결제에 실제로 돌려준 금액을 올린다). 그 전이가 사건당 한 번뿐인지 보고 되풀이되는 전이라면 위 이유로 올리지 않는다.
- 겉으로는 잘 돌고 경합에서만 틀린다. 단위 테스트도 수동 확인도 통과하고 동시 요청에서만 드러나기 때문에 규칙으로 남긴다.

### 1.5 목록을 조회한 뒤 건별로 갱신하는 배치는 낙관 락만으로 선점을 가리지 못한다

낙관 락은 두 갱신이 실제로 겹칠 때만 가른다. 앞선 갱신이 이미 커밋됐으면 식별자로 행을 다시 읽는 쪽은 최신 버전을 읽어 충돌 없이 통과한다.

```
T1: 대상 목록을 조회한다                         (행 X 포함, version 7)
T2: 같은 목록을 조회한다                         (행 X 포함, version 7)
T1: 행 X를 집는다 → 커밋                         version 7 → 8
T2: 행 X를 집으려 식별자로 다시 읽는다           ← version 8을 읽는다
T2: 저장한다 → 충돌하지 않는다                   version 8 → 9, 같은 건을 두 번 집었다
```

목록을 도는 시간이 그대로 이 문제가 생기는 구간이다. 건마다 외부 호출이 끼면 그 구간은 대상 수만큼 길어진다.

- 고를 때 본 값을 함께 넘겨 갱신 직전에 대조한다. 그 값이 달라졌으면 아무것도 바꾸지 않고 물러난다. 대조할 값은 그 배치가 집을 때 올리는 값이다(예: 집은 횟수).
- 낙관 락은 그대로 둔다. 커밋 전의 겹침은 낙관 락이, 커밋 뒤의 겹침은 값 대조가 막는다.
- 진 쪽이 받는 결과는 두 가지다. 이미 커밋된 경우는 빈 결과, 겹친 경우는 충돌 예외다. 물러난다는 결론이 같으면 처리를 나누지 않고 로그만 가른다.
- 읽은 엔티티를 그대로 저장하는 방식으로 대신하지 않는다. 이 저장소의 tx 단위작업은 식별자를 받아 자기 트랜잭션에서 다시 읽는 형태로 통일돼 있다.

### 1.6 잠금 뒤에 읽은 값은 잠금 앞 캐시에서 오지 않는다

행을 잠근 뒤 읽는 값은 언제나 최신 커밋본이다. 요청 단위 영속성 컨텍스트(`open-in-view`)를 꺼 두었기 때문이다. 트랜잭션마다 컨텍스트가 새로 열려, 잠금 전에 같은 행을 읽었더라도 그 조회가 캐시를 남기지 못한다.

이 전제가 없으면 다음이 조용히 깨진다.

```
[usecase] 경로를 고르려고 주문을 읽는다        ← 잠금 없음. 1차 캐시에 적재
[tx]      주문 행을 잠근다
          품목을 읽는다                        ← 잠금 앞 캐시에서 온다. 낡은 값
          총량을 판정한다                      ← 다른 요청이 올린 수량이 안 보인다
```

잠금 대상이 행 하나이고 자식은 지연 로딩으로 읽는 설계에서 특히 그렇다. 자식 행까지 잠금이 번지지 않게 일부러 그렇게 두므로, 자식이 최신이라는 것은 "잠금을 얻은 뒤에 처음 읽는다"에만 기댄다. 앞선 조회가 자식을 함께 가져오면(fetch join) 그 순서가 깨진다.

- 순서를 규칙으로 지키지 않고 설정으로 어길 수 없게 만든다. 규칙은 새 경로가 어겨도 경합에서만 드러나지만 설정은 어길 자리가 없다.
- `open-in-view`는 프로필 공통 설정에 둔다. 프로필별로 적으면 검증하는 프로필만 옛 값으로 남아 운영과 달라지고 이 의존을 재현할 방법이 없어진다.
- 검증으로는 이것을 확인하지 못한다. 통합·동시성 검증은 usecase를 직접 불러 요청 경계를 지나지 않으므로, 이 설정이 켜져 있든 꺼져 있든 결과가 같다. 안전의 근거는 지연 로딩 연관을 하나하나 대조한 것이지 검증 통과가 아니다.
- 1.4와 짝이다. 1.4는 판정을 통과시킨 쪽이 자기 행을 바꾸는지를, 1.6은 그 판정이 읽는 값이 최신인지를 다룬다. 둘 중 하나만 있으면 총량 판정이 새는 틈이 남는다.

---

## 2. 레이어 구조

트랜잭션 단위작업과 충돌 정책 결정을 한 메서드에 두면 catch가 tx 안으로 들어갈 수밖에 없다. 그래서 둘을 다른 클래스로 나눈다.

```
[C] Orchestrator / UseCase (tx 없음)  ── 충돌 정책을 정한다 (전파·skip·retry)
        │   여기서 도메인 예외를 catch한다 (tx 경계 밖이라 rollback-only와 무관)
        ▼
┌─────────────────────────────────────────────┐
│ [A] tx 단위작업 Service (@Transactional, 별도 빈) │  ← 트랜잭션 경계
│      find + guard + write, 충돌을 catch하지 않음 │
│        ▼                                       │
│      repo.saveChecked()  (saveAndFlush)        │
└─────────────────────────────────────────────┘
        ▼
[Adapter] OptimisticLockException → PaymentException으로 변환해 throw
```

| 역할 | 트랜잭션 | 책임 | 충돌을 만나면 |
| --- | --- | --- | --- |
| A. tx 단위작업 Service | `@Transactional` | 읽기·가드·쓰기를 원자적으로 | catch하지 않는다. 도메인 예외를 전파해 롤백한다 |
| C. Orchestrator(UseCase) | 없음 | 여러 단계를 순서대로 잇는다(보상 흐름 등) | 단계마다 어떤 정책을 쓸지 정한다(3.3·3.4) |
| Adapter | - | 기술 예외를 도메인 예외로 바꾼다 | `saveAndFlush` 후 catch해서 변환해 던진다 |

세 역할은 모두 넓게 보면 application service다. 유스케이스 하나("승인한다", "보상한다", "대사를 돌린다")를 이 문제에 맞게 클래스로 나눈 결과다.

### 2.1 A와 C는 다른 빈이어야 한다

C의 catch가 tx 밖에 있으려면 A의 `@Transactional` 프록시가 적용돼야 한다. 그러려면 C → A 호출이 Spring 프록시 경계를 넘어야 하고 A와 C는 서로 다른 빈이어야 한다.

같은 빈이면 self-invocation으로 `@Transactional`이 무시된다. A가 호출한 쪽의 tx나 tx 없는 상태에서 돌아 다시 rollback-only 문제가 생긴다. 같은 이유로 대사 루프(`ReconcilePaymentUseCase`)가 건마다 부르는 tx 단위작업도 루프와 다른 빈(`PaymentService`)에 있어야 건마다 독립 tx가 된다.

---

## 3. 코드 스케치

### 3.1 tx 단위작업 Service

```java
@Service
class PaymentService {   // application/service/ — tx 단위작업, 독립 빈

    private final PaymentRepository repo;   // domain port

    @Transactional
    public void markUnknown(Long id) {
        Payment p = repo.findById(id)
                        .orElseThrow(() -> new PaymentException(PAYMENT_NOT_FOUND));
        p.markUnknown();                    // 가드 위반이면 PAYMENT_STATUS_TRANSITION_NOT_ALLOWED
        repo.saveChecked(p);                // adapter: 충돌이면 PAYMENT_CONCURRENTLY_MODIFIED
        // 충돌도 가드 위반도 catch하지 않고 전파한다. tx는 깨끗이 롤백된다.
    }

    @Transactional
    public void fail(Long id, ...)    { /* 같은 형태 */ }

    @Transactional
    public void expire(Long id, ...)  { /* 같은 형태 */ }
}
```

- tx 단위작업은 내부 식별자로 다시 읽는다. 밖에서 받은 값으로 한 건을 집는 조회는 소유 확인이 걸린 자리라 늘리지 않고 자기 aggregate의 대리키는 `id`로 부른다.
- 이 빈은 정책을 모른다. 일을 하거나 도메인 예외를 던질 뿐이다. 가드 위반(`PAYMENT_STATUS_TRANSITION_NOT_ALLOWED`)과 버전 충돌(`PAYMENT_CONCURRENTLY_MODIFIED`)은 둘 다 "누가 이미 이 결제를 전이시켰다"는 뜻이라 둘 다 도메인 예외로 드러난다.
- 결제 안에서 끝나는 전이는 이 한 클래스에 모으고 다른 도메인까지 바꾸는 트랜잭션만 클래스를 따로 둔다([package-structure.md](package-structure.md)의 "application — 책임으로 나눈다").

### 3.2 Adapter

```java
@Component
class PaymentRepositoryAdapter implements PaymentRepository {

    private final JpaPaymentRepository jpa;

    // 충돌을 skip 등으로 처리해야 하는 경로 전용. flush를 adapter 안으로 당겨와 충돌을 도메인 예외로 바꾼다
    @Override
    public Payment saveChecked(Payment p) {
        try {
            return jpa.saveAndFlush(p);
        } catch (ObjectOptimisticLockingFailureException ex) {
            // 일반 충돌 코드로 바꾼다. 의미 코드로 좁히지 않는다(5장)
            throw new PaymentException(PAYMENT_CONCURRENTLY_MODIFIED);
            // catch 안에서 DB에 더 쓰지 않는다. 이 시점의 tx는 rollback-only다
        }
    }

    // 그대로 전파해 409로 내보내는 경로와 단순 재시도 경로는 바꾸지 않는다.
    // 충돌이 tx 경계 밖으로 그대로 나가, usecase가 DAO 추상 예외(OptimisticLockingFailureException)를
    // 직접 잡거나(재시도) GlobalExceptionHandler가 받는다(409). 변환은 skip 분기에서만 한다.
    @Override
    public Payment save(Payment p) {
        return jpa.saveAndFlush(p);
    }
}
```

구현이 즉시 flush를 하더라도 `save`라는 이름은 그것에 기대지 않는다는 뜻이다(1.3). 변환 여부는 이름과 catch 유무로 갈리지, `saveAndFlush`를 쓰는지로 갈리지 않는다.

### 3.3 skip — 쓰는 흐름 안의 private 메서드

skip(충돌이면 조용히 넘어간다)은 보통 그것을 쓰는 흐름 하나에만 의미가 있다. 별도 클래스로 빼지 않고 그 클래스 안의 private 메서드로 둔다. 흐름 바로 옆에 있어 그 skip이 왜 허용되는지가 코드에 남고 클래스·빈·주입이 늘지 않는다. 여러 Service가 같은 skip을 쓰게 되면 그때 별도 클래스로 뺀다.

```java
// application/usecase/ — 환불 발송 orchestrator, tx 없음 (외부 호출은 tx 밖, DB 쓰기만 짧은 tx)
@Component
class ExecuteRefundUseCase {

    private static final Set<PaymentErrorCode> SKIPPABLE = EnumSet.of(
        REFUND_CONCURRENTLY_MODIFIED,          // 버전 충돌 = 누가 이미 전이시킴
        REFUND_STATUS_TRANSITION_NOT_ALLOWED   // 가드 위반 = 이미 다른 상태
    );

    private final RefundService refundService;   // 별도 빈 (프록시를 타야 한다)
    private final PaymentGatewayPort gateway;

    public RefundStatus send(Payment payment, Refund refund, PgCallSource source) {
        Refund calling = beginCall(refund);      // 충돌이면 아래에서 조용히 물러난다
        if (calling == null) {
            return refund.getStatus();           // 이긴 쪽이 지금 부르고 있다. 두 번 보내지 않는다
        }
        return dispatch(payment, calling, source);   // 결제사 호출 (tx 밖)
    }

    // 이 흐름에서만 의미 있는 skip이라 private. catch는 tx 경계 밖이다(이 메서드엔 @Transactional 없음)
    private Refund beginCall(Refund refund) {
        try {
            return refundService.markInProgress(refund.getId(), now());  // 여기서 tx가 열리고 닫힌다
        } catch (PaymentException e) {
            if (SKIPPABLE.contains(e.getErrorCode())) {
                log.info("부르기 직전 전이에 밀려 환불을 부르지 않는다 refundId={} 사유={}",
                    refund.getId(), e.getErrorCode());
                return null;                     // 흡수가 이 흐름의 정책이다
            }
            throw e;                             // 예상 밖이면 전파
        }
    }
}
```

### 3.4 retry — skip과 같은 기준

retry(충돌이면 다시 시도한다)를 두는 자리도 skip과 같다. 쓰는 곳이 하나면 private 메서드로, 여러 도메인이 쓰면 헬퍼로 뺀다. retry라서 무조건 헬퍼인 것은 아니다.

지금 이 저장소에는 retry 루프가 없다. 아래 둘은 경합이 실제로 커졌을 때 어떤 모양으로 둘지의 기준이다.

**한 곳에서만 쓰면 private 메서드** (예: 재고 차감에서만 재시도)

```java
@Component
class DecreaseStockUseCase {   // application/usecase/
    private final DecreaseStockService txService;   // application/service/ — 별도 빈 (프록시를 타야 한다)

    public void decrease(Long id, int qty) { decreaseWithRetry(id, qty, 3); }

    private void decreaseWithRetry(Long id, int qty, int maxAttempts) {
        for (int attempt = 1; ; attempt++) {
            try {
                txService.decrease(id, qty);   // 시도마다 새 tx (별도 빈 → 프록시 → 새 tx → 새로 읽기)
                return;
            } catch (OptimisticLockingFailureException e) {   // 단순 재시도라 DAO 추상 예외를 그대로 잡는다
                if (attempt >= maxAttempts) throw e;
                // 짧은 backoff + jitter
            }
        }
    }
}
```

retry 루프가 부르는 대상은 별도 빈이어야 한다. 자기 클래스의 다른 메서드를 부르면 self-invocation으로 tx 프록시가 적용되지 않아 "시도마다 새 tx"가 깨진다. 대상이 별도 빈이면 private retry도 안전하다.

**여러 도메인이 쓰면 헬퍼** (재고·장바구니·결제가 같은 retry를 쓸 때)

같은 루프·최대 시도 횟수·backoff를 복사하게 되면 그때 뺀다. 특정 Service의 책임이 아니므로 `support/`·`common/`에 둔다.

```java
@Component
class OptimisticRetry {   // support/ 또는 common/
    <T> T execute(int maxAttempts, Supplier<T> txUnit) {
        for (int attempt = 1; ; attempt++) {
            try {
                return txUnit.get();                  // 매번 새 tx (tx 단위작업 호출)
            } catch (OptimisticLockingFailureException e) {  // 변환 없이 전파된 DAO 추상 예외
                if (attempt >= maxAttempts) throw e;
            }
        }
    }
}
// 호출: retry.execute(3, () -> decreaseStockService.decrease(id, qty));
```

retry에서 꼭 지킬 것은 두 가지다.

1. rollback-only가 된 tx 안에서는 다시 시도할 수 없다. 반드시 tx 단위작업을 통째로 다시 불러 새 tx로 들어간다.
2. 엔티티도 시도마다 새로 읽는다. 낡은 엔티티를 다시 쓰지 않는다.

retry가 무엇을 잡는지는 그 경로가 예외를 바꾸는지에 달렸다.

- 단순 재시도(변환 없음): DAO 추상 예외 `OptimisticLockingFailureException`을 tx 경계 밖에서 직접 잡는다.
- skip 분기를 위해 변환하는 경로: adapter가 이미 도메인 예외로 바꿨으므로 `@Retryable(ObjectOptimisticLockingFailureException.class)`는 동작하지 않는다. 재시도한다면 도메인 충돌 코드를 기준으로 잡는다.

어느 쪽이든 orchestrator가 다시 시도할 수 있는 충돌과 비즈니스 규칙 위반을 구분한다.

---

## 4. 충돌 정책 세 가지

충돌 정책은 엔티티나 리포지토리가 아니라 유스케이스가 정한다. 그래서 tx 단위작업은 정책을 모르고 orchestrator가 매번 정한다. 같은 tx 단위작업도 부르는 맥락에 따라 정책이 달라진다.

| 정책 | 어디서 | 언제 | 어떻게 |
| --- | --- | --- | --- |
| 전파(기본) | 코드 없음 | 클라이언트가 요청 전체를 다시 보내면 되는 경우 | 변환 없이 전파된 DAO 추상 예외를 `GlobalExceptionHandler`가 받아 409로 |
| skip | 쓰는 흐름의 private 메서드 (tx 밖) | 충돌이 "이미 처리됐으니 내 작업은 의미 없다"는 뜻일 때 | 도메인 예외를 잡고 로그를 남기고 계속한다 |
| retry | private 메서드나 헬퍼 (tx 밖) | 재고·장바구니처럼 정당하게 경합이 큰 경우 | tx 단위작업 전체를 새 tx로 다시 실행한다(시도마다 새로 읽기) |

부르는 맥락별로는 이렇다.

- **회원 요청**: tx 단위작업을 바로 부르고 잡지 않는다. 충돌은 409가 된다.
- **결제사를 부르기 직전의 전이**: private skip. 충돌이나 가드 위반이면 부르지 않고 물러난다. 졌다는 것은 이긴 쪽이 지금 부르고 있다는 뜻이라, 그대로 부르면 같은 요청이 두 번 나간다.
- **결제사 응답을 반영하는 전이**: private skip. 그 사이 다른 주체가 먼저 옮겼으면 그대로 둔다. 루트에 값을 함께 남기는 전이라면 그 루트 행의 충돌도 같은 자리로 오고 처리도 같다. 돈이 어떻게 됐는지는 대사가 이력으로 확정한다.
- **후처리 배치 루프**: 건별 처리를 별도 빈의 자기 tx로 두고 루프에서 건마다 try-catch로 격리해 다음 건으로 넘어간다.

---

## 5. 도메인 예외 코드 — 일반 코드와 의미 코드

### 5.1 변환은 충돌을 구분해 처리하는 경로에서만 한다

adapter가 `OptimisticLockException`을 도메인 예외로 바꾸면 domain은 어떤 영속성 예외도 모르고 application은 구현체 예외에 의존하지 않는다(DAO 추상 예외는 허용). 다만 변환은 충돌을 skip 등으로 처리해야 하는 경로에서만 한다. 그대로 전파해 409로 내보내는 경로와 단순 재시도 경로는 변환하지 않고 usecase가 DAO 추상 예외(`OptimisticLockingFailureException`)를 직접 잡거나 `GlobalExceptionHandler`까지 올려 보낸다.

### 5.2 @Version은 행 단위다

버전 충돌은 "내가 읽은 뒤 누가 이 행을 커밋했다"만 알려 준다. 어느 컬럼, 어느 연산이 충돌했는지는 알려 주지 않는다. 그 행의 모든 전이가 같은 version을 올리기 때문이다. 그래서 "A 컬럼 충돌"과 "B 컬럼 충돌"을 @Version으로는 구분할 수 없다. 정말 구분해야 한다면 @Version이 맞지 않는 도구이고 조건부 UPDATE나 관심사별 version 컬럼을 쓴다.

### 5.3 예외 코드는 정책이 갈리는 단위로 나눈다

정책이 갈리는 단위보다 더 잘게도, 더 굵게도 나누지 않는다.

- 버전 충돌은 보통 정책이 하나(skip이나 retry)라서 엔티티마다 일반 충돌 코드 하나면 된다(`PAYMENT_CONCURRENTLY_MODIFIED`·`REFUND_CONCURRENTLY_MODIFIED`). 코드를 엔티티별로 나누는 것은 로그에서 어느 행이 밀렸는지 바로 보이게 하려는 것이다. 진단용으로 엔티티 종류와 id는 예외에 싣는다.
- 버전 충돌과 unique 위반은 한 코드로 합치지 않는다. unique 위반은 중복이라 보상하고 버전 충돌은 재시도하거나 skip해 정책이 다르다. `PAYMENT_DUPLICATE`(unique)와 `PAYMENT_CONCURRENTLY_MODIFIED`(version)는 따로 둔다.
- 충돌이 났을 때 지금 상태가 무엇인지 알아야 분기할 수 있다면 예외에 담지 말고 다시 읽는다. 이긴 트랜잭션이 어떤 상태로 커밋했는지 예외가 정확히 담을 수 없다. 충돌 예외는 "누가 옮겼으니 멈춰"라는 뜻으로만 쓰고 어디로 옮겼는지 알아야 하면 다시 읽는다.

### 5.4 "이미 ~됨" 같은 의미 코드는 기본값으로 쓰지 않는다

충돌을 "이미 ~됨" 같은 의미 코드로 바꾸려면 그 경로에서 버전 충돌을 일으킬 수 있는 동시 쓰기가 그 의미 하나뿐이어서 "버전 충돌 = 그 의미"가 1:1로 성립해야 한다.

이 전제는 코드가 커지면 조용히 깨진다. 같은 행에 다른 동시 쓰기 경로(예: 메모 수정, 시각 갱신)가 하나만 늘어도 이렇게 된다.

```
T1: 행을 읽음 (version=5)
T2: 같은 행의 메모를 수정하고 commit (version=6)   ← 그 의미의 전이가 아니다
T1: version=5로 UPDATE 시도 → 충돌
    → 실제로는 "이미 ~됨"이 아닌데 코드는 그 의미 코드를 던진다  ← 잘못된 판정
```

게다가 이 문제는 컴파일 에러로 잡히지 않아, 보이지 않는 결합으로 남는다.

기본값은 충돌을 일반 코드(`CONCURRENTLY_MODIFIED`)로 던지고 상태가 필요하면 다시 읽어 판정하는 것이다. 이렇게 하면 동시 쓰기 경로가 늘어도 깨지지 않는다.

의미 코드를 써도 되는 것은 구조나 도메인이 1:1을 보장할 때뿐이다.

- 충돌 단위가 의미 단위와 구조적으로 같을 때. 예를 들어 조건부 UPDATE(`WHERE status='AVAILABLE'`)로 그 경합만 떼어 내면 "0행 = 그 의미"가 보장된다.
- 엔티티가 도메인상 한 가지 목적뿐인 것이 분명할 때. 일회성 토큰 소비, 멱등 키 점유 등이 그렇다.

지금 이 저장소에는 의미 코드가 없다. 결제도 환불도 같은 행에 동시 쓰기 경로(회원 요청·후처리 배치·승인 확정)가 여럿이라 1:1이 성립하지 않는다. 일반 코드와 다시 읽기로 처리한다.

---

## 6. 트랜잭션 경계를 어디에 두나

1. **트랜잭션은 service 패키지(tx 단위작업)에서만 연다.** 한 트랜잭션은 불변식이 원자적으로 성립해야 하는 가장 작은 묶음이다.
   - 대개 한 aggregate지만 항상은 아니다. 승인 확정은 `payment.succeed()`와 `order.completePayment()`가 반드시 함께 커밋돼야 하므로(중간 상태는 보상할 수 없다) 두 aggregate를 한 tx로 묶는다. order 행은 `findByIdForUpdate`(비관 락)로 직렬화하고 payment는 @Version(낙관 락)으로 전이를 막는다. 한 tx 안에 락 전략을 섞어도 된다.
   - 기준은 원자성이 필요한 가장 작은 묶음까지만 묶고 더 많은 aggregate나 외부 호출로 번지지 않게 하는 것이다.
2. **orchestrator는 트랜잭션을 열지 않는다.** 외부 호출과 단계별 독립 커밋을 순서대로 부르기만 해서, 한 단계가 실패해도 앞 단계를 롤백하지 않게 한다.
3. **충돌 정책은 orchestrator만 정한다.** tx 단위작업은 정책을 모른다.

### 6.1 두 tx 단위작업을 한 tx로 묶을 때

각 tx 단위작업이 자기 `@Transactional`을 갖고 있는데, 둘을 반드시 함께 커밋해야 할 때가 있다(`payment.succeed()`와 `order.completePayment()`처럼 중간 상태를 보상할 수 없는 경우). 이때 usecase에 `@Transactional`을 달지 않는다.

```java
// ✗ usecase에 @Transactional을 단 경우
@Component
class RequestApprovalUseCase {   // application/usecase/
    @Transactional                  // ← usecase가 tx를 연다
    public void approve(...) {
        gateway.approve(...);       // ← 외부 호출이 tx 안으로 들어온다
        paymentService.succeed(...);
        orderService.complete(...);
    }
}
```

두 가지가 깨진다. "usecase는 tx를 열지 않는다"는 규칙(ArchUnit이 강제)이 깨지고 usecase에는 보통 결제사 호출 같은 외부 호출이 섞여 있어 tx가 행 락을 잡은 채 결제사 응답을 기다리게 된다.

대신 함께 커밋할 둘을 감싸는 전용 메서드를 `service` 패키지에 만들고 거기에만 tx를 단다.

```java
// ✓ 두 aggregate를 한 tx로 묶는 전용 tx 단위작업 — application/service/
@Service
class PaymentApprovalService {
    @Transactional   // tx는 여기에. 두 DB 쓰기만 감싼다
    public void complete(Long id, Long orderId, ...) {
        Order order = orderRepo.findByIdForUpdate(orderId);   // 비관 락. 결제를 읽기 전에 잠근다
        Payment payment = paymentRepo.findById(id).orElseThrow(...);
        payment.succeed(...);          // 낙관 락(@Version)
        order.completePayment();
        // 둘 다 이 tx 안에서 함께 커밋된다
    }
}

// usecase는 부르기만 한다 (tx 없음)
gateway.approve(...);                            // 외부 호출 (tx 밖)
approvalService.complete(id, orderId, ...);      // 묶인 tx 호출
```

- 묶는 메서드는 다른 tx 서비스를 부르지 않고 리포지토리와 도메인 객체를 직접 다뤄 한 메서드 안에서 끝낸다. 결제 서비스와 주문 서비스를 각각 부르면 REQUIRED라 합류는 하지만 그 서비스들은 따로 불리기도 해서 책임이 흐려진다.
- 한 tx 안에 락 전략을 섞어도 된다(order는 비관, payment는 낙관). 경합이 몰리는 곳은 비관 락으로 줄 세우고 전이 가드는 @Version으로 막는다.

tx 경계는 함께 커밋돼야 하는 것들을 감싸는 메서드에 달고 그 메서드는 `service` 패키지에 둔다. 결제 안에서 끝나면 `PaymentService`의 전이 메서드, 주문까지 묶으면 `PaymentApprovalService.complete`다. 둘 다 service 패키지의 메서드이고 묶는 범위만 다르다.

### 6.2 동기와 비동기 모두 같다

"tx는 service 패키지에서만 연다"는 동기·비동기와 상관없이 유지된다. 비동기는 tx 경계의 위치는 그대로 두고 여러 tx를 잇는 방식만 바꾼다.

| | tx는 service에서만 | 흐름을 잇는 주체 | 진입점 |
| --- | --- | --- | --- |
| 동기 | 그렇다 | orchestrator(`usecase`)가 같은 스레드에서 순서대로 부른다 | Controller |
| 비동기 | 그렇다 | 메시지 브로커(Kafka)가 다른 스레드·다른 시간에 잇는다 | `@KafkaListener`(consumer) |

비동기로 가면 한 흐름이 여러 tx로 쪼개지지만 각 조각도 "진입점(consumer) → tx 단위작업"이다. 더 신경 쓸 것은 메시지가 중복 전달될 때의 멱등성뿐이다. 이는 tx 안 작업을 멱등하게 짜는 문제다.

---

## 7. 두 가지 도구 — 낙관 락과 조건부 UPDATE

충돌을 다루는 방법은 둘이다. 어느 쪽도 기본으로 정하지 않고 전이의 성격을 보고 고른다. 같은 코드베이스에서 전이마다 다른 도구를 써도 된다.

| | 낙관 락 + catch | 조건부 UPDATE |
| --- | --- | --- |
| 충돌 표현 | 예외(`OptimisticLockException` → 도메인 예외) | 숫자(`affected rows = 0`) |
| 전이 로직 위치 | 엔티티 메서드(domain) | SQL(repository) |
| 읽고-고치고-쓰기 | 읽고 가드하고 쓴다(버전 검증) | UPDATE 한 번으로 원자적으로(가드를 WHERE에) |
| 동시성 방어 | @Version 행 버전 비교 | InnoDB 행 락(X-lock) + WHERE 가드 |
| tx 위치 문제 | catch를 tx 밖으로 빼야 한다(1·2장) | 예외가 없어 이 문제가 없다 |
| 복잡한 불변식 | 엔티티가 표현한다 | SQL로 끌어내려야 한다 |

### 7.1 낙관 락 + catch — 전이가 도메인 로직을 품을 때

다음 중 하나라도 해당하면 낙관 락을 쓴다. 이 저장소에서 주로 쓰는 방식이다.

- 전이가 단순 대입이 아니다. 현재 상태에 따라 다음 상태나 필드를 계산하는 불변식이 있다(`payment.succeed()` 등). SQL `SET`으로 옮기면 도메인 로직이 repository로 샌다.
- 여러 필드를 함께 바꾸고 그것이 엔티티 불변식으로 묶여 있다(status, respondedAt, failDetail 등).
- 도메인 이벤트나 후처리가 엔티티 전이에 걸려 있다.
- 여러 aggregate가 한 tx에 얽힌다(승인 확정: 낙관 락과 비관 락을 함께 쓴다).

이때는 1~3장의 설계를 그대로 쓴다. tx 단위작업은 전파하고 orchestrator가 tx 밖에서 private 메서드로 잡는다.

### 7.2 조건부 UPDATE — 전이가 단순한 상태 뒤집기일 때

전이가 "현재 status가 X일 때만 Y로 바꾼다" 같은 단순한 상태 뒤집기이고 도메인 로직을 거의 담지 않으면 조건부 UPDATE가 충돌을 예외에서 숫자로 바꿔 1·2장의 문제(catch 위치, rollback-only)를 통째로 없앤다.

지금 이 저장소는 전이에 조건부 UPDATE를 쓰지 않는다. 아래는 이 도구를 고를 때의 모양이다.

```java
@Modifying(clearAutomatically = true, flushAutomatically = true)
@Query("update Payment p set p.status = 'UNKNOWN', p.version = p.version + 1, ... " +
       "where p.id = :id and p.status = 'IN_PROGRESS'")
int markUnknownIfInProgress(@Param("id") Long id, ...);
// 0을 반환하면 이미 누가 전이시켰다 → skip (예외 없음), 1이면 완료
```

가드("응답을 기다리는 중일 때만")를 SQL에 원자적으로 넣어 읽고-고치고-쓰기의 경합도 `OptimisticLockException`도 없앤다. orchestrator는 반환값만 보고 진행하고 예외가 없으니 rollback-only도 없어 같은 tx 안에서 해도 `UnexpectedRollbackException`이 나지 않는다.

여러 필드를 보더라도 셀 수 있는 단순 조건이면 조건부 UPDATE를 쓸 수 있다(`WHERE status='IN_PROGRESS' AND amount=:expected`). 고르는 기준은 전이가 단순한 상태 뒤집기인지 도메인 로직을 품었는지다. WHERE 조건이 복잡한지는 상관없다.

동시성은 @Version을 쓰지 않고 InnoDB 행 락과 WHERE 가드가 막는다.

```
T1: UPDATE ... WHERE id=X AND status='IN_PROGRESS'   -- 행 X에 X-lock 획득
T2: 같은 UPDATE 실행 → 같은 행 X-lock 요청 → 대기
T1: commit → 행은 status='UNKNOWN'
T2: 대기가 풀림 → 최신 커밋본으로 다시 평가(UPDATE는 스냅샷이 아니라 최신 커밋본을 읽는다)
    → status가 'IN_PROGRESS'가 아님 → WHERE 불일치 → 0 rows affected
```

- 하나만 실행되고 진 쪽은 앞선 쪽이 커밋할 때까지 락을 기다린다.
- 진 쪽은 예외 대신 `affected rows = 0`을 받는다.
- 격리 수준(RC·RR)과 상관없이 결과가 같다. UPDATE는 항상 최신 커밋본에 대해 동작한다.

주의할 것:

- **짧게 끝낸다.** 행 X-lock은 잡은 쪽이 커밋할 때까지 유지된다. 그 사이에 결제사 같은 외부 호출을 끼우면 기다리는 쪽이 `innodb_lock_wait_timeout`에 걸린다. 외부 호출은 tx 밖에 둔다.
- **관리 중인 @Version 엔티티와 섞지 않는다.** 같은 영속성 컨텍스트에 그 Payment를 로드해 둔 채 `@Modifying` 일괄 UPDATE를 날리면 이후 버전이 어긋날 수 있다. `@Modifying(clearAutomatically=true, flushAutomatically=true)`를 쓰거나 관리 중인 인스턴스를 들고 있지 않는다.
- **전이 로직이 SQL로 내려간다.** 단순한 상태 뒤집기에서는 이 비용이 작지만 로직이 두꺼워지면 커진다.

### 7.3 고르는 기준

| 상황 | 선택 | 이유 |
| --- | --- | --- |
| 전이가 도메인 로직을 품음(계산된 다음 상태, 여러 필드의 일관된 변경, 도메인 이벤트) | 낙관 락 + catch | 엔티티가 불변식을 표현하고 로직이 domain에 남는다 |
| 여러 aggregate와 불변식이 얽힘(승인 확정) | 낙관·비관 락 + 한 tx | 원자성이 필요한 가장 작은 묶음을 한 tx로 |
| 전이가 단순한 멱등 상태 뒤집기 | 조건부 UPDATE | 충돌이 0행으로 바뀌어 tx 위치 문제가 없어진다 |
| 경합이 큰 카운터(재고·장바구니 차감) | 낙관 락 + retry | 정당한 동시 갱신을 재시도로 맞춘다 |

조건부 UPDATE는 tx 위치 문제를 없애 주는 대신 전이 로직을 SQL로 끌어내린다. 단순한 상태 뒤집기에서는 이득이고 도메인 로직이 두꺼우면 손해다. 그래서 하나를 기본으로 정하지 않고 전이의 성격을 보고 고른다. 이 저장소는 주로 낙관 락 + catch(1~3장)를 쓰고 조건부 UPDATE는 단순한 상태 뒤집기에서 고르는 도구다.
