# 로깅 컨벤션

백엔드 application 로그(`com.commerce.*`)를 쓰고 운영하는 규칙이다. `logback-spring.xml`과 MDC 처리 코드는 이 규칙을 따른다.

---

## 핵심 원칙

자세한 기준은 아래 본문에 있다.

- **레벨**: 5xx 시스템 예외·보상 1차 = ERROR. 503은 예외 처리기가 ERROR로 남기지 않는다(3장 표의 Infrastructure 칸). 운영 주목 4xx(반복 401/403, 결제 검증 실패)·보상 2차·외부 retry·`OptimisticLockingFailureException`(409) = WARN. 도메인 상태 전환(주문 생성/취소, 결제 승인 등) = INFO. **일상 4xx(재고 부족 등)는 무로그.**
- **포맷**: SLF4J placeholder `{}`만 사용. 문자열 concat(`"... " + id`) 금지. 예외는 마지막 인자로 넘겨 stack 자동 출력(`log.error("주문 실패 orderId={}", id, e)`). `e.getMessage()`만 넣기·`e.printStackTrace()` 금지. 단, 503을 알아챈 자리의 WARN은 예외 메시지만 싣는다(3장 표의 Infrastructure 칸).
- **레이어 책임**: Controller·Domain은 로그 없음. Application은 유스케이스 INFO. Infrastructure는 외부 호출 실패·retry. 예외 로깅은 `GlobalExceptionHandler`가 일괄(Application/Adapter는 직접 안 남김, 보상 catch 1·2차와 503을 알아챈 자리는 예외).
- **마스킹**: 식별자는 `memberId`로 통일. 이메일은 원칙적 무로그(불가피하면 `a***@b.com`). password·token은 평문·해시 모두 금지. `Authorization` 헤더는 제거 또는 `Bearer ***`.
- **로거·메시지**: `@Slf4j`(Lombok) 사용, 로거명은 클래스 FQN. 메시지 본문은 한국어, 식별자(`orderId` 등)는 영어. 이벤트는 "명사형+상태"(`주문 생성`, `결제 승인 완료`).
- **MDC**: Filter가 `traceId`·`memberId` push. 정리는 스코프 경계에 따라 2-규칙이다 — 최외곽 요청 필터가 요청 끝에 `MDC.clear()`로 스레드 스코프를 통째 정리하고 그 안쪽 nested 스코프(도메인 키·비동기 경계 복원분)는 자신이 push한 키만 remove한다. 비동기 경계(Kafka/Outbox)는 명시 전파.

---

## 1. 목적과 범위

### 정하는 것
- 로그 레벨 기준 (ERROR/WARN/INFO/DEBUG)
- 레이어별 로그 책임 (Filter/Controller/Application/Domain/Infrastructure)
- 예외 로깅 표준 (4xx/5xx 분리, stack trace 포함 시점)
- 민감 정보 마스킹 (GDPR/PIPA 기반)
- 로거 네이밍·메시지 작성·MDC 운영 규칙
- 출력 포맷 (콘솔 텍스트 / 파일 JSON)

### 정하지 않는 것
- `logback-spring.xml`의 구체 설정값(환경별 ROOT 레벨, appender 구성, 파일 롤링 정책 등). 설정 파일이 정본이다.
- 중앙 로그 수집 인프라(ELK, Loki 등)
- 로그 보관 기간의 구체 일수. 아직 정하지 않았다.

### 본 문서의 적용 대상
- **대상**: 우리 application 로그 (`com.commerce.*`)
- **범위 밖**: Tomcat access log, Hibernate SQL 출력, Spring framework 시작 로그 등 framework 로그 — `logback-spring.xml`에서 별도 logger 레벨로 침묵·노이즈 컨트롤

---

## 2. 로그 레벨 기준

| 레벨 | 사용 기준 |
|------|----------|
| **ERROR** | 5xx 시스템 예외(DB 무결성, DataAccess 부모, NPE 등. 503은 빠진다 — 3장 표의 Infrastructure 칸), 보상 흐름의 1차 예외, 외부 호출 완전 실패로 거래가 종료된 경우 |
| **WARN** | **운영 주목이 필요한** 4xx(반복 401·403, 결제 검증 실패 등), 보상 흐름의 2차 예외(덜 중요), 외부 호출 retry, 503을 알아챈 자리(3장 표의 Infrastructure 칸), `OptimisticLockingFailureException` 409 (낙관 락 충돌 — 정상 시나리오라 stack 없이 빈도만 주목, `docs/conventions/optimistic-lock.md`·`docs/conventions/exception.md`) |
| **INFO** | 도메인 비즈니스 이벤트 — 상태 전환(주문 생성/취소, 결제 승인/취소, 회원 가입, 재고 차감/복구 등) |
| **DEBUG** | 외부 API 요청·응답 본문, SQL 파라미터, 로컬·테스트 진단, Filter body 캐싱 옵션. **5장의 마스킹 패턴이 그대로 적용된다**(password·token 평문 노출 차단) |

