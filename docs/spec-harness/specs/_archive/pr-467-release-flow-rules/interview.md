# 인터뷰 기록 — 브랜치 규칙 문서를 ruleset과 release·hotfix 절차에 맞추고 배포 태그를 자동으로 붙인다
- 일시: 2026-12-15 / 대상 저장소 상태: 기존 문서·워크플로·hook 수정, develop `43aca57`
- 입력: issue #465, 작업 1(#464, PR #466) 진행 중 사용자와 나눈 대화
- 축 점수: 목표 0.9 · 제약 0.8 · 완료 기준 0.7 · 기존 맥락 1.0 → 모호함 0.15 (사용자 확인 전)

## 찾은 것 (사용자 확인 전)
- 원하는 결과: release·hotfix를 처음 해 보는 사람이나 agent가 규칙 문서만 보고 버전을 정하고 브랜치·PR·머지를 해낼 수 있고, 운영 배포가 성공하면 CD가 그 커밋에 `v<버전>` 태그와 GitHub Release를 자동으로 남긴다.
- 핵심 흐름: release 브랜치를 딸 때 agent가 SemVer 기준으로 버전을 제안하고 사용자가 확인한다 → `release/<버전>`·`hotfix/<버전>` PR을 `Merge <브랜치> into main` 제목으로 merge commit 머지한다 → CD가 테스트를 통과해 배포에 성공하면 머지 커밋 제목에서 버전을 읽어 태그와 Release를 만든다 → 같은 브랜치에서 develop으로 PR을 올린다(pre-PR 리뷰 없이).
- 만들지 않는 것: ruleset 설정 변경, 버전을 커밋 제목으로 자동 계산하는 도구(release-please 등), dev 배포, 배포 job의 기존 단계 변경

## 확정된 것
- 보호 문장은 ruleset 기준으로 고친다(`CLAUDE.md`, `branch.md`).
- release 수정은 release에서 딴 브랜치의 PR로 넣고, release → main 충돌은 release 쪽에서 푼다.
- release·hotfix PR 제목은 `Merge <브랜치> into <base>`다. `--delete-branch` 예외 문장은 지운다.
- release·hotfix → develop PR은 pre-PR 리뷰에서 빼고, hook도 통과시킨다. 작업 브랜치의 develop PR은 지금처럼 막는다.
- 버전은 SemVer를 따르고 API 계약(`docs/api-spec.md`) 기준으로 MAJOR·MINOR·PATCH를 가른다. 첫 배포 버전은 `1.0.0`이다.
- 태그 이름은 `v<버전>`이고 릴리스 버전과 같게 둔다.
- hotfix 브랜치 이름은 `hotfix/<버전>`이다.
- 버전은 agent가 규칙대로 제안하고 사용자가 확인한다.
- CD가 배포 성공 뒤 태그와 GitHub Release를 자동으로 만들고, 손으로 태그를 붙이는 절차는 지운다.
- 워크플로 최상위에 `permissions: contents: read`를 두고 쓰기 권한은 태그·Release를 만드는 job에만 준다.

## 드러난 가정
- 머지 커밋 제목은 PR 제목이다(저장소 설정에서 이미 바꿨다).

## 남은 미확정
- 머지 커밋 제목에서 버전을 읽지 못하거나 같은 태그가 이미 있을 때 CD가 어떻게 하나
- hotfix의 PATCH를 무엇 기준으로 올리나(마지막 태그인지, 건너뛴 release 버전인지)
- `release/**`·`hotfix/**`는 ruleset이 삭제를 막아 브랜치가 계속 쌓인다. 지울 때가 있나
- release → main 충돌을 release 쪽에서 푸는 구체 절차(release에서 딴 브랜치에 main을 합쳐 release로 PR)
- GitHub Release 노트를 무엇으로 채우나(직전 태그부터 자동 생성 등)
