# 구현 spec: F08-v5-order-history

> 동결된 기능 spec 중 이번 PR이 맡는 범위다. 요구·시나리오·계약은 `upstream/`에 있고 읽기만 한다.

- 기능: F08-v5 (`upstream.json`)
- 작업 종류: 구현
- 기준 버전: 없음. 이 저장소가 구현한 F08 버전이 없다. 지금 주문 목록·상세는 기능 spec보다 먼저 만든 것이라 v5 전체와 대조한다

## 가져온 요구 중 이번에 맡는 것 *(필수)*

| 가져온 ID | 이번 범위 |
| --- | --- |
| F08-FR-001 ~ F08-FR-003 | 전부 |
| F08-FR-004 | 서버가 주는 환불 요약까지. 화면에 어느 환불을 보일지는 웹이 맡는다 |
| F08-FR-005 | 서버가 지키는 것까지. 결제 완료가 아닌 주문의 취소 거절은 F02 취소 엔드포인트가 이미 지키므로 확인만 한다. 화면의 수단과 안내는 웹이 맡는다 |
| F08-FR-006 ~ F08-FR-010 | 전부 |
| F08-SC-001 ~ F08-SC-006 | 서버 API로 확인할 수 있는 부분 |

## 다른 구현 spec이 맡는 것

- 화면으로만 확인하는 시나리오(F08-SCN-012·013·015·016·029·031, F08-SCN-014의 화면 결과): 웹의 구현 spec이 맡는다. 시나리오별로는 `verification.md`에 있다.

## 정상 흐름 *(화면이 있으면 필수)*

해당 없음. 서버 작업이다.

## 플랫폼 요구

> 가져온 요구를 바꾸거나 약하게 만들 수 없다. 가져온 시나리오와 다른 결과를 내지 않는다.

| ID | 요구 | 이유 | 관련 가져온 ID |
| --- | --- | --- | --- |
| P-FR-001 | 진행 중인 주문 조회가 결제 시작과 같은 곳(`Clock` 빈)에서 지금 시각을 읽어 결제 기한이 지났는지 판단한다. 확인 중인 결제 시도가 없는 결제 전 주문에서 그 시각만 테스트에서 기한 뒤로 옮기면, 결제 시작이 그 주문을 결제할 수 없는 주문으로 거절하고 진행 중인 주문 조회도 그 주문을 없다고 답한다 | issue #443. 지금은 진행 중인 주문 조회만 운영체제 시계를 바로 읽어, 테스트가 시계를 옮기면 결제 쪽과 주문 조회가 같은 주문을 다르게 판단한다. 주문 목록·상세의 같은 판단은 이 작업으로 없어진다(F08-FR-010이 결제 시도의 결과를 내보내지 않는다) | — |

## 환경 전제

가져온 것을 따른다.

## Edge Cases

해당 없음. 가져온 기능 spec이 다룬 것 말고 더할 것이 없다.

## Clarifications

### Session 2026-12-19

