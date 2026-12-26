# 로깅 컨벤션

백엔드 application 로그(`com.commerce.*`)를 쓰고 운영하는 규칙이다. `logback-spring.xml`과 MDC 처리 코드는 이 규칙을 따른다.

- 환경별 ROOT 레벨·appender·파일 롤링 같은 구체 설정값은 `logback-spring.xml`이 정본이다. local·test는 더 상세하게, prod는 더 조용하게 두고, noisy logger(`org.hibernate.SQL`, `io.netty`, Kafka consumer 등)는 운영에서 침묵시킨다. DB 오류 문구를 남기는 Hibernate의 `SqlExceptionHelper`도 문구에 이메일이 실려 운영에서 끈다.
- Tomcat access log, Hibernate SQL 출력, Spring 시작 로그 같은 framework 로그와 중앙 로그 수집 인프라는 다루지 않는다.
- 운영의 파일 로그는 서버의 배포 폴더 아래 `logs`에 쌓이고 배포해도 남는다. 30일까지, 모두 합쳐 3GB까지 보관한다. 콘솔 로그는 `docker-compose.prod.yml`의 설정대로 10MB 파일 세 개까지만 남는다.

---

## 로그 레벨 기준

| 레벨 | 사용 기준 |
|------|----------|
| **ERROR** | 5xx 시스템 예외(DB 무결성, DataAccess 부모, NPE 등. 503은 빠진다 — 아래 "레이어별 로그 정책"의 Infrastructure 칸), 보상 흐름의 1차 예외, 외부 호출 완전 실패로 거래가 종료된 경우 |
| **WARN** | **운영 주목이 필요한** 4xx(아래 "4xx"의 목록), 보상 흐름의 2차 예외(덜 중요), 외부 호출 retry, 503을 알아챈 자리, `OptimisticLockingFailureException` 409(낙관 락 충돌 — 정상 시나리오라 stack 없이 빈도만 주목) |
| **INFO** | 도메인 비즈니스 이벤트 — 상태 전환(주문 생성/취소, 결제 승인/취소, 회원 가입, 재고 차감/복구 등) |
| **DEBUG** | 외부 API 요청·응답 본문(결제사 것은 빼고 — 아래 "민감 정보 마스킹"), SQL 파라미터, 로컬·테스트 진단, Filter body 캐싱 옵션. 아래 "민감 정보 마스킹"이 그대로 적용된다 |

### 4xx

일상 비즈니스 4xx(재고 부족, 존재하지 않는 상품 조회 등)는 로그를 남기지 않는다. `GlobalExceptionHandler`가 일괄 판단해 운영 모니터링이 필요한 건만 WARN으로 남긴다.

- 인증·인가 반복 실패(401·403 연속) — 부정 의심
- 결제 검증·서명 실패 — PG 연동 이슈 추적
- access·refresh token 검증 실패 — JWT 검증기가 원인마다 하나 남긴다. 만료는 정상으로 일어나 WARN이 아니라 INFO다. 필터의 401은 예외 처리기에 닿지 않고, 로그아웃은 실패를 삼키며, 응답 코드로는 원인을 가를 수 없어서다. 필터·usecase·예외 처리기는 다시 남기지 않는다
- 이미 바뀐 refresh token의 재발급으로 끝낸 로그인 — 재발급 usecase가 남긴다. 응답이 다른 거부와 같아 이 로그로만 안다

---

## 로그 수준과 운영자 알림

로그 수준은 Slack 운영자 알림을 정하지 않는다. ERROR라고 알리지 않고 WARN이라고 빠지지 않으며, 알릴 실패는 코드가 `common.alert`의 부품에 직접 넘긴다. 아래 넷이 장애 알림이고, 사람이 확인할 환불처럼 도메인 흐름이 port로 보내는 알림은 따로 있다.

| 알림으로 가는 실패 | 알리는 때 | 로그 |
|------|----------|------|
| 503이 아닌 5xx로 끝난 요청. 요청이 틀려 Spring이 4xx로 분류하는 예외와 회원이 연결을 끊은 것은 뺀다 | 첫 건은 바로, 그 뒤는 10분마다 묶어서 | ERROR |
| 정기 작업의 회차 실패 | 성공 없이 3분 이어진 뒤의 실패에서, 계속되면 1시간마다 | ERROR |
| 재고 복구 메시지를 Kafka로 보내지 못함 | 위와 같다 | WARN |
| 로그인 저장소(Redis)에 닿지 못함 | 위와 같다 | WARN |

