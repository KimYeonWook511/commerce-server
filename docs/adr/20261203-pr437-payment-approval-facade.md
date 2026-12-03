# 결제 승인 확정 조율을 결제사 중립 usecase로 모으고 결제→주문 단방향 결합으로 정리한다

- Status: accepted
- Date: 2026-12-03

## Context

PR#262의 "결제 승인 확정 조율을 provider 중립 facade로 모으고 결제→주문 단방향 결합으로 정리한다"를 대체한다. 그 결정에서 facade는 승인 확정과 거부 보상을 기존 service들에 나눠 맡기고, 거부 사유를 주문 errorCode로 해석했다. 이번 작업에서 확정과 받아들이지 않음은 한 트랜잭션이 함께 하고, 받아들일지는 도메인 정책이 정하게 됐다(같은 작업의 결정 "드러난 승인은 받아들일 수 있는 승인 판정 하나로 처리하고, 두 시도에 걸친 확정은 한 트랜잭션으로 한다").

## Decision

- 여러 도메인을 엮는 승인 확정 흐름(승인 사실 확정 + 거부 보상)을 `payment.application`의 provider 중립 조율 UseCase로 모은다.
- 실시간 승인·대사 두 진입점이 이 facade를 공유한다. 지금 그 usecase는 `ResolveLookupUseCase`다.
- facade는 tx를 열지 않는 orchestrator이며, usecase는 tx 없이 흐름을 조립하고 tx 단위작업은 service가 갖는 기존 결정(→ PR#248)에 따라 단위작업을 기존 service에 위임한다.
- 확정과 받아들이지 않음은 `PaymentApprovalService`의 한 트랜잭션이 함께 한다. 받아들일지는 도메인 정책 `ApprovalAcceptance`가 잠근 주문에서 읽은 값(결제 전인지, 주문 금액)으로 정하므로, 조율 usecase는 주문 errorCode를 해석하지 않는다.
- 결제가 주문을 바꾸는 자리는 `PaymentApprovalService` 하나다. `payment.domain`은 order를, `order.domain`은 payment를 모른다.

## Consequences

- 별도 조율 패키지는 흐름이 하나뿐이라 YAGNI — 적립·쿠폰 등이 더 엮이면 그때 승격한다.
