# AGENTS.md

## Review guidelines

Codex의 PR 리뷰와 Claude Code의 `/code-review`가 이 저장소를 리뷰할 때 따르는 지침이다.

전제: Java 21, Spring Boot 3.5, JPA, MySQL, Flyway. 루트 패키지는 `com.commerce`이고 의존 방향은 `presentation → application → domain ← infrastructure`다. 각 항목은 아래 문서를 먼저 읽고 그 기준으로 대조한다. 문서와 이 파일이 어긋나면 문서를 따른다.

- 코멘트는 한국어로 쓰고, 지적마다 근거 문서를 적는다.
- 비밀 값은 코멘트에 옮겨 적지 않는다.
- P 등급은 그 문제를 고치지 않고 머지했을 때 생기는 일로 정한다. 해결 안 된 P0·P1은 risk 단계를 올려 사람이 확인하기 전까지 머지를 막으므로(`docs/conventions/review.md`의 "risk score") 그만큼인 것에만 붙인다.
  - P0: 금액이 잘못 계산되거나 결제·환불이 두 번 일어날 수 있는 변경, 개인정보·인증 정보·비밀 값이 로그·응답·외부 전송으로 새는 변경
  - P1: review.md 점수 기준 1축의 위험영역(인증·인가, 결제·환불·금액, 데이터 모델·상태 전이)에서 데이터나 상태가 어긋나는 버그, 그 밖의 곳에서 사용자가 겪는 버그. 예: 실패해야 할 요청이 성공하는 경로, 동시 요청에서 상태가 어긋나는 경로, 빠뜨린 권한 확인
  - P2: 동작은 맞지만 고쳐야 할 것. 빠진 테스트, 컨벤션 위반, 문서와 코드가 다른 곳
  - P3: 이름·구조·문구 같은 개선 제안
- 지적하기 전에 그 코드가 왜 그렇게 쓰였는지 기록에서 먼저 찾는다. 찾는 곳은 PR 본문과 커밋 메시지, 연결된 issue, `docs/spec-harness/`의 작업 문서, 기능 spec 저장소에서 가져온 기능 spec·계약(`upstream/`), `docs/adr/`다.
  - 기록된 설계 선택은 더 나은 방법이 있다는 이유만으로 지적하지 않는다. 그 선택이 실제 버그를 만들 때만 지적하고 그 기록을 함께 적는다.
  - 구현이 기록과 어긋나면 지적한다.
  - 컨벤션 문서와 ADR이 서로 다르게 말하면 한쪽을 따르라고 하지 말고 둘이 부딪힌다고 지적한다.
- P0·P1 문제가 없으면 요약 코멘트 첫 줄에 `LGTM`을 쓰고, 확인한 범위를 한 문장으로 적는다.

### 참조 문서

| 볼 것 | 문서 |
| --- | --- |
| 위험영역과 금전 안전 원칙 | `docs/conventions/spec-constitution.md` |
| 레이어 경계·의존 방향·도메인 모델링·트랜잭션 위치 | `docs/conventions/package-structure.md` |
| 예외 처리·find-first | `docs/conventions/exception.md` |
| 낙관 락(@Version) 충돌 처리 | `docs/conventions/optimistic-lock.md` |
| 영속성·마이그레이션 | `docs/conventions/persistence.md` |
| 로그 수준·민감정보 마스킹 | `docs/conventions/logging.md` |
| 테스트 | `docs/conventions/testing.md` |