알림의 시각은 서버 시간대인 한국 시각이고, JSON 로그의 `timestamp`는 UTC다. 이 네 알림을 Slack으로 보내지 못하면 ERROR 로그만 남기고, 보내지 못했다는 것을 또 알리지는 않는다. 못 보낸 서버 오류는 10분 뒤 묶음에 더하고, 이어지는 실패는 1분이 지난 뒤 또 실패할 때 다시 보낸다. 결제사 서킷이 막아 난 503은 운영자가 고칠 수 없어 알리지 않는다.

---

## 레이어별 로그 정책

| 레이어 | 로그 책임 | 예시 |
|--------|----------|------|
| **Filter/Interceptor** | HTTP 메타데이터 일괄(method, path, status, latency, traceId, memberId). 쿼리 문자열과 body는 안 남김(마스킹·메모리 부담) | `요청 시작 method=POST path=/orders` / `요청 종료 method=POST path=/orders status=201 latency=88ms` |
| **Presentation (Controller)** | 직접 로그 남기지 않음 (얇은 위임 레이어) | — |
| **Application (Service)** | 유스케이스 시작·완료의 도메인 이벤트 INFO. 핵심 파라미터를 의미 있는 필드로 표현. 재사용으로 끝낸 로그인 WARN(위 "4xx") | `log.info("주문 생성 orderId={} memberId={} itemCount={}", ...)` |
| **Domain** | 로그 없음 (순수 도메인 보호, SLF4J 의존 금지) | — |
| **Infrastructure** | 외부 호출(HTTP/DB/Kafka/Redis)의 실패·retry. 본문 디버깅은 DEBUG. 외부 대상이 죽어 503(`UNAVAILABLE`)으로 답할 때 예외 처리기는 ERROR로 남기지 않고, 무엇이 죽었는지는 그것을 알아챈 자리가 WARN으로 남긴다. 장애 동안 요청마다 같은 원인이라 이 WARN은 stack trace 없이 예외 메시지만 싣는다. 외부 호출을 막는 장치(서킷)의 상태 전환은 열림 WARN, 반열림·닫힘 INFO다. 토큰 검증 실패 WARN, 만료는 INFO(위 "4xx") | `log.warn("결제사 호출 5xx 재시도 attempt={}", ...)` / `log.warn("로그인 {} 실패: sid={}, error={}", operation, sid, e.getMessage())` / `log.warn("결제사 서킷 열림 from={} failureRate={}", ...)` |

운영 액세스 로그에는 요청·응답 body를 남기지 않는다. 디버깅이 필요하면 Filter 옵션으로 DEBUG에서 켤 수 있게 한다(운영 OFF, 로컬 ON).

---

## 예외 로깅 표준

### 처리 위치

`GlobalExceptionHandler`에서 일괄 처리한다. Application·Adapter는 직접 로그를 남기지 않는다. 예외는 다섯이다.

- 보상 catch의 1차/2차 예외. 어떻게 남기고 전파하는지는 [exception.md](exception.md)의 "보상 catch 안의 2차 작업" 절이 정본이고, 레벨은 아래 표와 같다.
- 503(`UNAVAILABLE`)으로 답하는 장애. 끝단이 ERROR로 남기지 않아 알아챈 자리가 남긴다.
- 장애를 application이 잡아 계약의 5xx 응답으로 바꾼 경우(가입의 `MEMBER_CREATED_WITHOUT_LOGIN`). 알아챈 adapter의 WARN과 끝단의 ERROR가 함께 남고 application은 남기지 않는다([exception.md](exception.md)의 "Redis 캐시 장애").
- 토큰 검증 실패와 재사용으로 끝낸 로그인. 위 "4xx"대로 JWT 검증기와 재발급 usecase가 남긴다.
- **흐름이 잡아 삼켜 끝단에 닿지 않는 예외** — 거기서 안 남기면 어디에도 안 남는다. 삼키는 자리가 남기되, 다시 시도하면 풀리는 경합은 INFO로, 사람이 손대기 전까지 안 풀리는 것은 ERROR와 전체 stack으로 갈라 남긴다. 같은 수준으로 두면 뒤엣것이 정상 흐름 로그에 묻힌다.

### Stack trace 포함 정책

