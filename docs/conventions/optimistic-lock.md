# 낙관적 락(@Version) 충돌 처리 설계

> `@Version` 기반 낙관 락 충돌(`OptimisticLockException`)을 트랜잭션 경계·예외 변환·정책과 일관되게
> 처리하기 위한 설계. 원리는 도메인 일반이고, 사례·코드는 결제·환불 도메인을 든다
> (결제와 환불이 각자 `@Version`을 갖고, 전이(승인 확정·종결·결과 불명 표시 등) 때 나는 충돌을
> 기존 코드베이스 패턴과 일관되게 처리하는 맥락).
> 대상 스택: Java 21, Spring Boot 3.x, JPA(Hibernate), MySQL(InnoDB).
> 아키텍처: 헥사고날(포트앤어댑터) — `presentation → application → domain ← infrastructure`.

---

## 0. 한 줄 결론

**문제의 본질은 "충돌을 흡수(skip)했다"가 아니라 "흡수를 트랜잭션 안에서 했다"이다.**
catch 자체는 없앨 수 없고(없애면 보상 흐름이 끊긴다), **위치를 트랜잭션 경계 밖으로 옮기면** 코드베이스의
모든 패턴(adapter 변환 / 충돌=전파 / 단계별 독립 commit / 보상 메서드는 예외 안 던짐)과 양립한다.

핵심 규칙 세 줄:

1. **트랜잭션 경계 안**(`application/service/`): 충돌을 절대 catch하지 않는다 → 변환된 도메인 예외를 전파시켜 **깨끗이 rollback**.
2. **트랜잭션 경계 밖**(orchestrator = `application/usecase/`): 도메인 예외를 catch해서 **skip / retry / 전파** 정책을 결정한다.
3. catch가 경계 **안**이면 `REQUIRES_NEW`를 붙여도 `UnexpectedRollbackException`이 난다.

> 용어: 이 문서의 "orchestrator"는 `application/usecase/`에 사는 클래스의 역할 이름이고, "tx 단위작업"은
> `application/service/`(클래스명 `…Service`)다. 패키지 배치 기준은 `package-structure.md` 참조.

---

## 1. 왜 트랜잭션 안에서 catch하면 깨지나

### 1.1 메커니즘

- `OptimisticLockException`은 **flush 시점**에 던져진다.
- flush가 일어난 순간 그 트랜잭션은 **rollback-only**로 마킹된다.
  (JPA 스펙: `PersistenceException` 이후 영속성 컨텍스트는 undefined, 트랜잭션은 rollback 대상.)
- 이 상태에서 예외를 **메서드 안에서 catch하고 정상 리턴**하면 → 프록시가 commit 시도
  → rollback-only 감지 → **`UnexpectedRollbackException`**.
- `@Transactional(REQUIRES_NEW)`를 붙여도 동일하다. 새 트랜잭션이 rollback-only가 되고,
  그 새 트랜잭션의 인터셉터가 commit을 시도하니 똑같이 터진다. **경계의 위치만 바뀔 뿐,
  catch가 경계 안쪽에 있는 한 결과는 같다.** (리뷰어의 REQUIRES_NEW 제안이 부분적인 이유.)

### 1.2 반대로 전파시키면

변환된 도메인 예외를 **tx 메서드 밖으로 전파**시키면, 인터셉터는 RuntimeException을 보고
**rollback**(commit 아님)을 수행한다 → 깨끗이 롤백되고 도메인 예외가 프록시 밖으로 나온다 →
바깥 레이어가 그걸 잡는다.

> `UnexpectedRollbackException`은 "rollback-only인데 commit하려 할 때"만 난다.
> 전파 경로에선 commit을 안 하므로 안 난다.

### 1.3 flush를 언제 당겨오나 — 그리고 저장 메서드를 무엇으로 가르나

`SimpleJpaRepository`의 `save`/`saveAndFlush`에는 `@Transactional`(REQUIRED)이 붙어 있다.
충돌을 adapter가 잡을 수 있느냐는 **flush가 어느 호출 프레임에서 일어나느냐 = 트랜잭션 경계가 어디냐**에 달렸다.

| 상황 | flush 시점 | adapter가 충돌을 잡나? |
|------|-----------|---------------------|
| 바깥에 tx 없음 | 즉시 flush를 안 해도 `save()`가 자기 tx를 열고 닫으며 commit 시 flush | **예** — 잡힌다 |
| 바깥에 tx 있음(tx 단위작업이 `@Transactional`) | 즉시 flush를 안 하면 기존 tx에 합류만 하고 flush는 바깥 경계에서 | **아니오** — adapter 밖에서 터짐 |

따라서 tx 단위작업(service 패키지)에 `@Transactional`을 둬서 **read + guard + write를 한 tx로 묶고(원자성)**,
그 안에서 충돌을 adapter가 변환하려면 **`saveAndFlush`로 flush를 adapter 프레임 안으로 당겨와야** 한다.

> `saveAndFlush`는 "save가 실패하는 걸 성공시키는" 도구가 아니라,
> **충돌을 잡을 수 있는 위치로 당겨오는** 도구다.

만약 tx 단위작업 없이 repository의 자체 `@Transactional`에만 맡기면 즉시 flush 없이도 잡히긴 하지만,
**`find`(읽기)와 `save`(쓰기)가 서로 다른 트랜잭션으로 쪼개져** read-modify-write의 원자성이 깨진다.

#### 저장 port 메서드는 구현이 아니라 "부르는 쪽이 무엇에 기대는지"로 가른다

즉시 flush가 필요한 이유는 충돌 번역 말고도 있다 — **한 트랜잭션 안에서 쓰기 순서를 강제해야 할 때**가 그렇다.
Hibernate는 코드에 적힌 줄 순서로 쓰기를 내보내지 않고 **삽입을 갱신보다 먼저** 내보내므로, 앞 행이 쥔 유일
제약 자리를 비우는 갱신을 먼저 적어도 새 행의 삽입이 앞질러 도착해 아직 차 있는 자리에 부딪힌다.

그래서 저장 port 메서드가 여럿이고 **구현이 같아도 이름이 다르다.** 지금 결제 리포지토리가 그 모양이다.

