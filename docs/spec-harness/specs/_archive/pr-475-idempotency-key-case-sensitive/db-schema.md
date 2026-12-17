# DB Schema: idempotency-key-case-sensitive

> 이번 spec이 바꾸는 스키마의 변경분이다. 전체 스키마의 현재 진실은 루트 `docs/db-schema.md`이고, Root Sync 단계에서 그쪽을 갱신한다.

---

## 개요

- 멱등 키를 담는 세 컬럼의 비교 방식만 바꾼다. 타입·길이·NULL 허용·기본값·유일 제약은 그대로다. 환불 컬럼에 함께 드는 시스템 환불 사유 값도 같이 바뀐다(`spec.md`의 "핵심 엔티티 / 데이터 모델").

## 신규 테이블

해당 없음.

## 변경 테이블

`V21__make_idempotency_keys_case_sensitive.sql`

| 테이블 | 컬럼 | 지금 정의 (출처) | 바뀐 뒤 |
| --- | --- | --- | --- |
| `tbl_order` | `idempotency_key` | `varchar(255) DEFAULT NULL` (`V1__init.sql`) | `varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL` |
| `tbl_payment` | `idempotency_key` | `varchar(64) NOT NULL` (`V12__create_payment_and_refund.sql`) | `varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL` |
| `tbl_refund` | `idempotency_key` | `varchar(64) NOT NULL` (`V12__create_payment_and_refund.sql`) | `varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL` |

- 변경 이유: 지금은 테이블 기본 비교 방식(`utf8mb4_0900_ai_ci`)을 물려받아 대소문자·악센트를 무시한다. 계약은 키를 문자열로만 정하므로 바이트가 다르면 다른 키로 본다.
- `MODIFY`는 컬럼 정의 전체를 다시 적으므로 위 "지금 정의"를 그대로 옮기고 비교 방식만 더한다. 빠뜨리면 NULL 허용이나 기본값이 조용히 바뀐다.
- `utf8mb4_bin`이 아니라 `utf8mb4_0900_bin`을 쓴다. `utf8mb4_bin`은 끝 공백을 무시하고 비교한다.

## 인덱스

- 인덱스와 유일 제약은 그대로다. 컬럼 비교 방식이 바뀌면 그 컬럼을 쓰는 유일 제약도 바뀐 비교로 다시 만들어진다.
  - `uk_order_member_idempotency (member_id, idempotency_key)`
  - `uk_payment_member_idempotency (member_id, idempotency_key)`
  - `uk_refund_payment_idempotency (payment_id, requester, idempotency_key)`
  - `uk_refund_member_idempotency (member_id, idempotency_key)`

## 데이터 무결성

- 바이트 비교는 지금 비교보다 더 잘게 가르므로, 지금 유일한 행들은 바뀐 뒤에도 유일하다. 바꾸기 전 겹치는 행 검사가 필요 없다.
- 같은 문자열의 재요청은 바뀐 뒤에도 같은 행을 찾는다.

## 마이그레이션 고려사항

- 복사 중 쓰기 막힘과 배포 중단 시간은 `spec.md` Clarifications의 "테이블 복사 중 쓰기 막힘"을 따른다.
- 세 `MODIFY`는 문장마다 따로 적용된다. 도중에 실패하면 앞 테이블은 새 정의, 나머지는 옛 정의로 남고, Flyway가 V21을 실패로 기록해 앱이 기동하지 않는다. 실패 기록을 지우고(`flyway repair`) 다시 기동하면 V21이 처음부터 다시 적용된다. 이미 바뀐 테이블에 같은 `MODIFY`를 다시 해도 결과가 같다.
- 백필 없음. 애플리케이션 코드는 비교 방식에 기대지 않으므로 이전 버전 앱 이미지로 되돌려도 바뀐 스키마에서 그대로 돈다. 스키마를 되돌리는 스크립트는 두지 않는다. 되돌리면 그사이 생긴 대소문자만 다른 키 행이 유일 제약에서 겹친다.
