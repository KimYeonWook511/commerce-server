# 공통 처리로 둔 예외

결제 흐름이 따로 잡지 않고 `GlobalExceptionHandler`에 맡겨 `INTERNAL_ERROR`로 답하는 예외다. 한 줄에 상황과 피해가 없다고 본 이유를 적는다.

- [ ] `DuplicatePaymentAttemptException`이 결제 시작 usecase 밖으로 샌다 — 시도는 바뀌지 않고, 같은 요청을 다시 보내면 다시 판정해 계약의 답을 받는다(ADR-L3)
- [ ] 결제사를 부르기 전 판정에서 데드락, 락 대기 시간 초과, 그 밖의 커밋 실패가 난다 — 결제사를 부르지 않았다. 시도는 커밋 전 상태이거나, 커밋 결과를 모른 채 반영됐다면 그 전이의 결과로 남는다. `failBeforeCall`이면 FAILED로 끝났고, `markInProgress`면 IN_PROGRESS로 남아 대사가 결제 키로 조회해 끝낸다. 결제 시작이면 새 시도가 반영됐을 수 있고 같은 키로 다시 보내면 그 시도를 받는다(ADR-L9)
- [ ] 승인 요청 마지막의 다시 읽기가 실패한다 — 시도는 결제사를 부르기 직전 `markInProgress`로 커밋한 IN_PROGRESS 이상으로 남고, 대사가 유예 뒤 결제 키로 조회해 끝낸다(ADR-L9, P-SCN-021)
- [ ] 로그인한 채 지운 `/payments/naverpay/*`를 부르면 받을 처리가 없어 공통 처리로 답한다 — 시도를 읽거나 바꾸지 않고 결제사를 부르지 않는다
