# Architecture: payment-approval-isolation

## 승인 흐름의 순서

`RequestApprovalUseCase.approve`가 바뀐 순서다. 굵은 줄이 이번에 더해진다.

```
1. 결제 조회 (결제 키 + 회원)
2. 상태 확인
   SUCCEEDED → 200 기존 결과 / IN_PROGRESS·UNKNOWN → PAYMENT_RESULT_PENDING
   FAILED·REJECTED·EXPIRED → PAYMENT_ATTEMPT_CLOSED 또는 PAYMENT_ORDER_EXPIRED
   READY → 계속
3. **서킷 허락: pgCallGuard.tryAcquire()**
   **비었으면 → PAYMENT_PG_UNAVAILABLE (503). 결제는 READY, 호출 기록 없음**
4. 진행 중 전이 커밋 (markInProgress)
5. 호출 기록 저장 (startApproveCall)
   **4·5에서 예외 → permit.release() 후 지금처럼 처리 (PAYMENT_RESULT_PENDING 등)**
6. 결제사 승인 호출
   **예외 → permit.release() 후 다시 던짐 (어댑터는 예외를 던지지 않으므로 안전망)**
7. **permit.complete(result.gatewayFault())**
8. 호출 결과 기록 (기존 finally)
9. 결과 판정 (기존)
   결과 코드를 읽지 못한 UNKNOWN(answered=false. 예: 응답 없음·5xx·본문이 없거나 읽을 수 없는 409·결과 코드 없는 2xx·3xx) → 이력 조회 없이 결과 불명 (지금 규칙)
   결과 코드를 읽었지만 결과를 정하지 못한 UNKNOWN(unsettled, answered=true) → 이력 조회:
     **서킷 허락: pgCallGuard.tryAcquire()**
     **비었으면 → 지금의 결과 불명 처리 (markUnknown, PAYMENT_RESULT_PENDING)**
     이력 조회 호출
     **예외 → permit.release() 후 다시 던짐**
     **permit.complete(history.gatewayFault())**
     확정 처리 (기존)
```

- 2가 3보다 앞이라 서킷이 열려 있어도 이미 성공한 결제의 중복 승인은 200을 받는다(SCN-003).
- 3이 4보다 앞이라 승인 전 서킷 거절된 결제는 READY로 남는다(FR-003).
- 4·5에서 진 승인은 결제사를 부르지 않았으므로 `release()`로 허락을 반납해 서킷 판정에 넣지 않는다(FR-010).
- 받은 허락(3의 것과 9의 것)은 `finally`에서 끝낸다. 결과를 알리지 않은 채 흐름이 끝나면(위에 적지 않은 예외·`Error` 포함) 거기서 `release()`한다. 허락 하나라도 끝나지 않으면 반열림 시험 호출 결과가 5건에 못 미쳐 서킷이 반열림에 갇힌다.
- 반열림의 시험 호출 5건에는 9의 이력 조회도 들어간다. 자리가 다 차서 이력 조회가 거절되면 결과 불명 처리로 간다.
- 반열림에서 `release()`하면 Resilience4j는 시험 호출 자리를 하나 돌려준다. 닫힘 때 받은 허락이 오래 살아 반열림 중에 반납되면 그 반열림에서 시험 호출이 5건보다 많이 나갈 수 있다. spec이 받아들인 경우다(FR-008).

## 배치

```
payment/
├── application/
│   ├── port/
│   │   ├── PgCallGuard.java            (새) tryAcquire(): Optional<PgCallPermit>
│   │   ├── PgCallPermit.java           (새) complete(boolean gatewayFault), release()
│   │   └── dto/
│   │       ├── PgApproveResult.java    gatewayFault 필드 추가
│   │       └── PgHistoryResult.java    gatewayFault 필드 추가
│   └── usecase/
│       └── RequestApprovalUseCase.java 위 순서로 변경
├── domain/exception/
│   └── PaymentErrorCode.java           PAYMENT_PG_UNAVAILABLE(UNAVAILABLE, "PAYMENT-503-1")
└── infrastructure/pg/
    ├── CircuitBreakerPgCallGuard.java  (새) Resilience4j 직접 호출
    ├── PgCircuitBreakerConfig.java     (새) CircuitBreaker 빈, 상태 전환 로그
    ├── PgCircuitBreakerProperties.java (새) payment.pg.circuit-breaker.*
    └── naverpay/GatewayAdapter.java    approve·readHistory 결과에 gatewayFault 채움
common/exception/
└── GlobalExceptionHandler.java         UNAVAILABLE(503)은 ERROR 안 남김
```

- 서킷 adapter는 `infrastructure/pg/` 바로 아래에 둔다. 서킷이 지키는 것은 "회원 요청 흐름의 결제사 호출"이고, 결제사가 하나뿐이라 결제사별로 나누지 않는다. 결제사가 늘면 그때 결제사별 서킷을 둔다.
- `PgCallPermit`은 한 번만 끝낸다. `complete`나 `release` 중 하나를 한 번 부르고, 두 번째 호출은 무시한다. 반납이 두 번 되면 반열림 시험 호출 수가 어긋나기 때문이다.

## `gatewayFault` 판정 (어댑터)

위에서부터 처음 맞는 줄을 쓴다. HTTP 상태 줄이 본문 줄보다 앞이라, 본문이 비거나 읽을 수 없는 3xx·4xx는 그 상태 줄로 정한다.

