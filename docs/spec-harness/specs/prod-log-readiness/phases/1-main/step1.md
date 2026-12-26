# Step 1 — keep-logs-across-deploy

## 목표

운영 컨테이너를 지우고 새로 만들어도 파일 로그가 서버 디스크에 남고, 콘솔 로그가 정해진 크기를 넘지 않게 한다.

## 관련 문서

- `docs/spec-harness/specs/prod-log-readiness/spec.md` — FR-001, FR-002
- `docs/spec-harness/specs/prod-log-readiness/scenarios.md` — SCN-001~003
- `docs/spec-harness/specs/prod-log-readiness/plan.md` — "구조 결정"
- `docs/spec-harness/specs/prod-log-readiness/check-log-volume.sh` — 확인 스크립트
- `docker-compose.prod.yml`, `Dockerfile`, `.github/workflows/cd.yml`

## 검증 대상

- SCN-001 배포로 컨테이너를 새로 만들어도 앞선 로그가 남는다 (FR-001, SC-001)
- SCN-002 서버에 로그 폴더가 없어도 컨테이너가 뜨고 로그가 쌓인다 (FR-001)
- SCN-003 콘솔 로그에 크기 제한이 걸린다 (FR-002)

## 구현 지시

1. 세 시나리오를 확인하는 `check-log-volume.sh`가 이미 있다. 먼저 돌려 지금 설정에서 실패하는 것을 본다.
2. `docker-compose.prod.yml`의 `app` 서비스에 `./logs`를 `/app/logs`에 연결하는 volume을 더한다.
3. 같은 서비스에 `logging`을 더한다. 드라이버는 `json-file`, `max-size`는 `"10m"`, `max-file`은 `"3"`이다.
4. 폴더 연결이 없으면 배포가 로그를 지운다는 이유를 주석 한 줄로 적는다.

## 주의사항

- 하지 마라: `check-log-volume.sh`를 고쳐 통과시키는 것. 이유: 이 스크립트가 시나리오의 기대값을 담고 있다.
- 하지 마라: `cd.yml`, `Dockerfile`, `logback-spring.xml`을 바꾸는 것. 이유: 상대 경로가 배포 폴더를 기준으로 풀려 바꿀 것이 없고, 파일 로그의 보관 값은 이 작업에서 바꾸지 않는다.
- 하지 마라: 운영 서버에 접속하는 것. 이유: 확인은 로컬 컨테이너로 한다.
- 하지 마라: spec에 적히지 않은 예외 상황을 스스로 판단해 처리하는 것. 만나면 `status: blocked`로 끝낸다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/prod-log-readiness/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록이 없으면 머지 전 확인에 잡히지 않는다.

## Acceptance Criteria

```bash
bash docs/spec-harness/specs/prod-log-readiness/check-log-volume.sh
```
