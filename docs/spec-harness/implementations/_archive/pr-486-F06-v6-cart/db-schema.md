# DB Schema: F06-v6-cart

> 이번 spec이 바꾸는 스키마 **변경분(delta)**이다. 전체 스키마는 루트 `docs/db-schema.md`이며 Root Sync에서 갱신한다.

## 개요

`tbl_cart_item`에서 `version` 컬럼을 없앤다. 새 테이블은 없다. 마이그레이션은 `V26__drop_cart_item_version.sql` 하나다.

## 변경 테이블

| 컬럼 | 지금 | 바꾼 뒤 |
| --- | --- | --- |
| `version` | `BIGINT NOT NULL DEFAULT 0` | 없음 |

장바구니 요청은 조건부 SQL로, 결제 완료는 `FOR UPDATE`로 겹침을 막아 버전을 비교하는 곳이 없다. 남겨 두면 조건부 SQL이 올리지 않는 값을 보고 낙관 락이 지킨다고 오해한다.

## 인덱스

바꾸지 않는다. `uk_cart_item_member_product (member_id, product_id)`가 회원별 조회와 조건부 SQL의 조건에도 모두 쓰인다. 조건부 `INSERT`가 잠그는 범위도 이 인덱스에서 그 회원의 행과 바로 옆 빈 구간이다.

## 데이터 무결성

- 상품 수 상한은 DB 제약으로 두지 않는다. 행 하나만 보는 `CHECK`로는 여러 행의 개수를 제한할 수 없다.

## 마이그레이션 고려사항

- 기존 행의 수량과 담은 때는 바뀌지 않는다. 20개를 넘는 장바구니도 그대로다.
- 옛 서버는 `version` 컬럼을 읽으므로, 마이그레이션 뒤에는 옛 서버로 되돌릴 수 없다. 첫 운영 배포 전이라 운영 DB에는 해당하지 않는다(`spec.md` 환경 전제 9).