### 4xx 처리 원칙
일상 비즈니스 4xx(재고 부족, 존재하지 않는 상품 조회, 이미 사용된 쿠폰 등)는 로그를 남기지 않는다. `GlobalExceptionHandler`가 일괄 판단해 운영 모니터링이 필요한 건만 WARN으로 분류한다. WARN 대상 4xx 목록은 4장에 있다.

### 환경별 ROOT 레벨 원칙
구체 수치(local=DEBUG, prod=INFO 등)는 `logback-spring.xml`이 정본이다. 이 문서는 원칙만 정한다.

- **local·test**: 더 상세하게 (디버깅·테스트 실패 원인 분석)
- **prod**: 더 조용하게 (디스크·노이즈 최소화)
- **외부 라이브러리**: noisy logger(`org.hibernate.SQL`, `io.netty`, Kafka consumer 등)는 운영에서 침묵 처리

---

## 3. 레이어별 로그 정책

| 레이어 | 로그 책임 | 예시 |
|--------|----------|------|
| **Filter/Interceptor** | HTTP 메타데이터 일괄(method, path, status, latency, traceId, memberId). body는 안 남김(마스킹·메모리 부담) | `REQUEST POST /api/orders traceId=abc memberId=42` / `RESPONSE 201 latency=88ms` |
| **Presentation (Controller)** | 직접 로그 남기지 않음 (얇은 위임 레이어) | — |
| **Application (Service)** | 유스케이스 시작·완료의 도메인 이벤트 INFO. 핵심 파라미터를 의미 있는 필드로 표현 | `log.info("주문 생성 orderId={} memberId={} itemCount={}", ...)` |
| **Domain** | 로그 없음 (순수 도메인 보호, SLF4J 의존 금지) | — |
| **Infrastructure** | 외부 호출(HTTP/DB/Kafka/Redis)의 실패·retry. 본문 디버깅은 DEBUG. 외부 대상이 죽어 503(`UNAVAILABLE`)으로 답할 때 예외 처리기는 ERROR로 남기지 않고, 무엇이 죽었는지는 그것을 알아챈 자리가 WARN으로 남긴다. 장애 동안 요청마다 같은 원인이라 이 WARN은 stack trace 없이 예외 메시지만 싣는다. 외부 호출을 막는 장치(서킷)의 상태 전환은 열림 WARN, 반열림·닫힘 INFO다 | `log.warn("결제사 호출 5xx 재시도 attempt={}", ...)` / `log.warn("refresh token 조회 실패: memberId={}, error={}", memberId, e.getMessage())` / `log.warn("결제사 서킷 열림 from={} failureRate={}", ...)` |

### body 처리
운영 액세스 로그에는 요청·응답 body를 남기지 않는다. 디버깅이 필요한 경우 Filter 옵션으로 DEBUG 레벨에서 켤 수 있게 한다(운영 OFF, 로컬 ON).

도메인 파라미터의 의미 있는 필드는 Application 레이어가 INFO 로그로 표현한다 — body 통째 로깅보다 의미가 명확하고 마스킹 부담도 줄어든다.

---

## 4. 예외 로깅 표준

### 처리 위치
`GlobalExceptionHandler`에서 일괄 처리한다. Application·Adapter는 직접 로그를 남기지 않는다. 예외는 셋이다.

- 보상 catch의 1차/2차 예외 (아래 참조)
- 503(`UNAVAILABLE`)으로 답하는 장애 — 끝단이 ERROR로 남기지 않아 알아챈 자리가 남긴다(3장 표의 Infrastructure 칸)
- **흐름이 잡아 삼켜 끝단에 닿지 않는 예외** — 거기서 안 남기면 어디에도 안 남는다. 삼키는 자리가 남기되, 다시 시도하면 풀리는 경합은 INFO로, 사람이 손대기 전까지 안 풀리는 것은 ERROR와 전체 stack으로 갈라 남긴다. 같은 수준으로 두면 뒤엣것이 정상 흐름 로그에 묻힌다.