| 이름 | 부르는 쪽이 기대하는 것 | 쓰는 자리 |
|---|---|---|
| `save` | **아무것도.** 구현이 즉시 flush를 하더라도 이 자리는 그것에 기대지 않는다 | 충돌을 그대로 전파해 409로 내보내는 경로 |
| `saveChecked` | 낙관 락 충돌이 **이 호출 안에서** 확정되는 것 | 충돌을 잡아 물러나야 하는 경로 |
| `saveFlushed` | 이 저장이 **뒤 저장보다 먼저** DB에 나가는 것 | 앞 행의 유일 제약 자리를 비우고 새 행에 같은 값을 심을 때 |

**왜 이름을 가르나**: 셋은 안이 같아서 **무엇에 기대는 자리인지 이름 말고는 드러나지 않는다.** "여기는 충돌을
안 잡네" 하고 평범한 `save`로 바꾸는 순간 쓰기 순서가 조용히 깨져 유일 제약에 걸린다. 주석은 지워지지만
이름은 남는다.

**한 자리가 둘 다 필요하면 `saveChecked`를 쓴다.** 그것이 이미 flush를 당겨오므로 순서도 함께 얻는다.
다만 그 자리에 순서도 걸려 있다는 것을 주석 한 줄로 남긴다 — 나중에 충돌 처리가 바뀌어 `saveChecked`가
빠질 때 순서까지 함께 사라지는 것을 막는다.

### 1.4 판정을 통과시키는 루트는 자기 행의 값을 실제로 바꿔야 한다

**다른 aggregate를 만들거나 늘리는 일의 불변식을 어떤 루트가 판정한다면, 그 판정을 통과시킬 때 그 루트는
자기 행의 값도 함께 바꿔야 한다.** 안 바꾸면 그 판정에 동시성 방어가 없다.

**저장을 호출한다고 버전이 오르는 것이 아니다.** 바뀐 값이 없는 엔티티를 저장하면 갱신 질의 자체가 나가지
않고, 버전이 그대로라 **동시 트랜잭션끼리 서로를 감지하지 못한다.** 둘이 각자 판정을 통과했다면 둘 다 커밋된다.

```
T1: 루트를 읽어 한도를 판정 → 통과
T2: 같은 루트를 읽어 한도를 판정 → 통과            ← T1 이 아직 커밋 전이라 보이지 않는다
T1: 새 행을 만들고 루트를 저장 → 바뀐 값이 없어 UPDATE 없음, version 그대로
T2: 같은 일을 한다 → 충돌하지 않는다               ← 합이 한도를 넘는다
```

판정을 통과시키면서 **그 판정이 읽는 값을 루트가 함께 갱신**하면(예: 누적된 금액을 더한다) 루트 행이 실제로
바뀌어 버전이 오르고, 진 쪽은 그 버전에서 충돌해 방금 만든 것까지 함께 롤백된다.

- **변경할 때만이다.** 읽기만 하는 조회에 버전을 올리지 않는다 — 애먼 충돌을 만든다.
- **되돌리는 쪽에는 적용되지 않는다.** 이미 만들어진 것의 상태를 바꾸는 일은 판정이 읽는 값을 건드리지
  않으므로 그 목적으로 루트를 올릴 이유가 없고, 올리면 배치가 한 바퀴 돌 때마다 회원 요청이 충돌로 밀린다.
- **다만 루트에 다른 값을 남겨야 하는 전이는 있다.** 그때는 판정 방어가 아니라 그 값을 지키려고 루트를
  저장한다(예: 환불 성공 확정이 결제에 실제로 돌아간 금액을 올린다). 그 전이가 사건당 한 번뿐인지 보고,
  되풀이되는 전이라면 위 이유로 올리지 않는다.
- **겉보기에는 잘 돌고 경합에서만 틀리는 종류다.** 단위 테스트도 수동 확인도 통과하고 동시 요청에서만
  드러난다. 그래서 규칙으로 남긴다.

---

### 1.5 목록을 조회한 뒤 건별로 갱신하는 배치는 낙관 락만으로 선점을 가리지 못한다

**낙관 락은 두 갱신이 실제로 겹칠 때만 가른다.** 앞선 갱신이 이미 커밋됐으면, 식별자로 행을 다시 읽는
쪽은 그 최신 버전을 읽어 **충돌 없이 통과한다.**

```
T1: 대상 목록을 조회한다                         (행 X 포함, version 7)
T2: 같은 목록을 조회한다                         (행 X 포함, version 7)
T1: 행 X를 집는다 → 커밋                         version 7 → 8
T2: 행 X를 집으려 식별자로 다시 읽는다           ← version 8 을 읽는다
T2: 저장한다 → 충돌하지 않는다                   version 8 → 9, 같은 건을 두 번 집었다
```

**목록을 도는 시간이 그대로 창이다.** 건마다 외부 호출이 끼면 그 창은 대상 수만큼 길어진다.

- **고를 때 본 값을 함께 넘겨 갱신 직전에 대조한다.** 그 값이 달라졌으면 아무것도 바꾸지 않고 물러난다.
  무엇을 대조할지는 그 배치가 집을 때 올리는 값이다(예: 집은 횟수).
- **낙관 락을 걷지 않는다.** 두 방어가 서로 다른 창을 막는다 — 커밋 전은 낙관 락, 커밋 뒤는 값 대조다.
- **진 쪽이 받는 것이 두 갈래가 된다.** 이미 커밋된 경우는 빈 결과, 겹친 경우는 충돌 예외다. 물러난다는
  결론이 같으면 처리를 나누지 않고 로그만 가른다.
- **읽은 엔티티를 그대로 저장하는 것으로 대신하지 마라.** 그 패턴이 통하는 자리도 있으나, 이 저장소의
  트랜잭션 단위작업은 식별자를 받아 자기 트랜잭션에서 다시 읽는 형태로 통일돼 있다.

---

### 1.6 잠금 뒤 읽기가 잠금 앞 캐시에서 오지 않는다