- Q: 적지 않은 예외는 공통 처리로 두고 나중에 확인받나 → A: 그렇게 한다(`docs/conventions/exception.md`의 "공통 처리를 먼저 고른다"). 둔 것은 `common-handling-checks.md`에 적는다
- Q: issue #443을 이 작업에서 어떻게 다루나 → A: 진행 중인 주문 조회가 결제 시작과 같은 `Clock` 빈에서 지금 시각을 읽어 결제 기한을 판단하게 하고(P-FR-001), 그 시각만 기한 뒤로 옮긴 통합 테스트로 확인해 이 PR로 닫는다. issue가 검증 기준으로 든 주문 목록·상세의 판단은 이 작업으로 없어진다
- 정한 것: 응답 하나의 값을 같은 때의 것으로 맞추는 법 → 주문·결제 시도·환불을 읽기 전용 트랜잭션 하나에서 읽는다
  - 근거: `upstream/spec.md:44` "응답 하나에서 한 주문의 구분, 취소된 수량, 환불 요약은 같은 때의 값이다". MySQL 문서(https://dev.mysql.com/doc/refman/8.0/en/innodb-transaction-isolation-levels.html) "Consistent reads within the same transaction read the snapshot established by the first read." `src/main/java/com/commerce/order/application/service/CancelPaidOrderService.java:96` "Refund savedRefund = refundRepository.save(refund);", `:98` "order.applyCancellation(plan, savedRefund.getId());", `src/main/java/com/commerce/payment/application/service/PaymentApprovalService.java:121` "refund.ifPresent(refundRepository::save);"
  - 기대는 사실: 조회 트랜잭션이 격리 수준 REPEATABLE READ를 명시한다. 취소는 취소된 수량과 환불을, 받아들이지 않음은 결제 시도의 상태와 환불을 한 트랜잭션에서 쓴다
  - 돈·데이터: 아니오
- 정한 것: 환불 요약의 상태 → 그 금액에 합친 환불 행 가운데 완료가 아닌 것(운영자 환불 대상 포함)이 하나라도 있으면 진행 중, 모두 완료면 완료로 한다. 결제 시도에 쌓인 금액 누계로 따지지 않는다
  - 근거: `upstream/contract.md:40` "저마다 그 금액에 합친 환불 가운데 하나라도 환불 완료가 아니면 환불 진행 중이고 모두 환불 완료면 환불 완료다". `src/main/java/com/commerce/payment/domain/RefundStatus.java:20` "SUCCEEDED,"
  - 기대는 사실: 환불 행의 `SUCCEEDED`가 F02 계약의 환불 완료와 같고, 그 밖의 상태는 모두 환불 진행 중이다
  - 돈·데이터: 아니오
- 정한 것: 환불 요약이 없는(`null`) 때 → 그 금액에 합칠 환불 행이 하나도 없을 때. 한 번도 취소하지 않은 결제 완료 주문의 취소 환불은 `null`이다
  - 근거: `upstream/contract.md:41` "해당하는 환불이 없으면 취소 환불이나 불성립 환불이 `null`이다." `upstream/scenarios.md` F08-SCN-008 "취소하지 않은 주문에는 취소 환불이 없다", F08-SCN-009 "받아들이지 않음인 시도가 없으면 불성립 환불이 없다"
  - 기대는 사실: 취소 환불과 불성립 환불의 환불 행은 각각 회원 취소와 받아들이지 않음으로만 생긴다
  - 돈·데이터: 아니오
- 정한 것: 불성립 환불의 금액 → 받아들이지 않음인 결제 시도마다 결제 상태 조회가 돌려줄 금액으로 싣는 값을 더한다
  - 근거: `upstream/contract.md:48` "`REJECTED`인 모든 결제 시도의 돌려줄 금액을 더한 값이다". `src/main/java/com/commerce/payment/domain/Payment.java:249` "case REJECTED -> new VisibleState(VisibleState.Status.REJECTED, null, refundOpenedAmount);"
  - 기대는 사실: 받아들이지 않음인 결제 시도의 환불은 그 시도를 받아들이지 않을 때 연 것 하나뿐이다
  - 돈·데이터: 아니오
- 정한 것: 주문한 때에 붙일 시간대 → 서버가 주문을 만든 시각을 기록한 시간대(서버 기본 시간대)
  - 근거: `upstream/contract.md:16` "주문한 때는 시간대가 붙은 시각이다." `src/main/java/com/commerce/common/jpa/BaseTimeEntity.java:21` "private LocalDateTime createdAt;", `src/main/java/com/commerce/common/time/ClockConfig.java:14` "return Clock.systemDefaultZone();"
  - 기대는 사실: 주문을 만든 시각은 서버 기본 시간대로 기록된다
  - 돈·데이터: 아니오
- 정한 것: 목록 순서와 이어 볼 위치 → 지금처럼 주문 번호가 큰 것부터, 이어 볼 위치는 앞 페이지 마지막 주문 번호다
  - 근거: `upstream/interview.md:12` "지금 동작을 그대로 두는 것 → 최신순으로 나눠 조회하는 방식"
  - 기대는 사실: 주문 번호는 만든 순서로 커진다
  - 돈·데이터: 아니오
- 정한 것: 지금 응답의 주문 상태·마지막 결제 시도 상태·결제 정보 필드 → 빼고 계약의 필드로 바꾼다. 옛 필드를 함께 두는 호환 기간을 두지 않는다
  - 근거: `upstream/spec.md:46` "결제 번호와 결제 시도마다의 결과를 돌려주지 않는다". `docs/conventions/deploy.md:13` "첫 배포 버전은 `1.0.0`이다."
  - 기대는 사실: 운영에 나간 버전이 없어 옛 응답에 기대는 배포된 클라이언트가 없다
  - 돈·데이터: 아니오

## docs 저장소에 낸 변경 요청

- 없음
