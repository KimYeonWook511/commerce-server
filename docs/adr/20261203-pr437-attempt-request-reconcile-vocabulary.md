# 시도·호출·대사를 세 어휘로 가르고 컬럼 이름을 그 어휘에 맞춘다

- Status: superseded by [20261214-pr457-attempt-request-reconcile-vocabulary](20261214-pr457-attempt-request-reconcile-vocabulary.md)
- Date: 2026-12-03

## Context

PR#305의 같은 제목 결정을 대체한다. 그 결정은 한 시도에 같은 키로 여러 번 승인을 부를 수 있어 시도 번호(`attempt_seq`)와 마지막으로 부른 시각(`last_requested_at`)을 두었다. 이번 작업에서 결과를 모르는 승인을 다시 보내지 않게 되어(같은 작업의 결정 "결과를 모르는 승인은 결제 키 조회로만 확정하고, 토스 멱등키는 결제 번호로 둔다") 시도마다 승인이 한 번만 나간다.

## Decision

- **어휘를 셋으로 가른다.**

```
호출 (request)     결제사를 부른 한 번.  승인 한 번과 결제 키 조회 여러 번
시도 (attempt)     결제 번호 하나에 대응.  승인은 시도마다 한 번만 나간다
대사 (reconcile)   대사가 집은 것
```

- **이름을 그 어휘에 맞춘다.**

```
approval_requested_at   승인을 요청한 시각.  한 번만 찍는다
reconcile_count         대사가 집은 횟수.  진짜 카운터다
```

- 시도 번호(`attempt_seq`)를 두지 않는다. 시도마다 승인이 한 번이라 셀 것이 없다.
- **`requested_count`를 만들지 않는다.** 읽는 곳이 없다 — 백오프는 `reconcile_count`가, 대사 유예는 `approval_requested_at`이 맡는다. 조사에는 호출 기록을 세면 되고, 거래 테이블에 사본을 두면 둘이 어긋날 자리만 생긴다.
- **용어집에 "결제사 호출"을 세운다.** 시도와 호출을 가르는 정의가 없어서 생긴 일이므로 그 둘을 가르는 자리를 만든다.

## Consequences

- 승인을 다시 보내는 길을 만들면 시도와 호출이 다시 일대다가 되어 이 이름들을 다시 봐야 한다.
