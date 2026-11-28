# Step 1 — fake-pg-runtime-fault

## 목표

가짜 결제사의 장애 설정을 측정 도중에 바꿀 수 있게 한다. 측정 시나리오가 장애 시작 시각에 승인을 붙잡게 하고 3분 뒤 되돌리는 데 쓴다.

## 관련 문서

- `docs/spec-harness/specs/payment-approval-isolation/architecture.md` — "부하 측정 구성 (`2-measure`)"
- `docs/spec-harness/specs/payment-approval-isolation/scenarios.md` — SCN-020, SCN-022
- `load-test/fake-pg/server.py`, `load-test/fake-pg/README.md`("장애 넣기", "대조")
- `load-test/fake-pg/verify.sh` — 장애를 넣었는지 보고 대조 기준을 바꾸는 부분
- `load-test/README.md`

## 검증 대상

시나리오가 아니라 SCN-020·SCN-022를 돌리기 위한 측정 도구 준비다. 아래는 도구가 그렇게 동작하는지 보는 항목이고, 측정의 판정은 step 3이 한다.

- 실행 중 `POST /__fault`로 엔드포인트별 장애 설정(지연, 붙잡기 비율, 붙잡는 시간 등 지금 환경 변수로 주는 값)을 바꾸면 그다음 요청부터 바뀐 설정이 적용된다. 잘못된 값이면 400이고 설정이 바뀌지 않는다
- 정상 설정으로 되돌린 뒤에도, 띄운 뒤 장애가 한 번이라도 켜졌으면 `GET /__stats`가 그렇다고 알리고 `verify.sh`가 장애를 넣은 측정의 기준으로 대조한다
- 시작할 때 환경 변수로 주는 장애 설정은 지금처럼 동작한다 (기존 동작 유지)

## 구현 지시

1. 위 경우들을 가짜 결제사 테스트로 옮기는 것부터 시작한다. 표준 라이브러리 `unittest`로 `load-test/fake-pg/` 안에 두고, 테스트가 서버를 빈 포트에 띄워 HTTP로 부른다. 붙잡는 시간은 테스트에서 짧게 준다.
2. `server.py`에 `POST /__fault`를 더한다. 본문은 엔드포인트 이름과 바꿀 장애 값이다. 받은 값만 바꾸고 나머지는 그대로 둔다. 잘못된 값이면 400으로 답하고 설정을 바꾸지 않는다.
3. `GET /__stats`가 지금 설정과 함께, 띄운 뒤 장애가 한 번이라도 켜졌는지를 내준다. `verify.sh`의 장애 판단이 그 값을 쓰게 한다.
4. `load-test/fake-pg/README.md`의 "장애 넣기"에 실행 중 바꾸는 방법을 더한다. 고친 문서는 저장소의 `doc-review` skill 기준(처음 읽는 사람이 바로 이해하는가)으로 다시 읽는다.

## 주의사항

- 하지 마라: 지금 설정만 보고 장애 여부를 판단하는 것. 이유: 측정이 끝날 때는 정상으로 되돌려 놓으므로, 장애 동안 생긴 결과 불명 결제를 대조가 불일치로 판정한다.
- 하지 마라: 외부 Python 패키지를 들이는 것. 이유: 가짜 결제사는 표준 라이브러리만으로 돈다.
- 하지 마라: 승인·취소·이력 조회 응답 형식을 바꾸는 것. 이유: 앱의 결제사 어댑터가 진짜 결제사와 같은 형식으로 읽는다.

## Acceptance Criteria

```bash
python3 -I -m unittest discover -s load-test/fake-pg
bash -n load-test/fake-pg/verify.sh
```