| 케이스 | 레벨 | Stack trace | 남길 필드 |
|--------|------|-------------|---------|
| 5xx 시스템 (`DataIntegrityViolationException` 등, 503 제외) | ERROR | ✅ 전체 | message, cause(enum 상수 이름), traceId, memberId, stack. 직접 정의한 예외면 code도 |
| 보상 1차 예외 | ERROR | ✅ 전체 | message, traceId, stack |
| Composite Exception (치명적 2차) | ERROR | ✅ 전체 + `suppressed[]` | message, suppressed traces |
| 운영 주목 4xx (WARN 대상) | WARN | ❌ | code, message, traceId, memberId, 핵심 컨텍스트 |
| 토큰 검증 실패 | WARN(만료는 INFO) | ❌ | tokenType, reason, traceId |
| 재사용으로 끝낸 로그인 | WARN | ❌ | memberId, sid, elapsedMillis(바뀐 뒤 지난 밀리초), traceId |
| 보상 2차 예외 (덜 중요) | WARN | ❌ | message, traceId |
| 외부 호출 retry | WARN | ❌ | attempt, target, message |
| `OptimisticLockingFailureException` | WARN | ❌ | code(`COMMON-409-1`), traceId |

### 예외 인자

SLF4J는 마지막 인자가 `Throwable`이면 stack trace를 자동으로 출력한다. 이 관례를 따른다.

```java
// 올바름
log.error("주문 처리 실패 orderId={}", orderId, throwable);

// 금지 — stack 손실
log.error("실패: " + e.getMessage());
log.error("...", e.toString());

// 금지 — stderr로 빠져 로그 시스템 우회
e.printStackTrace();
```

---

## 민감 정보 마스킹

개인정보보호법·GDPR의 최소 수집 원칙을 따른다.

| 필드 | 처리 |
|------|------|
| memberId (PK) | **로그의 기본 식별자**. 이메일 같은 직접 식별자 대신 쓴다 |
| 이메일 | 남기지 않는다. 로그인 실패처럼 memberId가 아직 없어 어쩔 수 없으면 `a***@b.com`으로 부분 마스킹한다 |
| 비밀번호 | 평문·해시 모두 금지 |
| JWT / access token | 평문 금지. `Authorization` 헤더는 Filter에서 통째 제거하거나 `Bearer ***`로 대체 |
| 결제사 시크릿 키 | 평문 금지. 결제사 요청 헤더와 응답 원본은 레벨과 상관없이 로그에 쓰지 않는다 |

비밀번호·토큰·결제사 시크릿 키는 두 겹으로 막는다. 코드에서 그 값을 `log`·MDC·메시지에 넣지 않고 PR 리뷰에서 걸러 낸다. 실수로 들어가도 Logback 인코더의 마스킹 패턴이 값을 `***`로 바꾼다. 패턴은 필드 이름(`password`, `token`, `accessToken`, `refreshToken`)과, `Basic <값>` 전체, 시크릿 키 원문(`test_sk_`·`test_gsk_`·`live_sk_`·`live_gsk_`로 시작하는 값)이다.

결제사 어댑터가 예외를 로그에 남길 때는 throwable 원본 대신 예외 종류와 HTTP 상태만 남긴다. 응답 본문 조각이 예외 메시지와 stack trace에 실리기 때문이다.

---

## 로거와 메시지

- 로거는 `@Slf4j`(Lombok)를 쓰고, Lombok을 쓰지 않는 클래스(테스트 유틸·`record` 등)에서만 `LoggerFactory.getLogger(...)`를 쓴다. 로거 이름은 클래스 FQN 기본값 그대로 둔다.
- 메시지 본문은 한국어, 도메인 식별자(`orderId`, `memberId`, `pgPaymentKey` 등)는 영어로 쓴다.
- SLF4J placeholder `{}`를 쓰고 문자열 연결(`"주문 생성 orderId=" + orderId`)은 쓰지 않는다.
- 도메인 이벤트는 grep으로 추적할 수 있게 **명사형 + 상태/동사**로 쓴다.

| 좋은 예 | 의미 |
|---------|------|
| `주문 생성` | 주문 entity 생성 완료 |
| `결제 승인 완료` | Payment SUCCEEDED 전환 |
| `재고 차감 실패` | 재고 부족 등으로 차감 실패 |
| `결제 승인 판단 불가 paymentId=7` | 결제사 승인 답을 판단할 수 없어 확인 중으로 둠 |

---

## MDC 운영

### 설정

Filter가 요청 진입 시 `traceId`(모든 요청)와 `memberId`(인증된 경우만)를 MDC에 넣는다. `traceId`는 요청 헤더 `X-Trace-Id`를 받지 않고 요청마다 새 UUID로 만든다. `orderId`·`pgPaymentKey` 같은 도메인 식별자는 유스케이스에 들어올 때 넣고 끝날 때 뺀다. MDC 키 문자열은 공통 로그 컨텍스트 유틸(`common.log`)에서 한 곳에 모아 두고 흩어 쓰지 않는다.