**행을 잠근 뒤 읽는 값은 언제나 최신 커밋본이다.** 요청 단위 영속성 컨텍스트(`open-in-view`)를 껐기 때문에 성립한다(→ PR#340). 트랜잭션마다 컨텍스트가 새로 열려, 잠금 전에 같은 행을 읽었더라도 그 조회가 캐시를 남기지 못한다.

이 전제가 없으면 다음이 조용히 깨진다.

```
[usecase] 경로를 고르려고 주문을 읽는다        ← 잠금 없음. 1차 캐시에 적재
[tx]      주문 행을 잠근다
          품목을 읽는다                        ← 잠금 앞 캐시에서 온다. 낡은 값
          총량을 판정한다                      ← 이미 다른 요청이 올린 수량이 안 보인다
```

**잠금 대상이 행 하나이고 자식은 지연 로딩으로 읽는 설계에서 특히 그렇다.** 자식 행까지 잠금이 번지지 않게 일부러 그렇게 두므로, 자식이 최신인 것은 "잠금 획득 이후에 처음 읽는다"에만 기댄다. 앞선 조회가 자식을 함께 가져오면(fetch join) 그 순서가 깨진다.

- **순서를 규칙으로 지키지 않고 설정으로 불가능하게 만든다.** 규칙은 새 경로가 어겨도 경합에서만 드러나지만, 설정은 어길 자리가 없다.
- **`open-in-view`는 프로필 공통 설정에 둔다.** 프로필별로 적으면 검증이 도는 프로필만 옛 값으로 남아 운영과 갈리고, 그러면 이 의존을 재현할 수단이 없어진다.
- **검증이 이것을 확인하지는 못한다.** 통합·동시성 검증이 usecase를 직접 불러 요청 경계를 지나지 않으므로, 이 설정은 그 검증에서 켜져 있든 꺼져 있든 작동하지 않는다. 안전의 근거는 지연 로딩 연관을 헤아린 대조이지 검증 통과가 아니다.
- **1.4와 짝이다.** 1.4가 "판정을 통과시킨 쪽이 자기 행을 바꾸는가"를 다룬다면, 여기는 "그 판정이 읽는 값이 최신인가"를 다룬다. 둘 중 하나만 있으면 총량 판정이 새는 창이 남는다.

---

## 2. 레이어 구조 — 책임을 셋으로 분리

`#243`의 잘못은 "트랜잭션 단위작업"과 "충돌 정책 결정"을 한 메서드에 뭉쳐서
catch가 tx 안으로 들어갈 수밖에 없었던 것이다. 이를 분리한다.

```
[C] Orchestrator / UseCase (tx 없음)  ── 충돌 정책을 소유 (전파/skip/retry 선택)
        │   여기서 도메인 예외를 catch (tx 경계 밖 → rollback-only 무관)
        │     · skip 정책 → 같은 Service 안의 private 메서드로
        │     · retry 정책 → skip과 동일 기준 (한 곳이면 private, 여러 곳이면 helper)
        ▼
┌─────────────────────────────────────────────┐
│ [A] tx 단위작업 Service (@Transactional, 별도 빈) │  ← 트랜잭션 경계
│      find + guard + write, 충돌 시 catch 안 함 │
│        ▼                                       │
│      repo.saveChecked()  (saveAndFlush)        │
└─────────────────────────────────────────────┘
        ▼
[Adapter] OptimisticLockException → PaymentException 변환 throw
```

> 충돌 반응(skip/retry)을 담는 별도 레이어를 **꼭 둘 필요는 없다.** skip은 보통 그것을 쓰는
> Service 안의 private 메서드로 충분하고, retry도 같은 기준이다(한 곳이면 private, 여러 곳이면 helper, 3.3~3.4). orchestrator는
> 그 private 메서드/ helper 를 골라 조립한다.

### 2.1 레이어 정의

| 역할 | 트랜잭션 | 책임 | 충돌을 만나면 |
|------|---------|------|-------------|
| **A. tx 단위작업 Service** | `@Transactional` | read + guard + write 원자 단위 | **절대 catch 안 함** → 도메인 예외 전파 → 깨끗이 rollback |
| **C. Orchestrator / UseCase** | 없음 | 여러 단계를 순서대로 엮음(보상 흐름 등) | 단계마다 **어떤 정책을 쓸지** 결정. skip·retry 모두 한 곳이면 private, 여러 곳이면 helper |
| **Adapter** | — | 기술 예외 → 도메인 예외 변환 | `saveAndFlush` + catch + 변환 throw |

> 충돌 반응(skip/retry)은 별도 정식 레이어가 아니다. **skip**은 그것을 쓰는 Service 안의 private
> 메서드로, **retry**도 같은 기준(한 곳이면 private, 여러 도메인이 공유하면 helper)으로 둔다. orchestrator는 이들을 골라 조립한다.

> **용어 주의**: "Orchestrator / UseCase / tx 단위작업"은 정해진 표준 레이어가 아니라,
> **application 층 내부를 이 문제에 맞게 쪼갠 역할 이름**이다. 현업 표준 골격은
> `presentation → application → domain ← infrastructure`이고, 위 셋은 전부 넓게는 **application service**다.
> 유스케이스(=application 층의 한 단위 작업: "승인한다", "보상한다", "대사를 돌린다")를
> 어떻게 클래스로 쪼갰는지의 결과일 뿐이다.

### 2.2 빈 분리는 필수 (self-invocation 함정)

B의 catch가 tx 밖에 있으려면, A의 `@Transactional` 프록시가 반드시 적용돼야 한다.
이는 **B → A 호출이 Spring 프록시 경계를 넘어야** 한다는 뜻 = A와 B는 **서로 다른 빈**이어야 한다.

> 같은 빈이면 self-invocation으로 `@Transactional`이 무시되어, A가 caller의 tx(또는 무 tx)에서
> 돌아 다시 rollback-only 오염이 일어난다. 같은 이유로 대사 루프의 `processOne`도 `reconcile`과
> **다른 빈**이어야 건별 독립 tx가 된다.

---

## 3. 코드 스케치

### 3.1 A. Transition Service (tx 단위작업) — service 패키지

```java
@Service
class PaymentService {   // application/service/ — tx 단위작업, 독립 빈

    private final PaymentRepository repo;   // domain port

    @Transactional
    public void markUnknown(Long id) {
        Payment p = repo.findById(id)
                        .orElseThrow(() -> new PaymentException(PAYMENT_NOT_FOUND));
        p.markUnknown();                    // 가드 위반 시 PAYMENT_STATUS_TRANSITION_NOT_ALLOWED throw
        repo.saveChecked(p);                // adapter: 충돌 → PAYMENT_CONCURRENTLY_MODIFIED 변환 throw
        // ↑ 충돌도 가드 위반도 catch하지 않고 그대로 전파시킨다. tx는 깨끗이 rollback된다.
    }

    @Transactional
    public void fail(Long id, ...)    { /* 동일 형태 */ }

    @Transactional
    public void expire(Long id, ...)  { /* 동일 형태 */ }
}
```

> **단위작업은 내부 식별자로 다시 로드한다.** 밖에서 온 값으로 한 건을 집는 조회는 소유 확인이 걸린
> 자리라 수를 늘리지 않고, 자기 aggregate의 대리키는 `id`로 부른다.

이 빈은 "정책을 모른다." 그냥 일을 하거나 도메인 예외를 던질 뿐이다.
가드 위반(`PAYMENT_STATUS_TRANSITION_NOT_ALLOWED`)과 버전 충돌(`PAYMENT_CONCURRENTLY_MODIFIED`)은
둘 다 "누가 이미 이 결제를 전이시켰다"는 같은 의미라, 양쪽 다 도메인 예외로 겉으로 드러난다.

**다른 도메인까지 바꾸는 트랜잭션만 클래스를 따로 둔다.** 결제 안에서 끝나는 전이는 인스턴스가 여럿이든
같은 도메인의 다른 타입을 함께 저장하든 이 한 클래스에 모은다 — 갈라 놓으면 클래스만 늘고 드러나는 것이
없다. 배치 기준은 `docs/conventions/package-structure.md`가 단일 출처다.

### 3.2 Adapter — saveAndFlush + 예외 변환

```java
@Component
class PaymentRepositoryAdapter implements PaymentRepository {

    private final PaymentJpaRepository jpa;

    // 충돌을 skip 등으로 처리해야 하는 경로 전용 — flush를 adapter 프레임 안으로 당겨와 충돌을 도메인 예외로 번역
    @Override
    public Payment saveChecked(Payment p) {
        try {
            return jpa.saveAndFlush(p);
        } catch (ObjectOptimisticLockingFailureException ex) {
            // 일반 충돌 코드로 변환 (의미 코드로 좁히지 않는다 — 4장 참고)
            throw new PaymentException(PAYMENT_CONCURRENTLY_MODIFIED);
            // 주의: catch 안에서 추가 DB 쓰기 금지 — 이 시점 tx는 rollback-only.
        }
    }

    // 순수 전파→409 경로와 순수 재시도 경로는 변환하지 않는다 — 충돌이 tx 경계 밖으로 그대로 전파되어
    // usecase가 DAO 추상 예외(OptimisticLockingFailureException)를 직접 잡거나(재시도)
    // GlobalExceptionHandler가 받는다(→409). 번역은 skip 분기 때만이다.
    @Override
    public Payment save(Payment p) {
        return jpa.saveAndFlush(p);
    }
}
```

> **구현이 즉시 flush를 하더라도 `save`라는 이름은 그것에 기대지 않는다는 뜻이다**(1.3). 번역을 하느냐는
> 이름과 catch 유무로 갈리지, `saveAndFlush`를 쓰느냐로 갈리지 않는다.

### 3.3 skip 정책 — 쓰는 Service 안의 private 메서드

skip("충돌이면 조용히 넘어감")은 보통 **그것을 쓰는 흐름 하나에만** 의미가 있다. 별도 클래스로
빼지 말고 그 Service 안의 private 메서드로 둔다. 흐름 바로 옆에 있어 "이 skip이 왜 허용되는지"의
맥락이 코드에 남고, 클래스·빈·주입이 안 늘어난다.

```java
// application/usecase/ — 환불 발송 orchestrator, tx 없음 (외부 호출은 tx 밖, DB 쓰기만 짧은 tx — → PR#97)
@Component
class ExecuteRefundUseCase {

    private static final Set<PaymentErrorCode> SKIPPABLE = EnumSet.of(
        REFUND_CONCURRENTLY_MODIFIED,          // 버전 충돌 = 누가 이미 전이시킴
        REFUND_STATUS_TRANSITION_NOT_ALLOWED   // 가드 위반 = 이미 다른 상태
    );

    private final RefundService refundService;   // 별도 빈 (프록시 위해 필수)
    private final PaymentGatewayPort gateway;

    public RefundStatus send(Payment payment, Refund refund, PgCallSource source) {
        Refund calling = beginCall(refund);      // 충돌이면 아래에서 조용히 물러난다
        if (calling == null) {
            return refund.getStatus();           // 이긴 쪽이 지금 부르고 있다 — 두 번 보내지 않는다
        }
        return dispatch(payment, calling, source);   // 결제사 호출 (tx 밖)
    }

    // 이 흐름에서만 의미 있는 skip 정책 → private. catch는 tx 경계 "밖"(이 메서드엔 @Transactional 없음)
    private Refund beginCall(Refund refund) {
        try {
            return refundService.markInProgress(refund.getId(), now());  // 여기서 tx 열리고 닫힘
        } catch (PaymentException e) {
            if (SKIPPABLE.contains(e.getErrorCode())) {
                log.info("부르기 직전 전이에 밀려 환불을 부르지 않는다 refundId={} 사유={}",
                    refund.getId(), e.getErrorCode());
                return null;                     // 흡수 = 이 흐름의 정책
            }
            throw e;                             // 예상 밖이면 전파
        }
    }
}
```

> **별도 클래스로 빼는 건 skip을 여러 Service가 공유할 때만.** 한 흐름에서만 쓰면 private이 더 단순하고,
> "각 클래스가 자기 책임 코드를 자기 안에 명시한다"는 배치 원칙(`docs/conventions/package-structure.md`)에도
> 맞는다. 두 번째 사용처가 생기는 순간 추출하면 된다.

### 3.4 retry 정책 — skip과 같은 기준 (한 곳이면 private, 여러 곳이면 helper)

retry의 배치 기준은 skip과 **동일**하다 — 쓰는 곳이 하나면 private 메서드, 여러 곳이면 추출. retry라고
무조건 helper로 빼는 게 아니다.

> **아직 이 저장소에 retry 루프는 없다.** 아래 둘은 고경합이 실제로 생겼을 때 어느 모양으로 둘지의 기준이다.

**한 곳에서만 쓰면 → private 메서드** (예: 재고 차감에서만 재시도)

```java
@Component
class DecreaseStockUseCase {   // application/usecase/
    private final DecreaseStockService txService;   // application/service/ — 별도 빈 (프록시 위해 필수)

    public void decrease(Long id, int qty) { decreaseWithRetry(id, qty, 3); }

    // retry를 private으로 — 한 곳뿐이면 이게 더 명시적
    private void decreaseWithRetry(Long id, int qty, int maxAttempts) {
        for (int attempt = 1; ; attempt++) {
            try {
                txService.decrease(id, qty);   // 매 시도 새 tx (별도 빈 → 프록시 → 새 tx → fresh read)
                return;
            } catch (OptimisticLockingFailureException e) {   // 순수 재시도 — DAO 추상 예외를 직접 키로(번역 안 함)
                if (attempt >= maxAttempts) throw e;
                // 짧은 backoff + jitter
            }
        }
    }
}
```

> 함정 하나: retry 루프가 부르는 대상은 **별도 빈**이어야 한다. 자기 클래스의 다른 메서드를 부르면
> self-invocation으로 tx 프록시가 안 먹어 "매 시도 새 tx"가 깨진다. 대상이 별도 빈인 한 private retry도 안전하다.

**여러 도메인에서 쓰면 → 범용 helper** (재고·장바구니·결제가 같은 retry를 공유)

같은 루프·maxAttempts·backoff를 복붙하게 되면 그때 추출한다. 특정 Service의 책임이 아니므로
`support/`·`common/` 등에 둔다.

```java
@Component
class OptimisticRetry {   // support/ 또는 common/
    <T> T execute(int maxAttempts, Supplier<T> txUnit) {
        for (int attempt = 1; ; attempt++) {
            try {
                return txUnit.get();                  // 매번 새 tx (tx 단위작업 호출)
            } catch (OptimisticLockingFailureException e) {  // 순수 재시도 — DAO 추상 예외를 키로(번역 없이 전파된 것)
                if (attempt >= maxAttempts) throw e;
            }
        }
    }
}
// 호출: retry.execute(3, () -> decreaseStockService.decrease(id, qty));
```

> skip이든 retry든 같은 규칙이다: **한 곳이면 private(흐름 옆에 명시), 여러 곳이면 추출.**
> retry가 skip보다 추출 빈도가 높은 건 "retry는 마침 여러 도메인이 쓰는 경우가 잦아서"일 뿐,
> retry라서 항상 helper인 것은 아니다.

---

## 4. 충돌 정책 3종 — 어디서 갈리나

> 핵심 원칙: **충돌 정책은 엔티티/리포지토리의 속성이 아니라 use-case의 속성이다.**
> 그래서 tx 단위작업은 정책을 모르고, **orchestrator가 매번 결정**한다.
> 같은 전이 단위작업이 호출 맥락에 따라 세 정책으로 갈린다.

| 정책 | 어디서 | 언제 | 어떻게 |
|------|--------|------|--------|
| **전파(기본)** | 코드 없음 | 클라이언트가 요청 전체를 재시도하면 되는 경우 | **변환 없이** 전파된 DAO 추상 예외를 GlobalExceptionHandler가 받아 → 409 (5.1) |
| **skip(best-effort)** | 쓰는 Service의 private 메서드 (tx 밖) | "충돌=이미 처리됨=내 작업 무의미" | 도메인 예외 catch → 로그 → 계속 |
| **retry** | 별도 헬퍼 (tx 밖) | 재고·장바구니 같은 정당한 고경합 | **단위작업 전체를 새 tx로 재실행**(매 시도 fresh read) |

### 4.1 호출 맥락별 매핑

- **회원 요청** → 전이 단위작업을 직접 호출, catch 안 함 → 충돌은 409.
- **결제사를 부르기 직전 전이** → private skip → 충돌·가드 위반이면 부르지 않고 물러난다. 진 것이 곧 "이긴 쪽이 지금 부르고 있다"는 뜻이라, 그대로 부르면 같은 요청이 두 번 나간다.
- **결제사 응답을 반영하는 전이** → private skip → 그 사이 다른 주체가 먼저 옮겼으면 그대로 둔다. 루트에 값을 함께 남기는 전이라면 그 루트 행의 충돌도 같은 자리로 오고, 처리도 같다. 돈이 어떻게 됐는지는 대사가 이력으로 확정한다.
- **후처리 배치 루프** → 건별 처리를 별도 빈의 자기 tx로 두고 루프에서 건별 try-catch로 격리(skip-and-continue).

### 4.2 retry 헬퍼 (코드는 3.4 참조)

retry는 skip과 같은 기준으로 배치한다(한 곳이면 private, 여러 곳이면 helper, 3.4). 결정적인 두 가지:

1. 죽은(rollback-only) tx 안에서는 재시도 못 한다 → **반드시 새 tx로 재진입**(단위작업 통째로 재호출).
2. 엔티티도 **시도마다 새로 find**(stale 엔티티 재사용 금지).

> **주의**: retry가 무엇을 키로 잡는지는 그 경로가 번역을 하느냐에 달렸다.
> - **순수 재시도**(번역 없음): DAO 추상 예외 `OptimisticLockingFailureException`을 tx 경계 밖에서 직접 잡는다. 번역이 없다.
> - **skip 분기를 위해 번역하는 경로**: adapter가 이미 도메인 예외로 변환했으므로 `@Retryable(ObjectOptimisticLockingFailureException.class)`는 안 먹는다(이미 변환됨) — 재시도한다면 도메인 충돌 코드를 키로 삼는다.
> 어느 쪽이든 orchestrator가 "재시도 가능한 충돌"과 "비즈니스 규칙 위반"을 구분한다.

---

## 5. 도메인 예외 매핑 — 일반 코드 vs 의미 코드

### 5.1 변환은 충돌을 구분해 처리하는 경로에서만

adapter에서 `OptimisticLockException`을 도메인 예외로 변환하는 것은 코드베이스 패턴(`saveChecked`)과
일관되며 경계를 지킨다 — domain은 어떤 영속성 예외도 모르고, application은 구현체 예외에 의존하지 않는다(DAO 추상 예외는 허용).
**단, 변환은 충돌을 skip 등으로 처리해야 하는 경로에서만** 한다. 순수 전파→409 경로와 순수 재시도 경로는 변환 없이,
usecase가 DAO 추상 예외(`OptimisticLockingFailureException`)를 직접 잡거나 GlobalExceptionHandler까지 올려보낸다.

### 5.2 @Version은 행 단위지 컬럼 단위가 아니다

버전 충돌은 "이 행이 내가 읽은 뒤 누군가 커밋했다"만 알려줄 뿐, **어느 컬럼/어느 연산이 충돌했는지는
알려주지 않는다.** 그 행의 모든 전이가 같은 version을 올리기 때문이다.
"A 컬럼 충돌 vs B 컬럼 충돌" 구분은 @Version으로는 **원천적으로 불가능**하다.
(그게 진짜 필요하면 @Version이 틀린 도구 → 조건부 UPDATE나 관심사별 별도 version 컬럼.)

### 5.3 매핑 granularity 원칙

**정책이 갈라지는 단위로 매핑하라. 더 잘게도, 더 굵게도 하지 마라.**

- 버전 충돌은 보통 정책이 하나(skip 또는 retry)라서 → **엔티티마다 일반 충돌 코드 하나로 충분**
  (`PAYMENT_CONCURRENTLY_MODIFIED`·`REFUND_CONCURRENTLY_MODIFIED`). 코드를 엔티티별로 가르는 것은
  로그에서 어느 행이 밀렸는지 바로 보이기 때문이지, 정책이 갈려서가 아니다.
  (단, 진단용으로 엔티티 타입 + id는 예외에 실어라.)
- **버전 충돌과 unique 위반은 절대 한 코드로 합치지 마라.** 정책이 다르다
  (unique=중복→보상, version=재시도/skip). `PAYMENT_DUPLICATE`(unique)와
  `PAYMENT_CONCURRENTLY_MODIFIED`(version)는 별개로 유지.
- 정책 레이어가 "충돌 났는데 *지금 상태가 뭔지* 알아야" 분기하는 경우 → **예외에 담지 말고 재조회(fresh read)**.
  이긴 트랜잭션이 어떤 상태로 커밋했을지 예외가 신뢰성 있게 못 담는다.
  → "충돌 예외 = 누가 옮겼으니 멈춰", "어디로 옮겼는지 알아야 하면 = 다시 읽어"로 분리.

### 5.4 의미 코드("이미 ~됨" 류)는 전제가 좁다 — 기본값으로 삼지 마라

충돌을 "이미 ~됨" 같은 의미 코드로 번역할 수 있으려면, 그 경로에서 **버전 충돌을 일으킬 수 있는 동시
쓰기가 그 의미 하나뿐**이라 "버전 충돌 = 그 의미"가 **1:1로 성립**해야 한다.

**이 전제는 코드가 커지면 조용히 깨진다.** 같은 행에 다른 동시 쓰기 경로(예: 메모 수정, 시각 갱신)가
하나만 추가돼도:

```
T1: 행을 읽음 (version=5)
T2: 같은 행의 메모를 수정하고 commit (version=6)   ← 그 의미의 전이가 아니다
T1: version=5로 UPDATE 시도 → 충돌
    → 실제론 "이미 ~됨"이 아닌데 코드는 무조건 그 의미 코드를 던짐  ← 거짓 양성
```

더 나쁜 건 이게 **컴파일 에러로 안 잡힌다**는 점이다. 보이지 않는 결합이라 유지보수 리스크가 고약하다.

**권장 디폴트**: 충돌은 일반 코드(`CONCURRENTLY_MODIFIED`)로 정직하게 던지고,
상태가 필요하면 **재조회로 판정**한다. 전제에 안 기대고, 동시 쓰기 경로가 늘어도 안 깨진다.

**의미 코드를 써도 견고한 예외 케이스**(전제가 아니라 구조/도메인이 1:1을 보장할 때):

- 충돌 단위가 의미 단위와 구조적으로 일치 — 예: 조건부 UPDATE(`WHERE status='AVAILABLE'`)로
  그 경합만 떼어내면 `0행 = 진짜 그 의미`가 **보장**된다.
- 엔티티가 도메인상 단일 목적인 게 자명 — 일회성 토큰 소비, 멱등 키 점유 등.

> **지금 이 저장소에는 의미 코드가 없다.** 결제도 환불도 같은 행에 동시 쓰기 경로가 여럿(회원 요청·
> 후처리 배치·승인 확정)이라 1:1이 애초에 성립하지 않는다. 일반 코드 + 재조회로 간다.

---

## 6. 트랜잭션 경계를 어디에 두나

1. **트랜잭션은 service 패키지(tx 단위작업)에서만 관리.** 한 트랜잭션 = **"불변식이 원자적으로 성립해야 하는 최소 집합"**.
   - 대개 한 애그리거트지만 **항상은 아니다.** 승인 확정은 `payment.succeed()`와
     `order.completePayment()`가 **반드시 함께 커밋**돼야 하므로(중간 상태가 보상 불가능) 두 애그리거트를
     한 tx로 묶는다. order 행은 `findByIdForUpdate`(비관 락)로 직렬화, payment는 @Version(낙관 락)으로
     전이 가드 — 한 tx 안에 락 전략을 섞어도 된다.
   - 디시플린은 "무조건 1애그리거트"가 아니라 **"원자성이 필요한 최소 집합까지만 묶고, 그 이상(많은
     애그리거트, 외부 호출)으로 번지지 않게 한다"**.

