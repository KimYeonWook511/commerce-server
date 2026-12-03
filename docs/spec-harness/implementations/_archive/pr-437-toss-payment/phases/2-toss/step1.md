# Step 1 — toss-adapter

## 목표

결제사 port를 승인과 결제 키 조회 둘로 줄이고 토스 어댑터를 붙인다. 네이버페이 어댑터·컨트롤러·설정과 그것을 부르던 승인 흐름을 지운다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/adr.md` ADR-L1, ADR-L4, ADR-L5, ADR-L6, ADR-L11
- `docs/spec-harness/implementations/toss-payment/architecture.md` '결제사 port', '토스 응답 나누기', '토스 HTTP 클라이언트', '서킷'
- `docs/payment-gateway/toss-sandbox.md` — 토스를 실제로 불러 잰 결과
- `docs/conventions/logging.md`
- `docs/conventions/testing.md` '태그 규칙'(sandbox)

## 검증 대상

- P-SCN-003 승인 호출은 저절로 다시 보내지 않는다 (P-FR-010)
- P-SCN-004 시크릿 키와 응답 원본이 로그에 남지 않고 호출 기록에는 허용한 필드만 남는다 (P-FR-010)
- P-SCN-006 `/payments/naverpay/*`는 인증 예외 목록에 없어 로그인하지 않으면 `UNAUTHORIZED`이고, 로그인해도 네이버페이 처리와 결제사 호출에 닿지 않는다 (P-FR-002)
- P-SCN-010 중 어댑터: 서킷이 세는 응답 (P-FR-005)
- P-SCN-017 중 어댑터: 승인 금액 0 이하나 결제 번호·결제 키가 빈 답, 결제 번호가 없는 `ABORTED`·`READY` 등은 승인으로 나뉘지 않는다 (P-FR-009)
- P-SCN-022 중 어댑터: 부분 취소된 응답의 승인 금액이 `totalAmount`이고 승인 뒤 취소됨이 참 (P-FR-011)
- F01-SCN-003·007·012·023 중 어댑터: `method` 판정, 바로 실패 목록, `ALREADY_PROCESSED_PAYMENT`, 판단할 수 없는 답
- F01-SCN-023·069 중 테스트 환경: 잘못된 시크릿 키의 답, 없는 결제 키의 승인·조회

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. `PaymentGatewayPort`를 `approve(Payment payment, int amount)`와 `lookup(String pgPaymentKey, PgCallSource source)`로 바꾸고 결과 타입(`PgApproveResult`, `PgLookupResult`, `PgPaymentSnapshot`)을 `architecture.md` '결제사 port' 표대로 둔다. `PgMethod`(`CARD`·`EASY_PAY`·`OTHER`)는 domain 값이다. 이력 조회(`readHistory`, `PgHistory*`)와 `PgOutcome`·`ApprovalStatus`·`ApprovalResult`를 지운다. 결제사 키 필드 이름은 지금 `Payment`의 이름을 쓰고, 다음 step이 바꾼다.
3. `infrastructure/pg/toss/`에 어댑터·HTTP 클라이언트·응답 나누기·설정을 둔다. 응답 나누기는 '토스 응답 나누기'의 두 표와 바로 실패 코드 목록 그대로다. 어댑터는 예외를 던지지 않는다. 다시 확인 답에 `orderId`가 없으면 `UNANSWERED`다.
4. `CANCELED`·`PARTIAL_CANCELED` 분기에, 밖에서 취소된 결제를 환불과 주문에 반영하는 일이 아직 없고 환불 기능에서 정한다는 주석을 문장으로 둔다.
5. HTTP 클라이언트는 `JdkClientHttpRequestFactory`로 저절로 다시 보내지 않는다. 승인 연결 3초·읽기 10초, 다시 확인은 회원 요청에서 같은 값, 배치에서 연결 3초·읽기 5초다(`payment.pg.toss.timeout.*`). 읽기 값 옆에 토스 권장값 대신 10초로 둔 이유를 문장으로 적는다. 승인에 `Idempotency-Key: <결제 번호>`를 싣는다.
6. 시크릿 키는 `Authorization: Basic base64(<secret>:)`로만 쓴다. 요청 헤더·응답 원본을 로그에 쓰지 않고, 예외는 종류와 HTTP 상태만 남긴다. 로그 마스킹에 `Basic <값>`과 `test_sk_`·`live_sk_`로 시작하는 값을 가리는 패턴을 더한다. 토스 설정 객체의 문자열에 키가 나오지 않게 한다. 둘 다 단위 테스트로 본다. 로그 인코더에 두 패턴을 담은 메시지를 넣어 가려지는지, 설정 객체의 `toString()`에 가짜 키가 없는지다.
7. 호출 기록(`PgCallLog`)에는 승인 응답에서 허용한 필드만 담는다(ADR-L11). 결제 키 조회는 기록하지 않는다.
8. `CircuitBreakerPgCallGuard`가 실패로 세는 것은 `gatewayFault`(429, 5xx, 연결 실패, 읽기 시간 초과)뿐이다.
9. 지운다: `infrastructure/pg/naverpay/` 전체, `NaverPayController`와 요청 DTO, 모든 프로필 설정 파일의 네이버페이 설정 키, `TokenAuthenticationFilter` `WHITELIST`의 `/payments/naverpay/return`, `PgCircuitBreakerConfig`가 네이버페이 설정을 읽던 곳(토스 설정으로 바꾼다), `PaymentProviderConfigReader`·`PaymentProviderConfig`·`PaymentProviderConfigAdapter`와 결제 시작 응답에 그 값을 싣던 곳(응답의 새 형태는 step 3이 만든다), `RequestApprovalUseCase`, `ConfirmApprovalUseCase`, `ClosePaymentUseCase`, `ApprovalOutcome`, `ReconcilePaymentUseCase`의 한 건 처리(대상 고르기·회차·밀림 알림(대사 대상이 임계 개수를 넘으면 운영자에게 보내는 지연 알림)은 남기고, 한 건 처리는 step 4가 채운다), 지운 흐름만 부르던 `PaymentService.failAndReclaim`·`recordRequested`·`recordRetryableFailure`. 이들의 테스트도 지운다.
10. 어댑터 테스트는 토스 응답을 흉내 낸 HTTP 서버로 부른다. 받은 승인 요청 수를 세어 읽기 시간 초과와 keep-alive 연결이 끊긴 경우에도 한 번인지 본다. 로그를 잡아 가짜 키·그 base64 값·개인정보가 없는지 본다.
11. `sandbox` 태그 테스트로 잘못된 시크릿 키의 승인 답과 없는 결제 키의 승인·조회 답을 토스 테스트 환경에서 직접 받는다. 키는 git이 무시하는 파일이나 환경 변수에서 읽고, 예시 파일에는 이름만 둔다. 키가 없으면 건너뛰지 않고 실패한다.

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: 토스 전용 타입을 `infrastructure/pg/toss/` 밖으로 내보내지 마라. 이유: 바깥은 port와 그 결과 타입만 안다.
- 하지 마라: 시크릿 키 값을 출력·커밋하지 마라. `live_`로 시작하는 키를 쓰지 마라. 이유: 운영 키는 실제 돈이 움직인다.
- 하지 마라: `sandboxTest`를 이 step의 AC로 돌리지 마라. 이유: 키가 있는 환경에서만 돈다. 실행 뒤 메인 세션이 돌려 결과를 PR 본문에 적는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew compileTestJava
# expect: 1
test -e src/main/java/com/commerce/payment/infrastructure/pg/naverpay
# expect: 1
grep -rli 'naverpay' src/main/java src/main/resources --include='*.java' --include='*.yml' | grep -v 'payment/domain/PaymentPg.java'
# expect: 1
grep -rn 'readHistory' src/main/java
```
