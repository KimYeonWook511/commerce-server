# Plan: toss-payment

> 이 문서는 이 spec의 총괄 설계서다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Draft

---

## Summary

- 결제사를 네이버페이 직연동에서 토스페이먼츠로 바꾸고, 결제 API를 기능 spec F01-v3의 계약(결제 시작·승인 요청·결제 상태 조회, 상태를 담은 200 응답, 계약 오류 코드)에 맞춘다.
- 결과를 모르는 승인은 승인을 다시 보내지 않고 결제 키로 토스를 조회해 확정한다. 환불은 접수까지만 한다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 토스페이먼츠 코어 API(`/v1/payments/confirm`, `/v1/payments/{paymentKey}`). 라이브러리는 더하지 않는다. HTTP 클라이언트 요청 팩토리를 `JdkClientHttpRequestFactory`로 바꾼다.
- **성능·제약**: 승인 호출 연결 3초·읽기 10초(ADR-L1). 확인 중은 결제사가 다시 확인에 답하는 동안, 가상계좌가 꺼져 있으면 승인 요청 시각부터 1시간 안에 확정된다. 못 지킨 시도는 결제 통지 배치가 운영자에게 알린다. 대사의 유예·간격표·서킷 값은 지금 값을 그대로 쓰고 `architecture.md` '다시 확인 흐름'·'서킷'에 숫자로 적었다.
- **규모·범위**: 해당 없음. 부하 측정은 뒤이은 별도 작업이다.
- **미해결 기술 선택**: 없음. 토스 동작은 `docs/payment-gateway/toss-sandbox.md`에 잰 기록이 있다.

## 원칙 점검

