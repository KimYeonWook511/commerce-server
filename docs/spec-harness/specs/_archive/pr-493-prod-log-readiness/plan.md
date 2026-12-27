# Plan: prod-log-readiness

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: 확정(동결 2026-12-27)

---

## Summary

- 요구: 배포해도 로그가 남고, 이메일이 로그에 없고, 토큰 만료 로그가 다른 경고를 묻지 않고, 종료 줄로 요청을 안다.
- 접근: 운영 compose 파일과 운영 로그 설정을 바꾸고, JWT 검증기와 접근 로그 필터의 로그 호출을 고친다. 요청을 처리하는 흐름은 바꾸지 않는다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다. 바뀌는 것 없음.
- **새 의존성**: 없음
- **성능·제약**: 해당 없음
- **규모·범위**: 해당 없음
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 인증에 닿지만 바뀌는 것은 로그 수준뿐이다. 토큰의 유효 기간, 검증 규칙, 거절 응답은 그대로다. spec.md에 미확정 마커가 없다.
- **참조 규약 위반 여부**: 위반 없음.
  - `docs/conventions/logging.md`: 이메일을 남기지 않는 규칙과 접근 로그에 method·path를 담는 규칙에 맞춘다. 토큰 검증 실패를 WARN으로 정한 자리는 Root Sync에서 함께 고친다.
  - `docs/conventions/package-structure.md`: 클래스를 옮기거나 새로 만들지 않는다.
  - `docs/conventions/testing.md`: DB 문구는 MySQL 고유 동작이라 Testcontainers 통합 테스트로 확인하고, 나머지는 단위 테스트로 확인한다.
- **트랜잭션 경계 점검**: 해당 없음. 트랜잭션과 외부 호출을 바꾸지 않는다.
- **시나리오 충족 점검**: 모든 시나리오를 단위 테스트, MySQL 통합 테스트, `check-log-volume.sh` 가운데 하나로 확인한다.
- **ddd 검사**: 도메인 모델을 건드리지 않아 해당 없음.

## 구조 결정

- **`docker-compose.prod.yml`**: `app` 서비스에 `./logs:/app/logs` 연결과 `json-file` 드라이버의 `max-size: "10m"`, `max-file: "3"`을 더한다. 상대 경로는 compose 파일이 있는 배포 폴더를 기준으로 풀린다. `cd.yml`과 `Dockerfile`은 바꾸지 않는다.
- **`logback-spring.xml`**: 운영 프로필에 `org.hibernate.engine.jdbc.spi.SqlExceptionHelper` 로거를 `OFF`로 더하고, 왜 끄는지를 주석 한 줄로 적는다.
- **`JwtTokenValidator`**: 검증 실패 로그를 남기는 한 곳에서 원인이 `EXPIRED`면 INFO, 아니면 WARN으로 남긴다. 메시지는 그대로다. 원인마다 WARN이라고 적은 주석 두 곳을 맞춘다.
- **`AccessLogFilter`**: 종료 줄을 `요청 종료 method={} path={} status={} latency={}ms`로 바꾼다. 시작 줄은 그대로다.
- **확인 수단**
  - 운영 로그 설정의 확인: 통합 테스트가 `logback-spring.xml`의 운영 프로필에 적힌 `logger`와 `root`의 수준을 읽어 적용하고, 남은 로그 전체를 모아 본다. 테스트에 수준을 따로 적으면 설정에서 로거를 켜도 통과한다. 적용한 수준은 테스트가 끝나면 되돌린다.
  - 로그 보존의 확인: `check-log-volume.sh`가 실제 `docker-compose.prod.yml`을 그대로 쓰고 작업 폴더가 `Dockerfile`과 같은 컨테이너를 띄운 뒤, 지웠다가 다시 만든다. 이 작업의 확인에만 쓰므로 spec 폴더에 둔다.
- **루트 문서(Root Sync에서 반영)**: `docs/conventions/logging.md`
  - 첫머리: 보관 기간을 정하지 않았다는 문장을 30일, 최대 3GB로 고치고, 파일 로그가 서버의 배포 폴더 아래 `logs`에 남는다는 것과 콘솔 로그의 크기 제한을 더한다.
  - 첫머리의 noisy logger 목록: DB 오류 로거를 더한다.
  - "4xx"와 "Stack trace 포함 정책": 토큰 검증 실패 가운데 만료는 INFO다.
  - "레이어별 로그 정책": 접근 로그 예시를 실제 형식으로 고치고, Infrastructure 칸의 토큰 검증 실패 WARN에서 만료를 뺀다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [ ] `architecture.md` — 구조 변경 없음
- [ ] `data-model.md` — 도메인 모델 변경 없음
- [ ] `db-schema.md` — 스키마 변경 없음
- [ ] `api-spec.md` — API 계약 변경 없음
- [x] `adr.md` — 만료 로그 수준(PR#439의 결정을 대체), DB 오류 로거 끄기
- [ ] `research.md` — 해당 없음

## Phase 구성 *(필수)*

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: 네 가지 변경과 테스트. 이 phase 끝에 "컨테이너를 다시 만들어도 로그가 남고, 겹친 가입에도 이메일이 로그에 없고, 만료는 INFO로, 종료 줄은 method와 주소를 담아 남는다"가 검증된다.

## 복잡도·예외 기록

해당 없음.
