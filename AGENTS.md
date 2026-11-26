# AGENTS.md

## Review guidelines

Codex가 이 저장소의 PR을 리뷰할 때 따르는 지침이다. 리뷰 코멘트는 참고용이며 머지를 막지 않는다.

전제: Java 21, Spring Boot 3.5, JPA, MySQL, Flyway. 루트 패키지는 `com.commerce`이고 의존 방향은 `presentation → application → domain ← infrastructure`다. 각 항목은 아래 문서를 먼저 읽고 그 기준으로 대조한다. 문서와 이 파일이 어긋나면 문서를 따른다.

- 코멘트는 한국어로 쓰고, 지적마다 근거 문서를 적는다.
- 비밀 값은 코멘트에 옮겨 적지 않는다.
- 다음은 P0다. 금액이 잘못 계산되거나 결제·환불이 두 번 일어날 수 있는 변경, 개인정보·인증 정보·비밀 값이 로그·응답·외부 전송으로 새는 변경.
- PR에 `docs/spec-harness/`의 작업 문서가 있으면 구현을 그 작업의 명세와 대조한다. 기능 spec 저장소에서 가져온 기능 spec·계약(`upstream/`)이 있으면 그것과도 대조한다.
- P0·P1 문제가 없으면 요약 코멘트 첫 줄에 `LGTM`을 쓰고, 확인한 범위를 한 문장으로 적는다.
- 해결 안 된 P0 지적은 PR의 risk 단계를 `critical`로, P1 지적은 `high`로 올려 머지를 막는다(`docs/conventions/review.md`의 "risk score"). P0·P1은 실제로 그만큼 위험한 문제에만 붙인다.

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