- **위험영역 점검**: 결제·상태 전이·데이터 모델·인증에 닿는다. `spec.md`에 미확정 마커가 없다. 상태·전이·불변식은 가져온 `upstream/domain/payment.md`를 그대로 따르고, 이 서버에 싣는 법은 `data-model.md`에 있다.
- **트랜잭션 경계**: 토스 호출은 모두 트랜잭션 밖이다. 승인 전 `markInProgress`와 호출 기록을 따로 커밋하고 부른 뒤, 결과 반영을 새 트랜잭션으로 커밋한다. 다시 확인도 조회를 먼저 하고 전이를 따로 커밋한다(`architecture.md` '승인 요청 흐름', '다시 확인 흐름').
- **레이어·예외 규약**: 토스 타입은 `infrastructure/pg/toss/` 밖으로 나가지 않는다. 도메인 정책의 입력은 domain 타입이고 usecase가 port 결과를 옮겨 넘긴다. 유일 제약 위반은 persistence adapter가 도메인 예외로 바꾸고 application은 무결성 위반을 잡지 않는다(`ArchitectureRulesTest`). 적지 않은 예외는 공통 처리에 두고 `common-handling-checks.md`에 적는다.
- **규칙 문서 수정**: 이 설계는 저장소 규칙 문서와 다른 규칙을 세운다. 사용자 승인을 받아 Root Sync에서 아래를 새 규칙으로 고친다.
  - `docs/conventions/exception.md`
    - '결제사 호출 결과': 세 갈래, 승인을 다시 보내지 않음
    - '낙관 락(@Version) 충돌': 회원 결제 요청은 지면 409가 아니라 다시 판정한다. 결제사를 부르기 전 판정은 횟수를 넘으면 `INTERNAL_ERROR`, 결제사를 부른 뒤의 반영은 확인 중으로 두고 200, 다시 하는 실패와 하지 않는 실패의 구분(ADR-L9)
    - '결제 결과 UNKNOWN': 해소(이력 대신 결제 키 조회, 대상에 유예가 지난 IN_PROGRESS), 표시("답은 받았지만 … 먼저 이력을 읽고"를 결제 키로 한 번 다시 확인으로, "이력 조회를 서킷이 막으면"을 결제 키 조회로, 그 자리의 다시 확인으로 끝나지 않은 확인 중은 200 PENDING, "이력이 비었다는 것만으로 실패를 확정하지 않는다"를 10분 규칙으로, 환불 대사 문장 삭제), 차단("UNKNOWN인 결제 시도로 승인이 다시 오면 `PAYMENT_RESULT_PENDING`(409)"를 바깥에 보이는 상태 200으로, 확인 중인 시도가 있으면 결제 시작이 `PAYMENT_RESULT_PENDING`)
    - 유일 제약 변환 표(결제 시작은 다시 판정), 보상 catch 적용 예(첫 예 '커밋 뒤 후속 호출이 실패해도…'의 결제사 발송과 발송 배치, 둘째 예의 환불 발송 흐름 삭제), 안전망의 500 코드(응답은 `INTERNAL_ERROR` 하나이고 로그에서 원인을 가르는 값)
    - 'GlobalExceptionHandler 안전망'의 비관 락 줄과 "낙관 락 충돌은 … 409로 둔다" 설명: 결제 API는 다시 판정하고, 결제사를 부른 뒤의 락 대기 실패는 확인 중으로 두고 200(ADR-L9)
    - '공통 처리를 먼저 고른다' 첫 문단의 "낙관 락 충돌의 409"와 "결제사 호출 결과의 네 갈래", '도메인 예외의 타입과 상속' 표의 `DuplicatePaymentAttemptException`(409 예에서 `RuntimeException` 직접 상속 예로, ADR-L3)
  - `docs/conventions/optimistic-lock.md`
    - 'retry — skip과 같은 기준': "retry 루프가 없다"는 문장, 결제 API의 retry(처음 포함 최대 세 번, 10~50ms 무작위 대기, 트랜잭션 밖 usecase). 자리 기준 "한 곳 / 여러 도메인"에 "한 도메인 안 여러 usecase가 함께 쓰면 그 도메인의 `application/support/` 헬퍼"를 더한다(`ContentionRetry`, ADR-L9)
    - '충돌 정책 세 가지'의 맥락별 목록: 회원 요청은 결제 API에서 다시 판정, 결제사를 부르기 직전의 전이는 물러난 뒤 다시 판정, 결제사 응답을 반영하는 전이(승인 답, 다시 확인)는 같은 답으로 ADR-L9의 횟수만큼 다시 하고 못 끝내면 확인 중으로 두며 확정은 결제 키 조회로
    - 'retry — skip과 같은 기준'의 "시도 횟수를 다 쓰고 409로 끝난다", '충돌 정책 세 가지' 표에서 retry를 쓰는 때("재고·장바구니처럼 정당하게 경합이 큰 경우")에 계약의 코드로 답하려고 다시 판정하는 결제 API를 더한다
    - 'retry — skip과 같은 기준'의 잡는 예외와 "다시 시도할 수 있는 충돌과 비즈니스 규칙 위반을 구분한다": 결제 API는 결제 시작의 유일 제약 위반, 새로 읽은 행에서 할 수 없는 전이도 다시 판정하고 데드락은 다시 하지 않는다(ADR-L9)
    - '판정을 통과시키는 루트는 자기 행의 값을 실제로 바꿔야 한다'의 예 "환불 성공 확정이 결제에 실제로 돌려준 금액을 올린다"(그 전이를 지운다)
    - 지운 환불 발송 예시(`ExecuteRefundUseCase` 등), 'tx 단위작업 Service' 스케치의 `PaymentService.expire`·`fail` 줄(지운 메서드라 지금 있는 전이 이름으로 바꾸거나 지운다)과 `markUnknown`의 "가드 위반이면 PAYMENT_STATUS_TRANSITION_NOT_ALLOWED" 주석·"충돌도 가드 위반도 catch하지 않고 전파한다"·아래 설명(전이가 바꾸지 않을 때 값을 돌려주는 상태는 `transitions` 줄이 정하고, 가드 위반 예외는 그 밖의 다시 판정 신호다. ADR-L9), '예외 코드는 정책이 갈리는 단위로 나눈다'의 `PAYMENT_DUPLICATE` 예와 "unique 위반은 중복이라 보상하고"(결제 시작의 유일 제약 위반은 보상하지 않고 다시 판정한다, ADR-L3·ADR-L9)
  - `docs/conventions/logging.md`: 오류 코드 이름, MDC 키 `pgPaymentId`→`pgPaymentKey`, '민감 정보 마스킹'의 `Basic <값>`·시크릿 키 원문(`test_sk_`·`live_sk_`) 패턴과 어댑터 예외 로그 규칙, '레이어별 로그 정책'·'로거와 메시지'의 "결제사 호출 5xx 재시도" 예, '로그 레벨 기준' DEBUG 줄의 "외부 API 요청·응답 본문"
  - `docs/conventions/package-structure.md`: 지운 클래스(`ExecuteRefundUseCase` 등) 예시, `RefundService` 줄("성공 확정만 결제를 함께 갱신"), ArchUnit 규칙 표의 `refundSuccessIsRecordedOnlyWhereTheRefundTransitions`, '충돌 반응(skip·retry)을 두는 자리'의 retry 자리(트랜잭션 밖 usecase에서 부르고, 한 도메인 안 여러 usecase가 함께 쓰면 그 도메인의 `application/support/` 헬퍼)와 application 패키지 트리의 `support/`와 skip 예 "환불 발송 흐름", '유스케이스를 무엇으로 가르나'의 "부르기 전에는 지금까지의 사실이 커밋돼 있어야 한다"의 예외(결제사를 부른 뒤 `markUnknown` 커밋이 실패해도, 호출 전에 IN_PROGRESS가 커밋돼 있으므로 다시 확인 유스케이스를 부른다. ADR-L9)
  - 규칙 문서 전체: P-FR-001의 이름 바꾸기(결제 키→결제 번호, `pgPaymentId`→`pgPaymentKey`). 예: `exception.md` 유일 제약 표의 '결제 키', `logging.md` '로거와 메시지'의 `pgPaymentId`
  - `docs/conventions/testing.md`: "샌드박스 테스트용 결제 번호"를 결제 키로, 동시성 예의 "PG 환불은 계속", '결정론적 제어 패턴 (예외적)'의 "예외적": 결제 경합은 진 쪽이 이긴 쪽 커밋 전·후에 읽는 두 순서를 모두 이 패턴으로 만든다