### Stack trace 포함 정책

| 케이스 | 레벨 | Stack trace | 남길 필드 |
|--------|------|-------------|---------|
| 5xx 시스템 (`DataIntegrityViolationException` 등. 503은 3장 표의 Infrastructure 칸) | ERROR | ✅ 전체 | message, code, traceId, memberId, stack |
| 보상 1차 예외 | ERROR | ✅ 전체 | message, traceId, stack |
| Composite Exception (치명적 2차) | ERROR | ✅ 전체 + `suppressed[]` | message, suppressed traces |
| 운영 주목 4xx (WARN 대상) | WARN | ❌ | code, message, traceId, memberId, 핵심 컨텍스트 |
| 보상 2차 예외 (덜 중요) | WARN | ❌ | message, traceId |
| 외부 호출 retry | WARN | ❌ | attempt, target, message |
| `OptimisticLockingFailureException` | WARN | ❌ | code(`COMMON-409-1`), traceId |

### WARN 대상 4xx
- 인증·인가 반복 실패 (401·403 연속) — 부정 의심
- 결제 검증·서명 실패 — PG 연동 이슈 추적

그 밖의 도메인 예외는 `GlobalExceptionHandler`의 분류에 따라 로그를 남기지 않는다.

### 예외 인자 처리 (SLF4J 관례)
SLF4J는 마지막 인자가 `Throwable`이면 자동으로 stack trace를 출력한다. 이 관례를 따른다.

```java
// 올바름
log.error("주문 처리 실패 orderId={}", orderId, throwable);

// 금지 — stack 손실
log.error("실패: " + e.getMessage());
log.error("...", e.toString());

// 금지 — stderr로 빠져 로그 시스템 우회
e.printStackTrace();
```

### 1차·2차 예외
보상 catch 안의 1차·2차 예외를 어떻게 남기고 전파하는지는 [exception.md](exception.md)의 "보상 catch 안의 2차 작업" 절이 정본이다. 레벨은 위 표와 같다.

---

## 5. 민감 정보 마스킹

GDPR(Article 4·5)·개인정보보호법(PIPA)의 data minimization, purpose limitation, storage limitation 원칙을 따른다.

### 데이터 분류

| 필드 | 분류 | 처리 |
|------|------|------|
| 이메일 | PII (직접 식별자) | **원칙: 로그에 안 남김**. memberId로 대체 |
| 비밀번호 | 인증 정보 (PII 이상) | 평문·해시 모두 로그 금지 |
| JWT / access token | 인증 정보 (PII 이상) | 평문 금지, `Authorization` 헤더는 Filter에서 통째 제거 또는 `Bearer ***`로 대체 |
| memberId (PK) | pseudonymous identifier | **로그의 기본 식별자**. 직접 식별자(이메일 등)를 대체하여 활용 |

### 정책

1. **사용자 식별은 memberId로 통일**한다. Application·Filter·Infrastructure 모든 로그에서 `memberId=42` 형태로 남긴다. 이메일은 원칙적으로 로그에 안 남긴다(data minimization).
2. **이메일이 어쩔 수 없이 들어가는 케이스**(예: 로그인 시도 실패로 memberId가 아직 없을 때)는 부분 마스킹 `a***@b.com`을 적용한다. 가능한 한 피한다.
3. **비밀번호·토큰은 이중 방어**한다.
   - **(규율)** 개발자가 코드에서 password·token 필드를 `log`·MDC·메시지에 절대 넣지 않는다. PR 리뷰에서 차단한다.
   - **(자동)** Logback 인코더에 마스킹 패턴을 등록한다 — `password=*`, `token=*`, `accessToken=*`, `refreshToken=*` 등 실수로 노출된 경우 자동 대체한다.
4. **Authorization 헤더**는 Filter에서 access log 작성 시 통째로 제거하거나 `Bearer ***`로 대체한다.
5. **보관 기간**은 무기한 보관하지 않는다. 구체 일수는 운영 로그 파이프라인 작업에서 결정한다.

---

## 6. 로거 네이밍 관례

- **`@Slf4j` (Lombok) 우선** 사용한다. 현재 코드의 일관된 패턴이다.
- Lombok 비적용 클래스(테스트 유틸·`record` 등)에서만 `LoggerFactory.getLogger(...)`를 사용한다.
- 로거 이름은 클래스 FQN(기본값) 그대로 사용한다. 별도 지정하지 않는다.

