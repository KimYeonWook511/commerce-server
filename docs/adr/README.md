# ADR 컨벤션

ADR(Architecture Decision Record)을 쓰고 관리하는 규칙이다. ADR은 `docs/adr/`에 결정 하나당 파일 하나로 두고 log4brains로 검색 가능한 사이트를 만들어 본다(아래 "log4brains로 보기").

## ADR이란

기능을 만들거나 고치면서 내린 중요한 기술 결정을 그 이유와 함께 남기는 짧은 문서다. 코드는 무엇을 했는지는 보여 주지만 왜 그렇게 했는지는 남기지 않는다. ADR이 그 이유를 남긴다.

ADR은 한 번 쓰면 고치지 않는다. 대체될 때 머리말만 바꾼다(아래 "대체를 적는 법"). 생각이 바뀌면 새 ADR을 써서 기존 ADR을 대체(supersede)하고 기존 결정의 이력은 그대로 남긴다.

---

## 무엇을 ADR로 남기나

| 기록 위치 | 무엇을 |
| --- | --- |
| 코드 주석 | "이 줄에서 왜 이렇게 했나" (지역적, 코드와 함께 사라짐) |
| 커밋 / PR 설명 | "이 변경을 왜 했나" (특정 변경에 묶임) |
| **ADR** | "이 시스템을 왜 이런 방향으로 짓나" (전역적, 코드보다 오래 삶) |
| 컨벤션 문서 | "지금 따라야 할 규칙" (ADR의 결정이 여기 반영됨) |

판단 기준은 "6개월 뒤 누가 이걸 모르고 되돌렸다가 사고가 날까?"다. 그렇다면 ADR로 남긴다. ADR은 꼭 필요한 만큼만 쓰고 남길지 망설여지는 결정은 남기지 않는다.

---

## 파일 구조

```
docs/adr/                     ← 실제 ADR (결정 1개 = 파일 1개)
├── README.md                 ← 이 문서 (작성 규칙)
├── index.md                  ← log4brains 첫 화면
├── legacy-numbers.md         ← 레거시(구 adr.md ADR-NNN 번호) → 파일 매핑
├── template.md
└── YYYYMMDD-pr<번호>-<slug>.md
```

- 단일 파일에 누적하지 않는다. **결정 1개당 파일 1개.** (단일 파일은 머지 충돌의 원인)
  - 이것은 `docs/adr/`에 적용된다. **작업 중 임시로 모아 두는 곳은 예외**이며 아래 "작업 중 결정의 staging"이 정한다.
- 인덱스는 손으로 관리하지 않는다. **log4brains가 자동 생성** (아래 참조).

---

## 파일명 규칙

```
docs/adr/20260622-pr245-payment-escalation-retry.md
```

- `YYYYMMDD` — 결정/작성 날짜. log4brains가 타임라인 정렬에 쓰는 필수 prefix.
- `pr<번호>` — 그 결정이 나온 PR 번호 (소문자 `pr`). 추적성 식별자. self-documenting.
- `<slug>` — kebab-case 핵심 명사. grep 검색 앵커.
- 제목은 **결정을 단언**하는 한 문장. (주제형 X "캐시에 대하여" / 동사형 O "캐시는 RDB 커밋 이후 실행한다")
- 다른 문서에서 참조할 땐 `PR#245`로 짧게. 마크다운 링크는 Status 줄과 대체를 적는 줄에서만 쓴다.

---

## ADR 본문 구조 (Nygard 형식)

- **Title** — 결정을 단언하는 한 문장
- **Status** — `proposed` / `accepted` / `superseded by [링크]`. 값만 적는다(아래 "대체를 적는 법")
- **Context** — 어떤 상황·제약 때문에 필요했나
- **Decision** — 무엇을 결정했나
- **Consequences** — 얻는 것과 감수하는 trade-off

### 대체를 적는 법

새 결정이 기존 결정을 대체하면 옛 ADR의 머리말만 바꾸고 본문은 건드리지 않는다. Status 줄에는 값만 적고 설명은 Date 줄 아래에 따로 적는다. log4brains는 `accepted` 뒤에 설명이 붙으면 아는 상태가 아니라고 보고 draft로 표시하고, `superseded by [링크]` 뒤에 설명이 붙으면 대체한 ADR을 찾지 못해 사이트를 만들지 못한다(이때도 `log4brains build`의 종료 코드는 0이다).