- **ddd 검사**: 다른 aggregate는 ID로만 참조한다(Payment→Order·Member, Refund→Payment). 전이와 결제 키·거절 사유 기록은 `Payment`의 이름 있는 메서드로만 한다. 환불은 Payment를 거쳐서만 열리고, 받아들이지 않음 환불은 `reject`만 연다. 결제 domain의 정책은 주문 타입 대신 주문에서 읽은 값을 받는다. 요청을 받을 때의 판정은 `PaymentStartPolicy`·`ApprovalRequestPolicy`, 다시 확인한 답의 판정은 `PgLookupVerdict`, 받아들일 수 있는 승인 판정은 `ApprovalAcceptance`, 만료 시점은 order domain의 `OrderPaymentDeadline`과 `Order.isUnpayable`, 바깥에 보이는 상태는 `Payment.visibleState`에 둔다. 주문을 잠그는 확정은 모두 `PaymentApprovalService`의 한 트랜잭션이다.
- **시나리오 충족**: `verification.md`의 가져온 시나리오 67개와 플랫폼 시나리오 22개를 이 설계로 확인할 수 있고, 시나리오마다 확인 방법을 적었다. 가짜 결제사는 `PaymentGatewayPort`를 바꿔 끼워 만들고, 토스 응답 나누기는 흉내 낸 HTTP 서버로 어댑터를 시험한다.
- **설계가 드러낸 시나리오**: 환불 통지(P-SCN-012), 경합 넷(P-SCN-013~016), 정상 경로에서 나올 수 없는 승인 값(P-SCN-017), 확인 중 1시간 알림(P-SCN-018), 결제 번호 없는 답의 거절 사유(P-SCN-019), 결제 시작 헤더 검사(P-SCN-020), 결제사를 부른 뒤 반영 실패의 응답(P-SCN-021), 밖에서 취소된 승인의 금액과 알림(P-SCN-022)을 더했다. 경합 시나리오의 진 쪽은 이긴 쪽이 커밋한 상태로 다시 판정한 결과를 받는다.

## 구조 결정

