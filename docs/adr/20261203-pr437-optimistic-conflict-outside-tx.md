# 낙관 락 충돌을 transition은 tx 안에서 전파하고 useCase는 tx 밖에서 다시 판정하거나 건너뛴다

- Status: accepted
- Date: 2026-12-03

## Context

PR#245의 "낙관 락 충돌을 transition은 tx 안에서 전파하고 useCase는 tx 밖에서 skip한다"를 대체한다. 그 결정에서 useCase는 정해진 도메인 예외를 곧바로 흡수했고, 승인 종착 전이의 충돌은 409로 나갔다. 이번 작업에서 결제 API는 경합에 지면 처음부터 다시 판정하고 409를 내보내지 않는다(같은 작업의 결정 "회원 결제 요청이 경합에 지면 처음부터 다시 판정해 계약의 코드로 답한다").

## Decision

- 충돌 처리를 두 계층으로 가른다. transition(별도 빈의 public `@Transactional`: `find → 도메인 전이 → saveChecked`)은 충돌·가드 위반을 catch하지 않고 도메인 예외로 전파해 트랜잭션을 깨끗이 rollback시킨다.
- useCase(orchestrator, **트랜잭션 없음**)가 트랜잭션 경계 밖에서 그 예외를 받는다. 결제 시작·승인 요청·결제사 답 반영은 경합에 진 것으로 보고 처음부터 다시 판정하고, 대사가 건을 집는 자리(`ReconcilePaymentUseCase.pick`)는 `PAYMENT_CONCURRENTLY_MODIFIED`를 잡아 그 건을 건너뛴다.
- DAO 예외(`ObjectOptimisticLockingFailureException`)는 application/domain이 직접 다루지 않고 adapter `saveChecked`(`saveAndFlush`)가 `PAYMENT_CONCURRENTLY_MODIFIED`로 변환한다.
- transition은 useCase와 반드시 별도 빈의 public 메서드여야 한다(private이면 `@Transactional` 무효, 같은 빈 self-call이면 프록시 우회).

## Consequences

- 건너뛴 대사 건은 다음 주기에 다시 집힌다.