```java
@Slf4j
@Service
public class CreateOrderService {
    public Order create(...) {
        log.info("주문 생성 orderId={} memberId={}", orderId, memberId);
        ...
    }
}
```

---

## 7. 메시지 작성 규칙

### 언어
로그 메시지 본문은 **한국어**로 작성한다. 도메인 식별자(`orderId`, `memberId`, `pgPaymentId` 등)는 영어 그대로 사용한다.

```java
// 올바름
log.info("주문 생성 orderId={} memberId={} itemCount={}", orderId, memberId, itemCount);
log.warn("결제 검증 실패 merchantPayKey={} reason={}", merchantPayKey, reason);
```

### 포맷
SLF4J placeholder `{}`를 사용한다. 문자열 concatenation은 금지한다.

```java
// 올바름
log.info("주문 생성 orderId={}", orderId);

// 금지 — 성능·NPE 방어 측면에서 placeholder가 우수
log.info("주문 생성 orderId=" + orderId);
```

### 이벤트 패턴
도메인 이벤트는 **명사형 + 상태/동사** 패턴으로 작성한다. grep으로 추적 가능하게 일관성을 유지한다.

| 좋은 예 | 의미 |
|---------|------|
| `주문 생성` | 주문 entity 생성 완료 |
| `결제 승인 완료` | Payment SUCCEEDED 전환 |
| `재고 차감 실패` | 재고 부족 등으로 차감 실패 |
| `결제사 호출 5xx 재시도 attempt=2` | 결제사 호출을 다시 시도 |

---

## 8. MDC 운영

### 설정
Filter가 요청 진입 시 다음을 MDC에 push한다.

- `traceId`: 요청 단위 추적 ID (모든 요청)
- `memberId`: 사용자 식별자 (인증된 경우만)

MDC 키는 공통 로그 컨텍스트 유틸(`common.log`)에서 단일 관리한다(키 문자열을 산발적으로 하드코딩하지 않는다). 정확한 클래스는 코드가 기준이다.

### 정리

정리 책임은 "내가 스레드의 요청 스코프 경계인가?"를 기준으로 2-규칙으로 나뉜다.

- **(a) 최외곽 요청 필터 = 스레드 스코프 정리.** 요청 스레드의 가장 바깥 필터가 `finally`에서 `MDC.clear()`로 그 스레드의 MDC를 통째 비운다. 모든 안쪽 스코프가 풀린 요청 종료 지점이라 남의 키를 조기 삭제하지 않으며 스레드 풀 반납 전 잔류를 막는 최종 보루다. 이 규칙은 그 필터가 MDC를 만지는 최외곽으로 유지될 때 성립한다(더 바깥에 MDC 키를 push하는 필터를 두면 재검토).
- **(b) nested 스코프 = 자신이 push한 키만 remove.** 최외곽이 아닌 곳에서 push한 키(유스케이스의 `orderId`·`pgPaymentId`, 비동기 경계(Kafka/Outbox)에서 복원한 `traceId`)는 자신이 push한 키만 `finally`에서 remove한다. 여기서 `clear()`를 부르면 바깥·형제 스코프의 살아있는 키를 날린다.

운영 코드에서 nested 스코프의 `MDC.clear()`는 금지한다. `clear()`는 (a)의 최외곽 필터에서만 쓴다. 단 테스트 격리용 `MDC.clear()`(`@BeforeEach`/`@AfterEach`)는 허용한다 — 겹침 계약을 지킬 필요 없이 스레드 로컬을 비우는 용도다.

### 도메인 확장
`orderId`, `pgPaymentId` 같은 도메인 식별자는 유스케이스에 들어올 때 push하고 끝날 때 remove한다.

### 비동기·이벤트 경계의 traceId 전파

동기 HTTP 흐름은 같은 스레드라 MDC traceId가 자동 유지된다. 스레드·프로세스·시간 경계를 넘는 비동기 흐름은 **traceId를 명시적으로 실어 보내고 받는 쪽에서 복원**해야 한다. 아래는 경계별 *정책*이며 구현(클래스·메서드·Bean 등록)은 코드가 단일 출처다.

#### 적용 경계

**Kafka 경계** — producer가 MDC의 traceId를 메시지 헤더(`X-Trace-Id`)에 싣고 consumer가 그 헤더를 읽어 MDC에 복원한다. 헤더가 없거나 유효하지 않으면 신규 UUID를 발급한다. 처리 종료 후(에러 핸들러·DLT 발행 완료 이후) 자신이 push한 traceId만 정리한다. DLT 발행도 같은 경로를 타므로 traceId가 자동 전파된다.