- 결제사 port를 승인과 결제 키 조회 둘로 줄인다. 환불 전송과 이력 조회는 지운다(ADR-L2, ADR-L4).
- 토스 응답은 어댑터 한 곳에서 승인됨·바로 실패·판단할 수 없음으로 나눈다. 바로 실패 목록 밖의 거절은 모두 확인 중으로 간다.
- 승인 요청 안의 다시 확인과 대사 배치의 다시 확인을 한 유스케이스(`ResolveLookupUseCase`)로 모은다.
- 결제 시작의 Redis 선점을 지우고 유일 제약으로 동시 도착을 받는다(ADR-L3). 회원 결제 요청이 경합에 지면(낙관 락 충돌이나 할 수 없는 전이) 처음부터 다시 판정한다(ADR-L9).
- 드러난 승인은 받아들일 수 있는 승인 판정 하나로 처리하고, 두 시도에 걸친 확정은 한 트랜잭션이다(ADR-L7).
- 결제 대기를 시도의 나이로 끝내던 `ExpirePaymentUseCase`를 지운다(ADR-L8). 주문을 결제할 수 없게 만드는 길(주문 만료, 그리고 F07이 만들 기존 주문 포기)이 같은 트랜잭션에서 결제 대기를 끝낸다. 남은 결제 대기는 결제 API와 주문 목록·상세에 중단으로 보인다.
- 환불을 보내는 코드와 READY 뒤 환불 전이를 지운다(ADR-L2).
- 공통 오류 코드 이름을 계약 이름으로 바꾼다. 결제 API는 계약 오류 표의 코드만 낸다.
- 상세는 `architecture.md`.

## 설계 문서 구성

- [x] `architecture.md` — 바뀌는 것, 결제사 port, 토스 응답 나누기, 흐름, 동시성, HTTP 클라이언트, 서킷, 오류 코드
- [x] `data-model.md` — 용어집, aggregate, 필드·종결 코드, 거절 사유, 다시 확인 판정, 주문 결제 가능 판정
- [x] `db-schema.md` — V18 마이그레이션
- [x] `api-spec.md` — 엔드포인트·응답·오류 코드 변경
- [x] `adr.md` — L1 승인 읽기 10초, L2 환불 보내는 코드 삭제, L3 결제 시작 동시 도착, L4 네이버페이 삭제, L5 승인 답 세 갈래, L6 결제 키 조회와 멱등키, L7 드러난 승인 판정, L8 결제 대기 나이 배치 삭제, L9 경합 뒤 다시 판정, L10 승인 요청 시각 기준 통지, L11 호출 기록 허용 필드
- [ ] `research.md` — 필요 없다. 토스 동작은 잰 기록이 있다

## Phase 구성

토스 전환은 이름 변경·마이그레이션·port 교체가 한 번에 맞물려야 동작한다. 그 앞의 정리 작업(오류 코드, 환불 전송 삭제, 결제 시작 동시성, `ExpirePaymentUseCase` 삭제)은 네이버페이 위에서도 따로 검증할 수 있어 먼저 끊는다.

- **`1-groundwork`**: 공통 오류 코드와 결제 시작이 내는 결제 오류 코드를 계약 이름으로 바꾸고, 환불 전송 코드와 배치·READY 뒤 환불 전이·`ExpirePaymentUseCase`·결제 시작 Redis 선점을 지우고, 결제 시작의 다시 판정과 주문 결제 기한 정책을 두고, 환불 통지에 접수된 READY를 더한다. 이 phase 끝에 "네이버페이 결제가 그대로 동작하면서, 공통 오류와 결제 시작의 오류 코드가 계약 이름으로 나가고 환불이 보내지지 않으며 같은 키 동시 결제 시작이 같은 시도를 받는다"가 검증된다.
- **`2-toss`**: V18 마이그레이션과 이름 변경, 토스 어댑터, 승인 요청·결제 상태 조회 API, 다시 확인과 대사, 네이버페이 삭제. 이 phase 끝에 "가져온 시나리오와 플랫폼 시나리오가 단위·통합·동시성·어댑터 테스트로 통과하고, 토스 테스트 환경으로 수동 확인할 준비가 된다"가 검증된다.

## 복잡도·예외 기록

해당 없음.
