# Plan: test-before-prod-deploy

- 상태: Draft

---

## Summary

- main에 push되면 그 커밋의 두 테스트가 성공해야만 운영에 배포하고, 운영이 main 최신보다 뒤로 가지 않게 한다.
- `cd.yml`이 `ci.yml`을 재사용 워크플로로 불러 두 테스트를 모두 돌리고, 배포 job은 그 결과를 기다린 뒤 한 번에 하나씩, main 최신 커밋일 때만 배포한다.

## 기술 맥락

- **스택**: GitHub Actions 워크플로 두 개와 규칙 문서 하나만 바꾼다.
- **새 의존성**: 없음. main 최신 커밋은 러너에 있는 `gh` CLI로 GitHub API에서 읽는다.
- **성능·제약**: main push에서 배포가 테스트 시간만큼 늦어진다. 통합 테스트가 6분쯤 걸린다. 겹친 CD 실행은 앞 실행의 테스트·배포가 끝날 때까지 기다린다.
- **규모·범위**: `.github/workflows/ci.yml`, `.github/workflows/cd.yml`, `docs/conventions/branch.md`
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 결제·인증·데이터 모델·상태 전이 코드를 바꾸지 않는다. 다만 결제가 도는 운영 서버에 무엇이 배포되는지를 정하므로 그 조건을 불변 시나리오로 두었고, 미확정은 없다.
- **참조 규약 위반 여부**: 없음. git flow 결정(`20261118-pr357-git-flow-release`)의 브랜치와 머지 방식은 그대로다. 그 결정의 "배포한 main 커밋에는 태그를 붙인다"에 맞춰 `branch.md`의 태그 시점을 배포 성공 확인 뒤로 고친다.
- **트랜잭션 경계**: 해당 없음
- **시나리오 충족**: 머지 전에는 워크플로 파일과 문서를 읽는 명령으로, 머지 뒤에는 main push의 실행 화면으로 모든 시나리오를 확인한다.

## 구조 결정

- `ci.yml`의 `on`에 `workflow_call`을 더하고 boolean 입력 `run-all-tests`(기본 false)를 둔다. 두 테스트 job의 `if`에 `inputs.run-all-tests ||`를 더한다. PR과 push에서는 입력이 비어 있어 지금 조건이 그대로다.
- `cd.yml`에 CI를 부르는 job `ci`(`uses: ./.github/workflows/ci.yml`, `with: run-all-tests: true`)를 더한다. secrets를 넘기지 않는다.
- `cd.yml` 워크플로 최상위에 `concurrency: { group: deploy-prod, cancel-in-progress: false }`를 건다. CD 실행이 테스트 전에 push 순서대로 줄을 서므로 기다리다 밀려나는 쪽은 항상 먼저 머지된 옛 커밋이다.
- 배포 job에 `needs: ci`, `if: needs.ci.result == 'success'`를 건다.
- 배포 job 맨 앞에 main 최신 커밋을 `gh api`로 읽어 `github.sha`와 다르면 실패로 끝내는 단계를 더한다. 실행 전체가 차례를 받은 뒤에 확인하므로, 옛 실행을 다시 돌려도 이미 배포된 새 커밋을 덮지 못한다. 기존 단계는 그대로 둔다.
- 호출된 CI는 호출한 쪽의 이벤트를 그대로 받으므로 변경 경로 판정은 push 범위를 쓴다. 판정 코드를 바꾸지 않는다.
- `ci.yml` 주석 가운데 호출 경로를 빠뜨린 문장만 고친다.
- `docs/conventions/branch.md`는 main에 머지되면 배포한다는 두 곳을 CI 통과 뒤로, release·hotfix의 태그를 그 PR의 머지 커밋에 CD 배포 성공 확인 뒤 붙이고 배포되지 않은 커밋에는 붙이지 않는다고 고친다. 보호 문장과 그 밖의 절차는 #465에서 고친다.

## 설계 문서 구성

- [x] `adr.md` — 운영 배포를 CI 통과 뒤로 묶는 방식
- 그 밖의 하위 설계 문서 없음. 애플리케이션 구조·데이터·API를 바꾸지 않는다.

## Phase 구성

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: 두 워크플로와 브랜치 문서를 고친다. 이 phase 끝에 "`cd.yml`의 배포 job이 CI 성공을 조건으로 갖고 main 최신 커밋만 하나씩 배포하며, PR·develop CI는 그대로다"가 검증된다.

## 복잡도·예외 기록

해당 없음
