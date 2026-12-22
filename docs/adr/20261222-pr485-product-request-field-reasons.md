# 상품 등록·수정과 목록의 요청 값은 필드마다 직접 읽고, 틀린 필드를 모두 `data`에 담아 거부한다

- Status: accepted
- Date: 2026-12-22

## Context

- 상품 API는 입력이 틀리면 `INVALID_REQUEST`의 `data`에 틀린 요청 필드 이름을 담아야 한다. `int`를 넘는 가격과 `1.5` 같은 정수가 아닌 가격도 같다.
- 이 결정 전에는 본문을 타입이 있는 필드로 받아, 타입이 맞지 않는 값(`int`를 넘는 정수, 목록 밖의 판매 상태)은 JSON을 읽는 단계에서 실패해 `data` 없이 답했다. Jackson 기본 설정은 `1.5`를 1로, `"1000"`을 1000으로 바꿔 받는다. 질의 매개변수를 타입이 있는 값으로 받으면 형식이 틀린 값은 처리되지 않은 예외가 되어 `500 INTERNAL_ERROR`로 답한다.

### 검토한 안

- 예외 처리기가 JSON 읽기 실패의 경로에서 필드 이름을 꺼내 `data`에 담기: 모든 API의 응답이 함께 바뀐다.
- 가격만 `JsonNode`로 받고 나머지는 Bean Validation으로 두기: 문자열 필드에 배열·객체가 오면 여전히 `data` 없이 답한다.

## Decision

- 등록·수정 본문은 `JsonNode`로 받아 `ProductWriteRequest`가 다섯 필드를 읽는다. JSON 토큰 종류부터 확인하고, 가격은 정수 토큰을 `BigInteger`로 읽어 범위를 본다. 틀린 필드마다 사유를 모아 한 번에 거부한다.
- 목록의 `keyword`·`sort`·`page`도 `ProductListRequest`가 문자열로 읽어 같은 방식으로 거부한다.
- 거부는 common의 `InvalidRequestException`(필드 이름과 사유의 표)으로 던지고, 처리기가 그 표를 `data`에 담는다.

### 근거

- 상품 API 밖의 응답을 바꾸지 않고, 상품 API에서는 본문이 JSON 객체이기만 하면 어떤 값이 와도 틀린 필드 이름이 `data`에 실린다.
- 다듬기와 규칙은 `ProductRules` 하나를 presentation과 엔티티가 함께 써 두 벌이 되지 않는다.

## Consequences

- 상품 쓰기·목록 요청은 이 저장소의 다른 요청과 달리 Bean Validation을 쓰지 않는다. 필드를 더하면 `ProductWriteRequest`에 읽기와 검사를 함께 더한다.
- 1,000자리를 넘는 가격 숫자는 Jackson이 본문 읽기를 거부해 `data` 없이 `INVALID_REQUEST`로 답한다.
- 다른 API가 같은 모양의 거부를 맞출 때 `InvalidRequestException`을 쓸 수 있다.