**Outbox 경계** — relay 스케줄러에는 원본 HTTP 요청 컨텍스트가 없다. 그래서 **outbox 이벤트 생성 시점의 traceId를 DB 컬럼에 저장**해 두고 relay 시점에 복원한다. 복원은 MDC가 비어 있을 때만 하고(이미 유효한 traceId가 있으면 보존), 자신이 push한 경우에만 정리한다. 저장된 traceId가 없으면(NULL) MDC를 건드리지 않고 발행 단계의 신규 UUID fallback에 맡긴다.

**`@TransactionalEventListener(AFTER_COMMIT)` 경계** — 지금은 쓰는 곳이 없다. 도입할 때의 원칙: 동기 listener는 같은 요청 스레드라 MDC가 이미 있으므로 건드리지 않는다(건드리면 후속 access log에서 traceId 유실 위험). 비동기 listener는 이벤트 객체에 traceId를 동봉하고 진입 시 MDC가 비어 있을 때만 push, push한 경우에만 정리한다(Outbox 경계와 동일 원칙).

> 공통 메커니즘: **MDC가 비어 있을 때만 push하고 자신이 push한 키만 finally에서 remove한다.** 이미 있는 traceId는 보존한다. 이 규칙이 경계마다 반복되는 이유는 "남의 traceId를 덮어쓰거나 지우지 않기" 위해서다.

#### 미적용 경계 (의식적 제외 — 누락 아님)

다음은 traceId를 **의도적으로** 적용하지 않는다. 공통 이유는 "요청 단위 추적이 아니라 여러 독립 거래를 묶는 배치성 작업"이라 실행 단위 traceId가 오히려 의미를 희석하기 때문이다.

- **Outbox relay 스케줄러 자체 로그**: 한 번 실행에서 여러 독립 이벤트를 배치 처리한다. 스케줄러 로그는 운영 통계 성격(`selected=5 published=3`)이고 개별 이벤트는 각자 outbox에 저장된 traceId로 추적된다.
- **Spring Batch**: chunk/item/job 중 어느 단위에 traceId를 부여할지 모호하다. 운영상 필요하면 별도 작업으로 분리한다.
- **`@Async`**: 현재 미사용. 도입 시 `TaskDecorator` 방식으로 별도 작업한다.

#### 신규 비동기 경계 추가 시 판단 기준

- 요청 단위로 거래 흐름을 추적해야 하는가? → **적용**한다.
- 여러 독립 거래를 묶는 배치성 작업인가? → **미적용**(운영 통계 로그 성격).
- 호출 스레드의 MDC가 자동 전파되는가? → 자동 전파되면 별도 작업 불필요.

---

## 9. 포맷 정책

| 출력 채널 | 포맷 | 이유 |
|----------|------|------|
| **콘솔 (stdout)** | 텍스트 (`%d %level [%logger] [%X{traceId}] - %msg`) | 사람이 읽기 쉬움. local 개발 + 컨테이너 stdout 캡처 |
| **파일** | JSON (이벤트 하나에 한 줄) | 구조화된 로그라 나중에 수집 파이프라인을 붙여도 따로 파싱하지 않아도 된다 |

환경별 활성(어떤 환경에서 콘솔/파일 중 무엇을 켤지)은 `logback-spring.xml`에서 결정한다. 본 문서는 두 채널의 포맷 정책만 정의한다.

### JSON 공통 필드

| 필드 | 설명 |
|------|------|
| `timestamp` | ISO-8601 **UTC** (예: `2026-05-22T01:23:45.678Z`). 타임존 혼동 방지 |
| `level` | ERROR / WARN / INFO / DEBUG |
| `logger` | 클래스 FQN |
| `thread` | 실행 스레드 이름 |
| `message` | 로그 메시지 (한국어) |
| `traceId` | 요청 단위 추적 ID (MDC) |
| `memberId` | 사용자 식별자 (MDC, 인증된 요청만) |
| `exception` | (선택) `{class, message, stackTrace}` — ERROR + stack trace 케이스만 |

도메인별 추가 MDC(`orderId`, `pgPaymentId` 등)는 필요 시 JSON 상위 필드로 자연스럽게 직렬화된다.

---

## 10. 참조

- 예외 처리 정책(find-first, 안전망 계층, 보상 catch 안의 2차 작업): [exception.md](exception.md)
- 백엔드 구조와 의존성: [architecture.md](../architecture.md)
- 테스트 컨벤션: [testing.md](testing.md)