| 결제사 응답 | `gatewayFault` |
| --- | --- |
| 연결 실패 (`CONNECT`) | true |
| 읽기 제한 시간 초과 (`TIMEOUT`) | true |
| HTTP 5xx | true |
| HTTP 429 | true |
| HTTP 401·403 | false |
| HTTP 409 (본문 유무와 상관없이) | false |
| 그 밖의 HTTP 4xx (본문 유무와 상관없이) | false |
| HTTP 3xx | false (우리 쪽 주소·설정 문제로 본다) |
| HTTP 2xx인데 결과 코드를 읽지 못함 (`PARSE`, 또는 본문이나 결과 코드 필드가 없음) | true |
| 결제사 결과 코드를 읽음 (성공·거절·점검·모르는 코드 전부. 성공 코드에 상세가 빈 경우 포함) | false |
| 이력 조회: 목록이 비었거나 페이지가 상한을 넘음 | false (응답은 읽었다) |

이력 조회는 여러 페이지를 읽을 수 있다. 어느 페이지에서든 true에 해당하는 응답이 오면 그 조회 결과의 `gatewayFault`가 true다.

## 서킷 값과 설정

```yaml
payment:
  pg:
    circuit-breaker:
      sliding-window-size: 20                       # 최근 호출 수 (호출 수 기준)
      minimum-number-of-calls: 10                   # 판단 시작 최소 호출 수
      failure-rate-threshold: 50                    # 실패율 (%)
      wait-duration-in-open-state: 30s              # 열려 있는 시간
      permitted-number-of-calls-in-half-open-state: 5   # 시험 호출 수
```

- 위 값이 기본값이고 `application.yml`에는 적지 않는다. `wait-duration-in-open-state`가 결제사 회원 요청 클라이언트의 연결 + 읽기 제한 시간(지금 13초)보다 길지 않으면 설정을 읽을 때 실패해 서버가 뜨지 않는다. 짧으면 닫힌 동안 허락받은 호출이 반열림에서 끝나 시험 호출 결과로 섞인다. `test` 프로필은 다른 테스트가 서킷을 열지 않도록 `sliding-window-size`·`minimum-number-of-calls`를 크게 둔다.
- 느린 호출 판정(`slowCallRateThreshold`)은 쓰지 않는다. Resilience4j 기본값(60초 넘는 호출이 100%)이면 읽기 제한 시간 10초에 걸려 절대 해당하지 않는다.
- 열림 → 반열림 자동 전환(`automaticTransitionFromOpenToHalfOpenEnabled`)은 쓰지 않는다. 30초가 지난 뒤 첫 승인이 올 때 반열림이 된다.

## 부하 측정 구성 (`2-measure`)

- **가짜 결제사**: `POST /__fault`로 승인 장애 설정(지연·붙잡기 비율·붙잡는 시간)을 실행 중에 바꾼다. 붙잡기는 가짜 결제사가 승인을 처리한 뒤 정해진 시간 동안 답하지 않는 장애다. 우리 서버는 읽기 제한 시간에 끊겨 그 결제의 결과를 모르게 된다. 시작할 때의 환경 변수 설정은 지금처럼 쓴다.
- **대조 기준**: 측정이 끝날 때는 장애를 정상으로 되돌려 놓으므로 지금 설정만 보면 장애가 없었던 것으로 보인다. 그래서 `GET /__stats`가 띄운 뒤 장애가 한 번이라도 켜졌는지를 내주고, `verify.sh`는 그 값으로 "장애를 넣은 측정"의 대조 기준(결과 불명 결제를 대사가 확정할 때까지 기다리는 것 등)을 고른다.
- **시나리오 `load-test/scenarios/payment-pg-outage/`**:
  - k6 scenario 셋이 함께 돈다: 결제 흐름 초당 20건(`lib/payment.js`의 흐름에 장바구니 담기·취소를 붙인 `payment-baseline`과 같은 흐름), 상품 목록 조회 초당 200건, 장애 스위치.
  - 장애 스위치는 측정 도중 가짜 결제사의 장애를 켜고 끄는 k6 scenario다. 장애 시작 시각에 승인 붙잡기 비율 100%·붙잡는 시간 70초(가짜 결제사의 기본값. 우리 서버의 읽기 제한 시간 10초보다 길어 모든 승인이 응답 없음으로 끝난다)로 바꾸고, 3분 뒤 정상으로 되돌린다. 켜기·끄기 호출이 실패하면 그 회차를 실패로 끝낸다. 장애가 들어가지 않은 회차가 완료 기준을 거짓으로 채우지 않게 하려는 것이다.
  - 요청을 보낸 시각으로 구간을 나눠 metric을 따로 쌓는다: 장애 전 1분, 장애 시작 0~30초, 장애 30초~3분, 회복 뒤 2분.
  - 시드와 결제 대조(`after.sh`)는 `payment-baseline`의 것을 링크로 쓴다.
- **고치기 전·뒤**: `load-test/run.sh payment-pg-outage --jar before=<develop jar> --jar after=<이 브랜치 jar> --rounds 2`로 번갈아 잰다.
- **결과 문서**: `load-test/results/<날짜>-payment-pg-outage.md`. 구간별 p95, 다른 API가 평소 응답으로 돌아오기까지 걸린 시간(10초씩 자른 p95가 장애 전 p95의 2배 안에 처음 들어온 시각), 장애 3분 전체 p95, 회복 뒤 첫 승인 성공 시각, 서킷 로그의 열림·닫힘 시각, 회차마다 장애가 실제로 켜졌는지, 결제 대조를 적는다.
- **판정**: 결제 대조는 측정 step의 확인 명령이 기계로 본다. p95 2배 기준과 회복 뒤 2분 안 승인 성공은 결과 문서를 사람이 읽고 판정한다. 고친 코드 회차가 이 기준을 넘으면 측정 step은 결과 문서를 쓴 뒤 멈추고 보고한다.
