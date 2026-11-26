# 리뷰 컨벤션

PR 리뷰는 PR을 올리기 전(pre-PR)과 올린 뒤(post-PR) 두 단계로 나눈다. 단계마다 맡는 일이 다르다.

| | pre-PR 리뷰 | post-PR 리뷰 |
| --- | --- | --- |
| 언제 | PR을 올리기 직전에 한 번 | PR을 열 때와 새 커밋을 push할 때마다 |
| 누가 | 로컬 Claude Code의 `pre-pr-review` skill(`/code-review` 포함) | Codex, 그리고 CI의 risk score |
| 목적 | 내 PR의 신뢰도를 높이는 1차 정제. 명백한 실수, 빠뜨린 테스트, 컨벤션 위반을 잡는다 | 팀이 보는 정제된 1차 리뷰. 사람이 더 무거운 분석에 집중하게 하고, 머지를 막지 않아도 되는지 판단한다 |

---

## pre-PR 리뷰

PR을 올리기 직전에 develop 대비 전체 diff를 한 번 리뷰한다. spec-harness 플러그인으로 만든 PR도 포함해 모든 PR이 대상이다. 커밋마다 하지 않는다. PR을 올린 뒤 지적을 고쳐 다시 push한 커밋은 post-PR 리뷰가 본다.

이 저장소의 `pre-pr-review` skill이 아래 순서를 실행한다.

1. 바뀐 범위에 맞는 테스트를 돌린다. 어느 테스트를 돌릴지는 [testing.md](testing.md)와 PR 템플릿의 "테스트" 항목을 따른다.
2. 바뀐 문서가 있으면 이 저장소의 `doc-review` skill로 검사한다.
3. `/code-review`로 diff를 리뷰한다. 기본 강도는 `medium`이고, [spec-constitution.md](spec-constitution.md)의 위험영역(결제·인증·데이터 모델·상태 전이)을 바꾸면 `high`로 한다. 아래 점수 기준 1축의 인증·인가, 결제·환불·금액, 데이터 모델·상태 전이 항목이나 Flyway 마이그레이션 추가·수정에 걸리면 바꾼 것으로 본다. ultra는 쓰지 않는다. 대조 기준은 Codex와 같은 `AGENTS.md`의 Review guidelines다.
4. 지적마다 처리를 정한다(아래 "지적 처리").
5. 리뷰한 커밋을 기록한다(아래 "기록과 확인").

### 지적 처리

지적마다 셋 중 하나로 정한다.

| 결정 | 할 일 |
| --- | --- |
| 고침 | 지적별로 따로 커밋하고 관련 테스트를 다시 돌린다 |
| 안 고침 | 이유를 PR 본문 "참고"에 적는다. 기록된 설계대로라서 안 고치면 그 기록(spec 문서·ADR·issue)을 링크한다 |
| issue | 이 PR 범위 밖이면 issue를 만들고 번호를 PR 본문 "참고"에 적는다 |

고친 뒤 `/code-review`를 다시 돌리지 않는다. 고치다가 설계가 바뀌었으면(예: 트랜잭션 경계나 상태 전이 순서를 바꿨으면) 리뷰부터 다시 하고 "리뷰한 커밋"을 새 커밋으로 바꾼다.

### 기록과 확인

리뷰가 끝나면 리뷰한 커밋을 worktree의 git 폴더(`git rev-parse --git-path pre-pr-review`)에 남긴다. 저장소에는 올라가지 않는다.

- Claude Code가 `gh pr create`를 실행하면 hook(`.claude/hooks/require-pre-pr-review.py`)이 이 기록을 본다. 기록이 없거나 기록된 커밋이 이 브랜치에만 있는 커밋이 아니면 막는다. 리뷰 뒤 지적을 고친 커밋이 더 붙은 것은 막지 않는다.
- 이 hook은 Claude Code로 만드는 PR만 막는다. GitHub 화면이나 터미널에서 직접 만든 PR은 막지 못한다. 여럿이 개발하게 되면 리뷰를 CI로 옮긴다. PR을 draft로 열면 AI 리뷰가 돌고, 지적을 고친 뒤 ready로 바꾸게 하고, 그 리뷰를 필수 체크로 둔다.
- 기록은 스스로 남기는 것이라 리뷰를 꼼꼼히 했는지까지는 증명하지 못한다. 막는 것은 리뷰를 잊고 건너뛰는 것이다.