### 정리

정리 책임은 "내가 스레드의 요청 스코프 경계인가?"를 기준으로 둘로 나뉜다.

- **최외곽 요청 필터 = 스레드 스코프 정리.** 요청 스레드의 가장 바깥 필터가 `finally`에서 `MDC.clear()`로 그 스레드의 MDC를 통째 비운다. 모든 안쪽 스코프가 풀린 요청 종료 지점이라 남의 키를 조기 삭제하지 않으며 스레드 풀 반납 전 잔류를 막는 최종 보루다. 이 규칙은 그 필터가 MDC를 만지는 최외곽으로 유지될 때 성립한다(더 바깥에 MDC 키를 넣는 필터를 두면 다시 본다).
- **nested 스코프 = 자신이 넣은 키만 remove.** 최외곽이 아닌 곳에서 넣은 키(유스케이스의 `orderId`·`pgPaymentKey`, 비동기 경계에서 복원한 `traceId`)는 자신이 넣은 키만 `finally`에서 remove한다. 여기서 `clear()`를 부르면 바깥·형제 스코프의 살아 있는 키를 날린다.

운영 코드에서 `clear()`는 최외곽 필터에서만 쓴다. 테스트 격리용 `MDC.clear()`(`@BeforeEach`/`@AfterEach`)는 허용한다.

### 비동기 경계의 traceId 전파

동기 HTTP 흐름은 같은 스레드라 MDC traceId가 자동 유지된다. 스레드·프로세스·시간 경계를 넘는 비동기 흐름은 **traceId를 명시적으로 실어 보내고 받는 쪽에서 복원**한다. 구현(클래스·메서드·Bean 등록)은 코드가 정본이다.

**공통 규칙: MDC가 비어 있을 때만 넣고, 자신이 넣은 키만 `finally`에서 뺀다.** 이미 있는 traceId는 보존한다. 남의 traceId를 덮어쓰거나 지우지 않기 위해서다.

- **Kafka**: producer가 MDC의 traceId를 메시지 헤더(`X-Trace-Id`)에 싣고 consumer가 그 헤더를 읽어 MDC에 복원한다. 헤더가 없거나 유효하지 않으면 새 UUID를 발급한다. 처리가 끝난 뒤(에러 핸들러·DLT 발행 완료 이후) 자신이 넣은 traceId만 정리한다. DLT 발행도 같은 경로를 타므로 traceId가 자동 전파된다.
- **Outbox**: relay 스케줄러에는 원본 HTTP 요청 컨텍스트가 없다. 그래서 **outbox 이벤트를 만들 때의 traceId를 DB 컬럼에 저장**해 두고 relay 때 복원한다. 저장된 traceId가 없으면(NULL) MDC를 건드리지 않고 발행 단계의 새 UUID에 맡긴다.

여러 독립 거래를 묶는 배치성 작업에는 traceId를 일부러 붙이지 않는다. 실행 단위 traceId가 오히려 추적을 흐린다.

- **Outbox relay 스케줄러 자체 로그**: 운영 통계 성격(`selected=5 published=3`)이고, 개별 이벤트는 각자 저장된 traceId로 추적된다.
- **Spring Batch**: chunk/item/job 중 어느 단위에 traceId를 붙일지 모호하다. 필요하면 별도 작업으로 나눈다.

새 비동기 경계를 더할 때는 요청 단위로 거래를 추적해야 하면 적용하고, 여러 독립 거래를 묶는 배치성 작업이면 적용하지 않는다. 호출 스레드의 MDC가 자동 전파되는 경계라면 따로 할 일이 없다. 스레드가 바뀌는 경계(`@Async` 등)는 MDC가 자동으로 넘어가지 않는다.

---

## 포맷 정책

| 출력 채널 | 포맷 | 이유 |
|----------|------|------|
| **콘솔 (stdout)** | 텍스트 (`%d %level [%logger] [%X{traceId}] - %msg`) | 사람이 읽기 쉬움. local 개발 + 컨테이너 stdout 캡처 |
| **파일** | JSON (이벤트 하나에 한 줄) | 구조화된 로그라 나중에 수집 파이프라인을 붙여도 따로 파싱하지 않아도 된다 |

어느 환경에서 어느 채널을 켤지는 `logback-spring.xml`이 정한다.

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

도메인별 MDC(`orderId`, `pgPaymentKey` 등)도 JSON 상위 필드로 함께 나간다.
