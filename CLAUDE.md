# CLAUDE.md

Java 21 · Spring Boot 3.5 · Gradle · MySQL 8 · JPA(Hibernate) · Flyway 백엔드. 정확한 버전과 의존성은 `build.gradle`이 정본이다.

## 자주 쓰는 명령

- 빌드: `./gradlew build`
- 단위·슬라이스 테스트: `./gradlew test`
- 통합 테스트(Docker 필요): `./gradlew integrationTest`, `./gradlew batchTest`
- 격리 테스트: `./gradlew concurrencyTest`, `./gradlew sandboxTest`
- 로컬 실행: `docker compose -f docker-compose.local.yml up -d` 후 `./gradlew bootRun --args='--spring.profiles.active=local'`

---

## 핵심 규칙

1. 답변은 한국어로, 코드 식별자는 영어로 쓴다.
2. 불명확하면 구현 전에 묻는다. 쓰이지 않는 코드를 미리 만들지 않는다.
3. 머지된 작업 기록은 고치지 않는다. 대상은 `docs/tasks/`, `docs/spec-harness/**/_archive/`, `docs/ddd/` 회고, 기존 ADR이다(supersede할 때는 `docs/adr/README.md`의 "대체를 적는 법"을 따른다). 머지 뒤에 바뀐 내용은 루트 문서로 남긴다.
4. 코드 주석·테스트명에 spec·ADR 내부 ID(`FR-###` 등)를 남기지 않는다. 근거가 필요하면 문장으로 적는다.

---

## 작업별로 따를 문서

| 언제 | 따를 문서 |
| --- | --- |
| commit | `docs/conventions/commit.md` |
| PR 생성·머지 | `docs/conventions/pull-request.md` |
| PR 올리기 전 리뷰, Codex 리뷰, risk score | `docs/conventions/review.md` |
| 코드 리뷰(`/code-review` 포함) | `AGENTS.md`의 Review guidelines |
| issue 생성 | `.github/issue_template.md` |
| 브랜치·worktree 생성 | `docs/conventions/branch.md` |
| 운영 배포(release·hotfix) | `docs/conventions/deploy.md` |
| 레이어 배치·`@Transactional` 위치 | `docs/conventions/package-structure.md` (`ArchitectureRulesTest`가 강제) |
| 예외 처리 | `docs/conventions/exception.md` |
| 낙관 락 충돌 | `docs/conventions/optimistic-lock.md` |
| 영속성·마이그레이션 | `docs/conventions/persistence.md` |
| 테스트 | `docs/conventions/testing.md` |
| 로깅 | `docs/conventions/logging.md` |
| 결제·인증·데이터 모델·상태 전이 | `docs/conventions/spec-constitution.md` |
| ADR 작성 | `docs/adr/README.md` |

---

## 보호 장치

- `main`·`develop`·`release/**`는 GitHub ruleset이 PR로만 바꿀 수 있게 막고, `hotfix/**`까지 넷 모두 삭제와 force push를 막는다. 우회할 수 있는 사람은 없다.
- 되돌릴 수 없는 명령과 보호 설정 변경은 `.claude/settings.json`의 `permissions.deny`가 막는다. 막힌 작업을 다른 경로로 돌아가지 않는다.

---

## 루트 문서

| 문서 | 담는 것 |
| --- | --- |
| `docs/api-spec.md` | API 계약(엔드포인트·요청·응답·실패 코드) |
| `docs/db-schema.md` | 테이블·컬럼·인덱스·제약. 실제 DDL은 Flyway 스크립트가 정본 |
| `docs/architecture.md` | 모듈·레이어·책임 배치 |
| `docs/adr/` | 설계 결정. 결정 하나당 새 파일 |
| `docs/payment-gateway/` | 결제사 API를 실제로 불러 잰 결과와 원본 기록. 코드에 맞춰 고치지 않고 다시 잰 결과만 더한다. 더하는 법은 `toss-sandbox.md` |

- 코드가 위 내용을 바꾸면 같은 작업 안에서 해당 문서를 현재 상태로 갱신한다. 갱신할 때는 기억으로 다시 쓰지 말고 현재 파일과 바뀐 코드를 둘 다 보고 이번 변경분만 고친다.
- spec-harness로 작업 중이면 루트 문서 갱신은 Root Sync 단계에서 한 번에 한다.

---

## 문서 작성

- 표준 기술 용어(멱등, 낙관 락)는 그대로 쓰고, 흔하지 않은 비유나 압축 표현("격리선", "벤더 중립")은 풀어 쓴다.
- 영문 용어 뒤 조사는 붙여 쓴다(`race가`, `mock으로`). 의존명사와 일반 명사는 띄어 쓴다(`mock 응답`, `thread 간`).
- 다른 문서는 파일이나 절 이름으로 가리킨다. 줄·장 번호는 문서가 조금만 바뀌어도 어긋나므로 쓰지 않는다.
- 도구 호출 인자와 파일 내용의 한국어는 `\uXXXX`로 이스케이프하지 않는다(`json.dump`는 `ensure_ascii=False`).
- README·`CLAUDE.md`·`docs/conventions/`는 `##` 섹션 사이에 `---` 구분선을 넣는다. 구현 spec·내부 spec과 ADR은 각자의 템플릿 서식을 따른다.
- 문서를 고쳤으면 머지 전에 `doc-review` skill로 검사한다.

---

## spec-harness

- `spec-harness@KimYeonWook511-harness` 플러그인으로 동작한다. 설정은 `.spec-harness/config.json`에, 작업 공간은 `docs/spec-harness/`에 있다.
- 새로 시작하는 작업은 작아도 spec-harness의 `run` skill로 한다. 사용자가 쓰지 말라고 한 작업은 뺀다.
- release·hotfix 브랜치와 release 수정 브랜치의 작업은 `run` skill로 하지 않고 `docs/conventions/deploy.md`를 따른다. `run` skill은 develop에서 브랜치를 따기 때문이다.
- 기능 spec 저장소에 동결된 기능 spec을 구현하는 작업만 spec-harness의 `implement` skill로 한다. 가져온 기능 spec은 읽기만 한다.
- spec은 세 가지 이름으로 가른다. 구현 spec과 내부 spec은 그 폴더의 문서 전체를 가리킨다.
  - **기능 spec**: 모든 플랫폼이 지킬 무엇을, 왜. 기능 spec 저장소에 있다.
  - **구현 spec**: 동결된 기능 spec을 이 저장소에서 구현하거나 기능 spec대로 버그를 고치는 작업. spec-harness의 `implement` skill로 `docs/spec-harness/implementations/`에 만든다.
  - **내부 spec**: 기능 spec과 무관한 이 저장소 안의 작업. spec-harness의 `run` skill로 `docs/spec-harness/specs/`에 만든다.