---

## post-PR 리뷰

### Codex 리뷰

- Codex는 PR을 열 때와 push할 때마다 자동으로 리뷰한다. Codex 설정의 Review trigger가 "푸시할 때마다"여야 한다.
- 리뷰 기준은 `AGENTS.md`다. Codex는 지적마다 P0~P3 등급을 붙이고, 등급 기준도 `AGENTS.md`에 있다.
- 리뷰가 끝났는지는 리뷰 수나 반응이 아니라 Codex 요약 댓글("Codex Review Summary")의 상태와 커밋으로 확인한다.
- 지적은 이 저장소의 `pr-review-resolve` skill로 처리한다.

### risk score

CI의 `Risk score` 워크플로(`.github/workflows/risk-score.yml`)가 PR마다 점수를 계산한다. PR을 열 때와 push·라벨 변경·PR 본문 수정 때 돌고, Codex 리뷰가 그 커밋을 아직 안 봤으면 리뷰가 끝날 때까지 최대 20분 기다렸다가 다시 계산한다. Codex 지적 thread를 코드 수정 없이 닫기만 했으면 다시 계산되지 않으므로, PR 본문을 고치거나 라벨을 바꿔 다시 계산하게 한다.

워크플로와 점수 스크립트는 PR이 아니라 develop의 것으로 돈다(`pull_request_target`). PR이 이 둘을 고쳐도 그 PR의 판정에는 쓰이지 않고, 머지된 뒤부터 쓰인다.

- PR 댓글 하나에 축별 점수와 근거, 합계, 단계, 할 일을 적고 계산할 때마다 고친다.
- `risk:low`·`risk:medium`·`risk:high`·`risk:critical` 라벨 중 하나를 단다.
- `risk-gate` 상태 체크로 머지를 막지 않아도 되는지 낸다. 자동으로 머지하지 않는다. develop 브랜치 보호에 `risk-gate`를 필수 체크로 둔다.
- develop 대상 PR만 판정한다. main 대상 PR에는 아무것도 남기지 않는다. release PR은 develop에서 이미 판정한 코드이고, hotfix는 장애 대응을 늦추지 않으려고 판정하지 않는다.

점수는 바뀐 파일과 diff로만 계산한다. 같은 PR이면 언제 계산해도 같은 점수가 나온다. 아래 표와 `.github/scripts/risk_score.py`를 함께 고친다.

#### 점수 기준 (100점)

**1. 보안·위험영역 (최대 30점)**. [spec-constitution.md](spec-constitution.md)의 위험영역을 함께 본다. 이 저장소에서는 돈이 두 번 나가는 사고도 보안 사고만큼 무겁다.

| 바뀐 것 | 점수 |
| --- | --- |
| 인증·인가 (`auth/`, `common/security/`) | +15 |
| 결제·환불·금액 (`payment/`, 주문의 취소·환불·가격·금액 클래스) | +15 |
| 데이터 모델·상태 전이 (`*/domain/`의 예외 밖 클래스, `stock/application/`, `order/application/service/`) | +10 |
| 비밀 값·암호화 설정 (`.env*.example`, 설정 파일의 secret·password·key·token 줄) | +10 |
| 새 외부 입력 경로 (`presentation/`의 새 파일이나 새 매핑) | +5 |
| 의존성 변경 (`build.gradle`의 dependencies) | +5 |

**2. 스코프 (최대 20점)**. 작은 PR은 낮게, 30파일 2,000줄이면 만점에 가깝게 둔다. 큰 PR은 사람이 봐야 한다.

| 바뀐 파일 수 | 점수 | 바뀐 줄 수 (추가 + 삭제) | 점수 |
| --- | --- | --- | --- |
| 5개 이하 | 0 | 100줄 이하 | 0 |
| 6~10개 | 3 | 101~300줄 | 3 |
| 11~20개 | 6 | 301~800줄 | 6 |
| 21~30개 | 8 | 801~2,000줄 | 8 |
| 30개 초과 | 10 | 2,000줄 초과 | 10 |

