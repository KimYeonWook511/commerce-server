# DB Schema: member-f03-v5

## 개요

테이블 구조와 마이그레이션은 바뀌지 않는다. 로그인은 Redis에 둔다(`data-model.md` "로그인").

## 신규 테이블

해당 없음.

## 변경 테이블

`tbl_member`의 컬럼·제약은 그대로다. 새로 저장하는 `email`·`username`은 다듬은 값이다(`data-model.md` "회원").

## 인덱스

해당 없음.

## 데이터 무결성

- `uk_member_email`이 동시 가입의 최종 판정이다. collation `utf8mb4_0900_ai_ci`라 대소문자만 다른 이메일은 둘이 될 수 없다. 새 가입은 ASCII 이메일만 받아 악센트를 무시하는 비교가 판정을 바꾸지 않는다.

## 마이그레이션 고려사항

해당 없음. 운영 데이터가 없다(`spec.md` "가정").