2. **orchestrator는 트랜잭션을 절대 열지 않는다.** (기존 보상 경계 결정 그대로, → PR#97·PR#118·PR#125)
   외부 호출과 단계별 독립 commit을 순서대로 호출만 하고, 한 단계 실패가 이전 단계를 롤백하지 못하게 한다.

3. **충돌 정책은 orchestrator에서만 결정.** tx 단위작업은 정책을 모른다.

### 6.1 두 단위작업을 한 tx로 묶고 싶을 때 — usecase가 아니라 service 패키지에서

각 tx 단위작업이 자기 `@Transactional`을 갖는데, 두 개를 **반드시 함께 커밋**시키고 싶을 때가 있다
(`payment.succeed()` + `order.completePayment()`처럼 중간 상태가 보상 불가능한 경우). 이때 **usecase에
`@Transactional`을 달면 안 된다.**

```java
// ✗ usecase에 @Transactional — 하면 안 됨
@Component
class RequestApprovalUseCase {   // application/usecase/
    @Transactional                  // ← usecase가 tx를 열게 됨
    public void approve(...) {
        gateway.approve(...);       // ← 외부 호출이 tx 안으로 빨려들어감 ("외부 호출은 tx 밖" 규칙 위반!)
        paymentService.succeed(...);
        orderService.complete(...);
    }
}
```

문제 둘: (1) "usecase는 tx를 안 연다"는 규칙(ArchUnit 강제)이 깨진다. (2) usecase엔 보통 PG 호출 같은
외부 호출이 섞여 있어, tx를 달면 그 외부 호출이 트랜잭션 안으로 들어가 행 락을 잡은 채 PG를 기다린다("외부 호출은 tx 밖" 규칙 위반).

대신 **함께 커밋할 둘을 감싸는 전용 메서드를 `service` 패키지에 만들고 거기에만 tx를 단다.**

```java
// ✓ 두 애그리거트를 한 tx로 묶는 전용 단위작업 — application/service/
@Service
class PaymentApprovalService {
    @Transactional   // ← tx는 여기. 딱 두 DB 쓰기만 감쌈
    public void complete(Long id, Long orderId, ...) {
        Order order = orderRepo.findByIdForUpdate(orderId);   // 비관 락 — 결제를 읽기 전에 잠근다
        Payment payment = paymentRepo.findById(id).orElseThrow(...);
        payment.succeed(...);          // 낙관 락(@Version)
        order.completePayment();
        // 둘 다 이 tx 안에서 함께 커밋 — 원자성
    }
}

// usecase는 호출만 (tx 없이)
gateway.approve(...);                            // 외부 호출 (tx 밖)
approvalService.complete(id, orderId, ...);      // 묶인 tx 호출
```

두 가지를 지킨다:
- **묶음 메서드는 다른 tx 서비스를 부르기보다 리포지토리/도메인 객체를 직접 다뤄 한 메서드 안에서 완결한다.**
  묶음 메서드가 결제 서비스와 주문 서비스를 각각 부르면 REQUIRED라 합류는 하지만, 그 서비스들이 독립
  호출도 되는 거라 책임이 모호해진다. 한 메서드 안에서 `payment.succeed()` / `order.completePayment()`를
  직접 부르는 게 깨끗하다.
- 한 tx 안에 **락 전략을 섞어도 된다**(order는 비관, payment는 낙관). 경합 지점은 비관으로 직렬화,
  전이 가드는 @Version으로.

> 원칙 한 줄: **tx 경계는 "함께 커밋돼야 하는 것들"을 감싸는 메서드에 달리고, 그 메서드는 `service`
> 패키지에 산다.** 결제 안에서 끝나면 `PaymentService`의 전이 메서드, 주문까지 묶으면
> `PaymentApprovalService.complete` — 둘 다 service 패키지의 메서드이고, 묶는 단위만 다르다.

### 6.2 동기·비동기 모두에서 동일하다

"tx는 service 패키지에서만 연다"는 규칙은 **동기·비동기와 무관하게 유지된다.** 비동기는 tx 경계의 위치를 옮기는 게 아니라, **여러 tx를 잇는 방식**만 바꾼다.

| | tx는 service에서만? | 흐름을 잇는 주체 | 진입점 |
|---|---|---|---|
| 동기 | 예 | orchestrator(`usecase`)가 같은 스레드에서 순서대로 호출 | Controller |
| 비동기 | 예 | 메시지 브로커(Kafka)가 다른 스레드/시간에 연결 | `@KafkaListener`(consumer) |

비동기로 가면 한 흐름이 여러 tx로 쪼개지지만, 각 조각도 여전히 "진입점(consumer) → tx 단위작업"이다. 추가로 신경 쓸 것은 메시지 중복 전달 대비 **멱등성**뿐이며, 이는 "tx를 어디서 관리하나"가 아니라 "tx 안 작업을 멱등하게 짜나"의 문제다.

> 패키지명 주의: tx 단위작업 묶음을 `application/service/`로 둔다(클래스명도 `…Service`). `service`는 평이해서
> "여기만 tx를 연다"는 의도가 이름에 안 드러나므로, 그 의도는 패키지 주석과 ArchUnit("@Transactional은 service에만")으로
> 보완한다. 대안으로 `transaction`/`tx`처럼 의도를 직접 드러내는 이름도 가능하다.

---

## 7. 두 가지 도구 — 낙관 락(catch) vs 조건부 UPDATE

충돌을 다루는 방법은 둘이다. **어느 하나가 기본이고 다른 하나가 예외가 아니다.** 둘은 트레이드오프 관계이고,
**전이의 성격**에 따라 고른다.

| | 낙관 락 + catch | 조건부 UPDATE |
|---|---|---|
| 충돌 표현 | **예외**(`OptimisticLockException` → 도메인 예외) | **숫자**(`affected rows = 0`) |
| 전이 로직 위치 | **엔티티 메서드**(도메인 안) | **SQL**(repository) |
| read-modify-write | 읽고 → 가드 → 쓰기(버전 검증) | 단일 원자 UPDATE(가드를 WHERE에) |
| 동시성 메커니즘 | @Version 행 버전 비교 | InnoDB 행 락(X-lock) + WHERE 가드 |
| tx 딜레마 | catch 위치를 tx 밖으로 빼야 함(1·2장) | 예외가 없어 딜레마 자체가 없음 |
| 풍부한 불변식 | **강함**(엔티티가 표현) | 약함(SQL로 끌어내려야 함, DDD 냄새) |

핵심은 **상호 배타가 아니라 적합도**다. 같은 코드베이스에서 전이마다 다른 도구를 써도 된다.

### 7.1 낙관 락 + catch — 전이가 도메인 로직을 품을 때

다음 중 하나라도 해당하면 낙관 락이 맞다. 이게 이 코드베이스의 주력이다.

- **전이가 단순 대입이 아니다.** 현재 상태에 따라 다음 상태/필드를 계산하는 불변식이 있다(`payment.succeed()` 등).
  이걸 SQL `SET`으로 옮기면 도메인 로직이 repository로 샌다.
- **여러 필드를 함께 바꾸고 그게 엔티티 불변식으로 묶여 있다**(status + respondedAt + failDetail 등).
- **도메인 이벤트/후처리가 엔티티 전이에 걸려 있다.**
- **여러 애그리거트가 한 tx에 얽힌다**(승인 확정: `payment.succeed()` + `order.completePayment()` → 낙관/비관 락 혼용).

이때 1~3장의 설계(tx 단위작업이 전파, orchestrator가 tx 밖에서 private 메서드로 catch)를 그대로 적용한다.

### 7.2 조건부 UPDATE — 전이가 단순 멱등 플립일 때

전이가 "현재 status가 X일 때만 Y로 바꾸는" 단순 플립이고 도메인 로직을 거의 안 품으면, 조건부 UPDATE가
충돌을 **예외에서 숫자로** 바꿔 1·2장의 딜레마(catch 위치, rollback-only)를 통째로 없앤다.

> **지금 이 저장소는 조건부 UPDATE를 전이에 쓰지 않는다.** 아래는 그 도구를 고를 때의 모양이다.

```java
@Modifying(clearAutomatically = true, flushAutomatically = true)
@Query("update Payment p set p.status = 'UNKNOWN', p.version = p.version + 1, ... " +
       "where p.id = :id and p.status = 'IN_PROGRESS'")
int markUnknownIfInProgress(@Param("id") Long id, ...);
// 반환 0 = 이미 누가 전이함 → skip (예외 없음), 1 = 완료
```

가드("응답을 기다리는 중일 때만")를 SQL에 **원자적으로** 넣어 read-modify-write 레이스도 `OptimisticLockException`도
아예 없앤다. orchestrator는 반환값만 보고 진행 → 예외가 없으니 rollback-only도 없고,
같은 tx 안에서 해도 `UnexpectedRollbackException`이 안 난다.

> 주의: 여러 필드를 보더라도 **셀 수 있는 단순 조건**이면 여전히 조건부 UPDATE가 가능하다
> (`WHERE status='IN_PROGRESS' AND amount=:expected`). 갈림길은 "WHERE 조건이 복잡하냐"가 **아니라**
> "전이가 단순 플립이냐, 도메인 로직을 품었냐"다.

#### 동시성 메커니즘 (@Version 아님, InnoDB 행 락 + WHERE 가드)

```
T1: UPDATE ... WHERE id=X AND status='IN_PROGRESS'   -- 행 X에 X-lock 획득
T2: 같은 UPDATE 실행 → 같은 행 X-lock 요청 → 대기(blocked)
T1: commit → 행은 status='UNKNOWN'
T2: unblock → 최신 커밋본을 재평가(UPDATE는 스냅샷이 아닌 latest committed를 읽음)
    → status가 'IN_PROGRESS' 아님 → WHERE 불일치 → 0 rows affected
```

- "하나만 동작, 진 쪽은 커밋 전까지 락 대기"가 맞다.
- 단 **진 쪽은 예외를 안 받고 `affected rows = 0`을 받는다** — 충돌이 "예외"에서 "0이라는 숫자"로 바뀐다.
- 격리 수준(RC/RR)과 무관하게 net 결과는 동일(UPDATE는 항상 최신 커밋본에 대해 동작).

#### 주의 3가지

- **짧게.** 행 X-lock은 holder가 commit할 때까지 잡힌다. 그 사이 PG 같은 외부 호출을 끼우면
  대기자가 `innodb_lock_wait_timeout`에 걸린다 → 다시 "외부 호출은 tx 밖" 규칙(→ PR#97).
- **managed @Version 엔티티와 섞지 마라.** 같은 영속성 컨텍스트에 그 Payment를 managed로 로드해두고
  bulk `@Modifying`을 날리면 이후 stale version 불일치가 날 수 있다 →
  `@Modifying(clearAutomatically=true, flushAutomatically=true)` 또는 managed 인스턴스를 들고 있지 말 것.
- 조건부 UPDATE는 **전이 로직을 SQL로 끌어내린다**(DDD 냄새). 이 비용이 단순 플립에선 작지만,
  로직이 두꺼워지는 순간 커진다.

### 7.3 선택 기준 정리

| 상황 | 선택 | 이유 |
|------|------|------|
| 전이가 도메인 로직을 품음(계산된 다음 상태, 여러 필드 일관 변경, 도메인 이벤트) | **낙관 락 + catch** | 엔티티가 불변식을 표현, 로직이 domain에 남음 |
| 여러 애그리거트 + 불변식이 얽힘 (승인 확정) | **낙관/비관 락 + 한 tx** | 원자성 최소 집합을 한 tx로 |
| 전이가 단순 멱등 status 플립 | **조건부 UPDATE** | 충돌이 예외→0행, 딜레마 소멸 |
| 고경합 카운터성 (Stock/Cart 차감) | **낙관 락 + retry** | 정당한 동시 갱신을 재시도로 수렴 |

> 트레이드오프 한 줄: **조건부 UPDATE는 충돌을 "예외→0행"으로 바꿔 tx 딜레마를 없애주지만,
> 그 대가로 전이 로직을 SQL로 끌어내린다.** 그 대가가 단순 플립에선 이득, 도메인 로직이 두꺼우면 손해다.
> 그래서 "조건부 UPDATE를 기본으로" 가 아니라 **"전이 성격을 보고 둘 중에서 고른다"** 가 맞다.
> 이 코드베이스의 주력은 낙관 락 + catch(1~3장)이고, 조건부 UPDATE는 단순 멱등 플립에서 선택하는 도구다.

---

## 8. #243이 위반한 것 → 본 설계가 바로잡는 것

| # | #243의 문제 | 위반한 패턴 | 본 설계의 교정 |
|---|------------|------------|---------------|
| 1 | application이 구현체 충돌 예외를 직접 catch | 구현체 예외는 안쪽에 노출 안 함(DAO 추상 예외는 허용) | adapter가 도메인 예외로 번역(충돌을 구분해 처리할 때만), **상위는 도메인 예외 또는 DAO 추상 예외**로 다룬다 |
| 2 | `@Transactional` 제거 | 단계별 독립 commit | tx 단위작업에 `@Transactional` 유지, **catch는 tx 밖**으로 이동 |
| 3 | 흡수(skip)를 tx 안에 도입 | 충돌=전파, 흡수 안 함(rollback-only) | 흡수는 유지하되 **orchestrator 레이어(tx 밖)로 재배치** |

> 이 설계는 기존 주석("approve가 race window에서 이미 SUCCEEDED여도 PG cancel은 멈추지 않는다")의
> 의도를 **구조적으로 강제**한다: tx 단위작업은 던지고 / orchestrator의 private skip이 흡수하고 / 보상은 계속.
> 예전엔 tx 안 in-line catch에 의존하던 의도가 이제 레이어 책임으로 표현된다.

---

## 9. 배경 지식 — 무엇을 공부하면 되나

이 코드베이스는 **이미 헥사고날(포트앤어댑터)**이다("domain에 repository 인터페이스(port),
infrastructure에 구현(adapter)", "application은 구현체 예외에 의존 안 함 — DAO 추상 예외는 허용"). 새 패러다임이 아니라
**이미 쓰는 것의 이름·원리 정리** 차원이라 짧게 봐도 된다.

다만 헥사고날은 **트랜잭션 경계나 동시성 충돌 정책을 직접 다뤄주지 않는다.** 이번 문제의 알맹이는:

- **Spring 트랜잭션**: 전파(REQUIRED / REQUIRES_NEW), 프록시 self-invocation,
  rollback-only / `UnexpectedRollbackException`.
- **JPA 낙관 락**: `@Version`의 **행 단위** 의미, **flush 시점**.

헥사고날은 "클래스를 어디 두나"의 골격을 주고, 위 두 묶음이 "그 안에서 트랜잭션·충돌을 어떻게 다루나"의
알맹이를 준다.