운영 코드가 여러 도메인(`order`, `payment`, `stock` …)에 걸치면 도메인 하나가 늘 때마다 +2.

**3. Breaking change (최대 20점)**

| 바뀐 것 | 점수 |
| --- | --- |
| API 계약 (`docs/api-spec.md`, `presentation/`) | +8 |
| DB 스키마 (Flyway 마이그레이션 추가·수정) | +6 |
| 환경 변수·설정 키 (`application*.yml`, `.env*.example`) | +4 |
| `@Deprecated` 추가 | +2 |

**4. 테스트 (최대 15점)**. 커버리지 측정 도구가 없어 테스트 변경으로 본다.

| 상황 | 점수 |
| --- | --- |
| 운영 코드(`src/main`)가 바뀌었는데 테스트(`src/test`) 변경이 없음 | +10 |
| 테스트 파일 삭제 | +5 |
| 테스트 변경 줄 수가 운영 코드 변경 줄 수의 30% 미만 | +5 |

**5. 마이그레이션 (최대 15점)**. 되돌리기 어려워 따로 둔다.

| 바뀐 것 | 점수 |
| --- | --- |
| 이미 적용된 마이그레이션(`V__`) 수정·이름 변경·삭제. 운영에서 Flyway 검사가 실패한다 | +15 |
| Flyway 마이그레이션 추가 (`V__` 추가, 반복 실행 `R__` 추가·수정) | +8 |
| 그 안에 기존 데이터를 고치는 문장 (UPDATE·DELETE·INSERT) | +5 |
| 컬럼·테이블 삭제 (DROP) | +7 |
| 운영 배포 설정 (`application-prod.yml`, `docker-compose*.yml`(local 제외), `cd.yml`) | +5 |

**Codex 지적 반영**: 해결 안 된 Codex P1 지적이 있으면 단계를 최소 `high`로, P0가 있으면 최소 `critical`로 올린다. 규칙이 못 보는 실제 버그를 여기서 반영한다.

#### 단계와 머지 판단

이 저장소는 혼자 운영해 자기 PR을 승인할 수 없으므로, 사람이 확인했다는 표시를 `risk-accepted` 라벨로 한다. 라벨은 CI가 저장소에 만들어 두고, PR에는 사람이 단다. CI는 라벨을 단 때의 커밋을 PR 댓글에 기록해 두고, 그 뒤 새 커밋이 push되면 라벨을 뗀다. 라벨을 단 직후 다른 이벤트로 기록이 남지 못했을 때도 뗀다. 떨어지면 diff를 보고 다시 단다.

| 점수 | 단계 | `risk-gate` | 할 일 |
| --- | --- | --- | --- |
| 0~15 | `risk:low` | 통과. 머지를 막지 않는다 | Codex 리뷰만 |
| 16~35 | `risk:medium` | `risk-accepted` 라벨이 있으면 통과 | 사람이 diff를 확인하고 라벨을 단다 |
| 36~60 | `risk:high` | `risk-accepted` 라벨이 있으면 통과 | `@codex security review` 댓글로 보안 리뷰를 요청하고, 확인한 뒤 라벨을 단다 |
| 61~100 | `risk:critical` | `risk-accepted` 라벨과 PR 본문의 ADR 링크가 둘 다 있으면 통과. ADR은 `docs/adr/`의 날짜로 시작하는 결정 문서여야 하고, 그 PR에서 함께 써도 된다 | 근거 ADR을 링크하고 확인한 뒤 라벨을 단다 |

Codex 리뷰가 그 커밋을 아직 보지 않았으면 라벨이 있어도 `risk-gate`는 대기로 남는다. Codex 리뷰가 끝나기 전에 단 `risk-accepted`는 CI가 떼므로, 리뷰가 끝난 뒤 지적까지 보고 단다. Codex 리뷰가 오래 끝나지 않으면 PR에 `@codex review` 댓글로 다시 요청한다.

점수 기준을 고칠 때는 `python3 .github/scripts/risk_score.py --dry-run <PR 번호>`로 기존 PR에 새 기준이 어떤 점수를 내는지 확인한다. 댓글·라벨·상태는 바꾸지 않는다. pre-PR 리뷰의 단계가 아니다.