- **일부만 대체(부분 대체)**: Status는 `accepted` 그대로 두고, 무엇이 어떤 PR로 대체됐고 무엇이 남았는지 `부분 대체` 줄에 적는다. 또 대체되면 줄을 하나 더 적는다.
- **전체 대체**: Status를 `superseded by [링크]`로 바꾼다. `superseded`는 결정 **전체**가 대체됐을 때만 쓴다. 링크만으로 설명이 모자라면 `대체 설명` 줄을 적는다.

```text
- Status: accepted
- Date: 2026-08-16
- 부분 대체: PR#326. 아래 Decision 중 **<대체된 부분>**이 <이유>로 대체됐다([링크]). 나머지(<남은 것>)는 유지된다.
```

---

## 작업 중 결정의 staging

**spec-harness로 진행하는 작업**은 결정을 그 작업의 spec 폴더(구현 spec은 `docs/spec-harness/implementations/<spec명>/`, 내부 spec은 `docs/spec-harness/specs/<spec명>/`)의 `adr.md`에 모았다가 마지막에 루트로 옮긴다. **그 밖의 작업**은 결정이 확정되는 PR에서 `docs/adr/`에 파일을 직접 추가한다.

| | staging | 루트 승격 |
| --- | --- | --- |
| harness 작업 | 그 spec 폴더의 `adr.md`에 결정이 생길 때마다 이어 쓴다 | Root Sync 단계에서 한 번에 |
| 그 밖 | 없다 | 그 PR에서 `docs/adr/`에 바로 |

- **staging 파일은 하나다.** 위 "결정 하나당 파일 하나"는 `docs/adr/`에만 적용되고 staging은 작업 중 임시 보관이라 해당하지 않는다. staging 파일도 git으로 추적해 PR에서 리뷰어가 볼 수 있다.
- **staging의 번호는 그 작업 안에서만 통한다.** 승격할 때 결정 하나가 파일 하나가 되고 파일명은 위 "파일명 규칙"을 따른다. staging 번호는 그때 사라진다.
- **승격은 append만 한다.** 루트 ADR을 수정·삭제하지 않는다. 기존 결정을 대체하면 새 파일에 supersede 관계를 적고 옛 파일은 위 "대체를 적는 법"대로 바꾼다.
- **staging 파일 자체도 함께 보존된다.** 작업 기록을 `docs/spec-harness/implementations/_archive/`(구현 spec)나 `docs/spec-harness/specs/_archive/`(내부 spec)로 승격할 때 딸려 가며 그 사본은 **"이 작업이 그 결정에 어떻게 도달했나"의 맥락**이다. 루트 ADR이 결정의 정본이고 그쪽은 참고 자료다.
- **staging에 쌓는 시점은 결정이 나는 때다.** 마지막에 몰아 쓰지 않는다 — 그러면 왜 그렇게 정했는지가 이미 흐려져 있다.

---

## log4brains로 보기

ADR을 검색 가능한 정적 사이트로 변환한다. 인덱스를 자동 생성하므로 README 수작업이 필요 없다.

```bash
npm install -g log4brains   # 최초 1회 설치 (node 필요)
log4brains preview          # 로컬에서 검색·타임라인으로 봄 (상시 서버 불필요)
log4brains build            # 정적 사이트로 빌드 (배포용, .log4brains/에 산출)
```

- `.log4brains/`(빌드 산출물)는 `.gitignore`, `.log4brains.yml`(설정)은 커밋한다.
- 파일명이 `YYYYMMDD-`로 시작하면 log4brains가 ADR로 인식한다. 이 문서(`README.md`)처럼
  날짜로 시작하지 않는 파일은 ADR로 잡히지 않으므로 사이트에 영향 없다.

---

## 의미적 충돌

파일을 분리하면 서로 다른 결정이 각각 다른 파일로 추가되므로 git 머지 충돌은 발생하지 않는다.
그러나 git이 잡지 못하는 충돌이 있다: 파일은 겹치지 않으나 **결정 내용이 서로 모순되는 경우**다.

- 같은 기존 ADR을 두 작업이 서로 다른 방향으로 뒤집으면(supersede), 두 결정은 양립할 수 없다.
- git은 텍스트 겹침만 보므로 이 모순을 자동으로 탐지하지 못한다.

따라서 새 ADR이 기존 ADR을 대체·수정할 때는 어떤 ADR을 건드리는지 옛 ADR의 대체를 적는 줄과 새 ADR 본문에 명시한다.
같은 기존 ADR을 둘 이상의 작업이 건드리면 그 모순 여부는 사람이 직접 판단한다.
