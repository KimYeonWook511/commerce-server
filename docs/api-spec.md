# API 스펙

이 문서는 서버가 제공하는 HTTP API의 명세다. 공통 응답 구조·오류 코드와 엔드포인트 작성 형식을 정의하고, 각 엔드포인트는 기능이 추가될 때 기술한다. 필드 타입·검증 같은 상세 스키마는 코드(DTO·Bean Validation)가 단일 출처이며, 이 문서는 계약·의도를 개념 수준으로 기술한다.

## 작성 형식

각 엔드포인트는 아래 형식으로 기술한다. 도메인별로 섹션(`##`)을 두고, 그 아래 엔드포인트(`###`)를 나열한다.

```
## <도메인>

### `<METHOD> /<path>`

설명:
- <이 엔드포인트가 무엇을 하는지>

요청:
- <요청 바디/파라미터>

응답:
- <응답 data 구조, 실패 코드>
```

## 공통 응답 구조

모든 정상 응답과 오류 응답은 `ApiResponse<T>` 형태를 사용합니다.

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {}
}
```

- `code`: 처리 결과 코드
- `message`: 처리 결과 메시지
- `data`: 실제 응답 데이터

정상 응답 예시:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "orderId": 1,
    "status": "INIT"
  }
}
```

오류 응답 예시:

```json
{
  "code": "INVALID_REQUEST",
  "message": "잘못된 요청입니다.",
  "data": null
}
```

검증 오류 응답 예시:

```json
{
  "code": "INVALID_REQUEST",
  "message": "잘못된 요청입니다.",
  "data": {
    "email": "must not be blank",
    "password": "size must be between 8 and 20"
  }
}
```

## 멱등 키

- `Idempotency-Key` 헤더를 받는 요청(주문 생성·주문 취소·결제 시작·재고 늘리기와 줄이기)은 키를 바이트 그대로 비교합니다. 대소문자나 악센트만 달라도(`abcDEF`와 `abcdef`) 서로 다른 요청으로 처리합니다.

## 인증

- 로그인은 기기마다 따로 이어집니다. 한 기기에서 로그아웃하거나 로그인이 끝나도 다른 기기의 로그인은 그대로입니다.
- refresh token은 쿠키로만 주고받습니다. 쿠키는 `refreshToken`, `HttpOnly; Secure; SameSite=Strict; Path=/auth`이고 `Max-Age`는 로그인 유효 시간(7일)입니다.
- 받아들여진 가입·로그인·재발급만 새 쿠키를 싣고, 받아들여진 로그아웃은 같은 속성에 빈 값과 `Max-Age=0`을 싣습니다. 그 밖의 응답에는 `Set-Cookie`가 없습니다.
- 응답에 `Authorization` 헤더를 싣지 않습니다.
- 가입·로그인·재발급의 성공 응답 `data`는 같은 모양입니다.

```json
{
  "accessToken": "jwt-access-token",
  "expiresIn": 1800,
  "member": {
    "memberId": 1,
    "email": "user@example.com",
    "username": "tester",
    "role": "ROLE_USER"
  }
}
```

- `expiresIn`: access token을 쓸 수 있는 시간(초)
- 로그인 저장소(Redis)를 쓸 수 없으면 로그인·재발급·로그아웃은 `503 LOGIN_UNAVAILABLE`입니다. 잠시 뒤 다시 시도할 수 있습니다.

### `POST /auth/signup`

설명:
- 회원을 만들고 로그인합니다. 역할은 늘 `ROLE_USER`입니다.
- 이메일과 이름은 앞뒤 공백을 뗀 값으로, 이메일은 ASCII 대문자를 소문자로 바꾼 값으로 저장합니다. 대문자나 앞뒤 공백만 다른 이메일은 같은 이메일입니다.

요청:
- Body

```json
{
  "email": "user@example.com",
  "password": "password123",
  "username": "tester"
}
```

- `email`: 다듬은 값이 이메일 형식(ASCII, `@` 하나, `@` 뒤에 `.`)이고 1~50자, 필수
- `password`: 8~20자, 필수
- `username`: 다듬은 값이 1~12자, 필수
- 그 밖의 필드(`role` 등)는 무시합니다.

응답:
- `201`, 위 공통 `data`와 refresh token 쿠키

실패 응답:
- `400 INVALID_REQUEST`: 입력 오류. `data`에 필드 이름과 사유
- `409 EMAIL_ALREADY_REGISTERED`: 이미 가입된 이메일. 같은 이메일로 동시에 가입해도 하나만 가입되고 나머지는 이 코드입니다.
- `500 MEMBER_CREATED_WITHOUT_LOGIN`: 회원은 만들어졌지만 로그인을 만들지 못함. 쿠키가 없고, 로그인하면 됩니다.

### `POST /auth/login`

설명:
- 이메일과 비밀번호로 로그인합니다. 요청의 쿠키는 보지 않습니다.

요청:
- Body

```json
{
  "email": "user@example.com",
  "password": "password123"
}
```

- `email`: 다듬은 값이 비지 않음, 필수
- `password`: 빈 문자열 아님, 필수

응답:
- `200`, 위 공통 `data`와 refresh token 쿠키

실패 응답:
- `400 INVALID_REQUEST`: 입력 오류
- `401 INVALID_CREDENTIALS`: 회원이 없거나 비밀번호가 틀림. 가입 규칙에 맞지 않는 이메일·비밀번호도 이 코드입니다.
- `503 LOGIN_UNAVAILABLE`

### `POST /auth/reissue`

설명:
- 쿠키의 refresh token으로 access token과 refresh token을 새로 발급합니다. 본문의 refresh token은 받지 않습니다.
- 같은 refresh token으로 보낸 재발급은 하나만 받아들여집니다.
- 재발급으로 바뀐 바로 직전 refresh token은 바뀐 지 10초 안에 오면 거부만 하고, 10초가 지나 오면 그 로그인을 끝냅니다. 그보다 앞의 refresh token은 바로 그 로그인을 끝냅니다. 어느 쪽이든 응답은 같은 거부입니다.

요청:
- Cookie
  - `refreshToken`

응답:
- `200`, 위 공통 `data`와 새 refresh token 쿠키

실패 응답:
- `401 REFRESH_TOKEN_REJECTED`: 쿠키가 없거나, 만료됐거나, 잘못됐거나, 이미 바뀌었거나, 끝난 로그인의 것
- `503 LOGIN_UNAVAILABLE`

### `POST /auth/logout`

설명:
- 쿠키의 refresh token이 가리키는 로그인을 끝내고 쿠키를 지웁니다. 같은 회원의 다른 로그인은 그대로입니다.
- 만료됐거나 이미 바뀐 refresh token이어도 그 로그인을 끝냅니다. 쿠키가 없거나 잘못됐거나 이미 끝난 로그인이어도 `200`이라 여러 번 보내도 됩니다.

요청:
- Cookie
  - `refreshToken`

응답:
- `200`, `data: null`, 쿠키를 지우는 `Set-Cookie`

실패 응답:
- `503 LOGIN_UNAVAILABLE`

## 상품

구매자에게 보이는 상품은 삭제하지 않았고 `status`가 `ON_SALE` 또는 `SOLD_OUT`인 상품입니다. 두 API 모두 로그인이 필요 없습니다.

- 공백은 U+0020 하나만 뜻하고, 글자 수는 UTF-16 코드 단위로 셉니다.
- 경로의 `productId`가 1 이상이고 64비트 정수 범위 안의 수가 아니면 없는 상품으로 보고 `404 PRODUCT_NOT_FOUND`로 답합니다.
- `soldOut`: 품절로 보이는지. `status`가 `SOLD_OUT`이거나 재고 수량이 0이면 `true`입니다. 재고 레코드가 없으면 재고 수량을 0으로 봅니다.
- `description`·`imageUrl`: 값이 없으면 `null`입니다.

### `GET /products`

설명:
- 구매자에게 보이는 상품을 20개씩 나눠 조회합니다. 한 페이지의 개수는 바꿀 수 없고 `size` 같은 매개변수는 읽지 않습니다.
- 검색과 정렬은 나누기 전의 전체 상품에 적용합니다.
- 응답 하나의 상품 수·상품·재고는 같은 때의 값입니다.

요청:
- Query Parameter
  - `keyword`: 선택. 상품 이름의 어디에든 이 검색어가 든 상품을 찾습니다. 앞뒤 공백을 뗀 값으로 찾고, 뗀 값이 비면 검색하지 않습니다. 뗀 값은 50자 이하. 영문 대소문자(A~Z)만 같게 보고 악센트·전각이 다른 글자는 가릅니다. `%`·`_`·`\`는 그 글자 그대로 찾습니다.
  - `sort`: 선택. `LATEST`(최신 등록순, 기본값)·`PRICE_ASC`(가격 낮은 순)·`PRICE_DESC`(가격 높은 순) 중 하나와 똑같은 값. 가격이 같으면 나중에 등록한 상품이 먼저이고, 등록한 때까지 같으면 `productId`가 큰 상품이 먼저입니다.
  - `page`: 선택, 1 이상의 정수. 기본값 1

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "totalCount": 1,
    "totalPages": 1,
    "products": [
      {
        "productId": 21,
        "name": "latest-product",
        "price": 3000,
        "imageUrl": "https://example.com/latest.png",
        "soldOut": false
      }
    ]
  }
}
```

- `totalCount`: 조건에 맞는 전체 상품 수
- `totalPages`: `totalCount`를 20으로 나눠 올림한 값. 상품이 없으면 0. 마지막 쪽보다 큰 `page`는 빈 `products`를 돌려줍니다.

실패 응답:
- `400 INVALID_REQUEST`: `keyword`·`sort`·`page`가 위 제약을 어김. 틀린 매개변수를 모두 `data`에 필드 이름과 사유로 담습니다.

```json
{
  "code": "INVALID_REQUEST",
  "message": "요청 값이 올바르지 않습니다",
  "data": {
    "sort": "정렬은 LATEST, PRICE_ASC, PRICE_DESC 중 하나여야 합니다",
    "page": "페이지 번호는 1 이상인 정수여야 합니다"
  }
}
```

### `GET /products/{productId}`

설명:
- 구매자에게 보이는 상품 하나를 현재 재고 수량과 함께 조회합니다.

요청:
- Path
  - `productId`: 상품 번호

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "productId": 2,
    "name": "latest-product",
    "price": 3000,
    "description": "description",
    "imageUrl": "https://example.com/latest.png",
    "soldOut": false,
    "stockQuantity": 7
  }
}
```

- `stockQuantity`: 재고 레코드가 없으면 `0`

실패 응답:
- `404 PRODUCT_NOT_FOUND`: 없거나 구매자에게 보이지 않는 상품

```json
{
  "code": "PRODUCT_NOT_FOUND",
  "message": "상품을 찾을 수 없습니다",
  "data": null
}
```

## 관리자 상품

다섯 API 모두 `ROLE_ADMIN` 권한이 필요합니다. 로그인과 권한을 다른 오류보다 먼저 따지므로, 입력이 틀렸거나 없는 상품이어도 `401 UNAUTHORIZED`·`403 FORBIDDEN`이 먼저입니다. 경로의 `productId`, `soldOut`, 공백과 글자 수를 세는 법은 '상품' 절과 같습니다. 등록·수정·삭제가 `500 INTERNAL_ERROR`를 받으면 처리됐는지 알 수 없습니다. 목록의 항목과 상세·등록·수정의 응답 `data`는 아래 모양입니다.

```json
{
  "productId": 1,
  "name": "product",
  "price": 10000,
  "description": "description",
  "imageUrl": "https://example.com/product.png",
  "status": "ON_SALE",
  "soldOut": false
}
```

등록과 수정은 같은 본문을 받습니다.

```json
{
  "name": "product",
  "price": 10000,
  "description": "description",
  "imageUrl": "https://example.com/product.png",
  "status": "ON_SALE"
}
```

- `name`: 필수, 문자열. 앞뒤 공백을 뗀 값이 1~50자이고 뗀 값으로 저장합니다. 같은 이름의 상품이 여럿이어도 됩니다.
- `price`: 필수, 원 단위 정수. 1 이상 10,000,000 이하. `1.5`·`1e3`·`"1000"`은 받지 않습니다.
- `status`: 필수. `ON_SALE`·`SOLD_OUT`·`STOPPED` 중 하나와 똑같은 문자열
- `description`: 선택, 문자열. 2,000자 이하. 다듬지 않고 그대로 저장합니다.
- `imageUrl`: 선택, 문자열. 앞뒤 공백을 뗀 값이 소문자 `https://`로 시작하고 500자 이하이며 뗀 값으로 저장합니다.
- `description`·`imageUrl`이 없거나 `null`이거나 빈 문자열·공백뿐이면 값이 없는 것으로 보고 `null`로 저장합니다.
- 다섯 필드 밖의 키는 무시합니다.
- 틀린 필드는 모두 모아 `400 INVALID_REQUEST`로 거부하고 `data`에 필드 이름과 사유를 담습니다. 본문이 JSON 객체가 아니거나 JSON으로 읽을 수 없으면(1,000자리를 넘는 숫자 포함) `data`는 `null`입니다.

```json
{
  "code": "INVALID_REQUEST",
  "message": "요청 값이 올바르지 않습니다",
  "data": {
    "name": "상품 이름은 앞뒤 공백을 떼고 1자 이상 50자 이하인 문자열이어야 합니다",
    "price": "가격은 1 이상 10000000 이하인 정수여야 합니다"
  }
}
```

### `GET /admin/products`

설명:
- 삭제하지 않은 모든 상품을 판매 중지(`STOPPED`)까지 포함해 조회합니다. 페이지 나누기·검색·정렬과 응답의 `totalCount`·`totalPages`는 `GET /products`와 같습니다.

요청:
- Query Parameter
  - `keyword`·`sort`·`page`: `GET /products`와 같습니다.

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "totalCount": 1,
    "totalPages": 1,
    "products": [
      {
        "productId": 1,
        "name": "product",
        "price": 10000,
        "description": "description",
        "imageUrl": "https://example.com/product.png",
        "status": "STOPPED",
        "soldOut": false
      }
    ]
  }
}
```

실패 응답:
- `400 INVALID_REQUEST`: `GET /products`와 같습니다.
- `401 UNAUTHORIZED`, `403 FORBIDDEN`

### `GET /admin/products/{productId}`

설명:
- 삭제하지 않은 상품 하나를 판매 상태와 상관없이 조회합니다.

요청:
- Path
  - `productId`: 상품 번호

응답:
- `200`, 위 관리자 상품 `data`

실패 응답:
- `401 UNAUTHORIZED`, `403 FORBIDDEN`
- `404 PRODUCT_NOT_FOUND`: 없거나 삭제한 상품

### `POST /admin/products`

설명:
- 상품과 수량 0인 재고를 함께 만듭니다. 재고를 늘리기 전까지 `soldOut`은 `true`입니다.
- 멱등 키가 없어 같은 본문을 두 번 보내면 상품이 둘 생깁니다.

요청:
- Body: 위 등록·수정 본문

응답:
- `201`, 위 관리자 상품 `data`

실패 응답:
- `400 INVALID_REQUEST`: 본문이 입력 제약을 어김
- `401 UNAUTHORIZED`, `403 FORBIDDEN`

### `PUT /admin/products/{productId}`

설명:
- 상품의 값을 모두 본문 값으로 바꿉니다. 싣지 않았거나 `null`인 `description`·`imageUrl`은 비웁니다.
- 입력 제약을 상품이 있는지보다 먼저 따집니다.
- 같은 상품의 수정·삭제가 겹치면 하나씩 처리합니다. 먼저 끝난 삭제 뒤의 수정은 `PRODUCT_NOT_FOUND`이고, 겹친 수정끼리 값이 섞이지 않습니다.

요청:
- Path
  - `productId`: 상품 번호
- Body: 위 등록·수정 본문

응답:
- `200`, 위 관리자 상품 `data`

실패 응답:
- `400 INVALID_REQUEST`: 본문이 입력 제약을 어김
- `401 UNAUTHORIZED`, `403 FORBIDDEN`
- `404 PRODUCT_NOT_FOUND`: 없거나 삭제한 상품

### `DELETE /admin/products/{productId}`

설명:
- 상품을 soft delete합니다. 삭제한 상품은 구매자·관리자 목록과 상세에 나오지 않고 수정·삭제할 수 없습니다.

요청:
- Path
  - `productId`: 상품 번호
- 요청 바디 없음

응답:
- `200`, `data: null`

실패 응답:
- `401 UNAUTHORIZED`, `403 FORBIDDEN`
- `404 PRODUCT_NOT_FOUND`: 없거나 이미 삭제한 상품

## 관리자 재고

네 API 모두 `ROLE_ADMIN` 권한이 필요하고 성공은 모두 `200`입니다. 로그인과 권한을 다른 오류보다 먼저 따집니다. 경로의 `productId`, `soldOut`, 공백과 글자 수를 세는 법은 '상품' 절과 같습니다. 없거나 삭제한 상품은 `404 PRODUCT_NOT_FOUND`로 답합니다. 재고는 상품을 등록할 때 0으로 만들어지므로 따로 만드는 API가 없습니다.

`reason`은 재고가 바뀐 사유입니다.

| 값 | 뜻 | 누가 |
| --- | --- | --- |
| `INBOUND` | 입고 | 운영자, 늘리기만 |
| `DISPOSAL` | 폐기 | 운영자, 줄이기만 |
| `ADJUSTMENT` | 조정 | 운영자, 늘리기·줄이기 |
| `ORDER_CREATED` | 주문 생성 | 서버 |
| `ORDER_EXPIRED` | 주문 만료 | 서버 |
| `ORDER_ABANDONED` | 기존 주문 포기 | 서버 |
| `ORDER_CANCELED` | 주문 취소 | 서버 |

### `GET /admin/products/{productId}/stock`

설명:
- 상품 하나의 지금 재고를 조회합니다.

요청:
- Path
  - `productId`: 상품 번호

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "productId": 1,
    "stockQuantity": 12,
    "soldOut": false
  }
}
```

실패 응답:
- `401 UNAUTHORIZED`, `403 FORBIDDEN`
- `404 PRODUCT_NOT_FOUND`: 없거나 삭제한 상품

### `POST /admin/products/{productId}/stock/increase`

설명:
- 재고를 늘리고 이력을 남깁니다.
- 늘린 뒤 재고 수량이 재고 상한 1,000,000을 넘으면 거부합니다. 주문으로 돌아오는 재고에는 상한이 없습니다.

요청:
- Header
  - `Idempotency-Key`: 필수, 1~64자. 재고 멱등 키
- Path
  - `productId`: 상품 번호
- Body

```json
{
  "reason": "INBOUND",
  "quantity": 5,
  "memo": "12월 입고"
}
```

- `reason`: `INBOUND`·`ADJUSTMENT` 중 하나, 필수
- `quantity`: 변경 수량. 1 이상 10,000 이하의 정수, 필수. `1.5`나 `"5"`는 거부합니다.
- `memo`: 선택. 앞뒤 공백을 떼고 100자 이하인 문자열. 없거나 `null`이거나 뗀 값이 비면 메모가 없는 것입니다.

운영자는 재고를 바꾸려는 의도마다 새 재고 멱등 키를 만들고, 응답을 받지 못했거나 서버 오류를 받은 변경을 다시 보낼 때는 같은 키를 씁니다. 키는 운영자마다 따로이고 늘리기와 줄이기가 함께 씁니다. 받아들여진 변경의 키는 그 변경에 묶여 만료되지 않고, 거부된 요청의 키는 묶이지 않습니다.

묶인 키로 같은 내용이 다시 오거나 동시에 오면 재고를 다시 바꾸지 않고 처음과 같은 응답을 줍니다. 그 사이 상품을 삭제했어도 같습니다. 상품, 늘리기인지 줄이기인지, `reason`, `quantity`, 다듬은 `memo` 중 하나라도 다르면 `STOCK_IDEMPOTENCY_KEY_CONFLICT`로 거부합니다.

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "stockQuantity": 17
  }
}
```

- `stockQuantity`: 바뀐 뒤 재고 수량

실패 응답:

요청은 입력 제약 → 재고 멱등 키에 묶인 변경 → 상품 → 재고 상한 순으로 따져 처음 걸리는 것이 답합니다. 거부된 요청은 재고와 이력을 바꾸지 않습니다.

- `400 INVALID_REQUEST`: 입력 제약을 어김. 틀린 값을 모두 모아 `data`에 필드 이름과 사유를 담고, 재고 멱등 키의 이름은 `Idempotency-Key`입니다. 본문이 JSON 객체가 아니거나 JSON으로 읽을 수 없으면 `data`는 `null`입니다.
- `401 UNAUTHORIZED`, `403 FORBIDDEN`
- `404 PRODUCT_NOT_FOUND`: 없거나 삭제한 상품
- `409 STOCK_IDEMPOTENCY_KEY_CONFLICT`: 재고 멱등 키가 다른 내용의 변경에 묶여 있음
- `409 STOCK_LIMIT_EXCEEDED`: 재고 상한을 넘음
- `500 INTERNAL_ERROR`: 처리됐는지 알 수 없으니 같은 키와 같은 본문으로 다시 보냅니다.

### `POST /admin/products/{productId}/stock/decrease`

설명:
- 재고를 줄이고 이력을 남깁니다.
- 요청·응답과 재고 멱등 키의 규칙은 늘리기와 같고 아래만 다릅니다.

요청:
- Body
  - `reason`: `DISPOSAL`·`ADJUSTMENT` 중 하나, 필수

실패 응답:
- 재고 상한 대신 재고가 모자란지를 봅니다. `409 STOCK_NOT_ENOUGH`: 지금 재고보다 많이 줄이려 함

### `GET /admin/products/{productId}/stock/histories`

설명:
- 상품의 재고 변경 이력을 나중에 처리된 것부터 20개씩 나눠 조회합니다. 운영자의 변경과 주문으로 바뀐 재고가 모두 나옵니다.
- 응답 하나의 이력 수와 이력은 같은 때의 값입니다.

요청:
- Path
  - `productId`: 상품 번호
- Query Parameter
  - `page`: 선택, 1 이상의 정수. 기본값 1. 마지막 페이지를 넘으면 `histories`가 빈 배열입니다.

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "totalCount": 2,
    "totalPages": 1,
    "histories": [
      {
        "changedAt": "2026-12-23T12:30:00+09:00",
        "changeQuantity": -3,
        "stockQuantity": 7,
        "reason": "ORDER_CREATED",
        "memo": null,
        "operator": null,
        "orderId": 25
      },
      {
        "changedAt": "2026-12-23T12:00:00+09:00",
        "changeQuantity": 10,
        "stockQuantity": 10,
        "reason": "INBOUND",
        "memo": "12월 입고",
        "operator": {
          "memberId": 10,
          "username": "admin"
        },
        "orderId": null
      }
    ]
  }
}
```

- `changeQuantity`: 늘면 양수, 줄면 음수
- `stockQuantity`: 바뀐 뒤 재고 수량
- `operator`: 바꾼 운영자. 주문으로 바뀌었으면 `null`
- `orderId`: 재고를 바꾼 주문. 운영자가 바꿨으면 `null`

실패 응답:
- `401 UNAUTHORIZED`, `403 FORBIDDEN`
- `404 PRODUCT_NOT_FOUND`: 없거나 삭제한 상품. 틀린 `page`보다 먼저 따집니다.
- `400 INVALID_REQUEST`: `page`가 1 이상의 정수가 아님

## 장바구니

네 API 모두 로그인이 필요하고, 요청한 회원의 장바구니만 다룹니다. 한 장바구니에 같은 상품은 한 줄이고, 상품마다 수량은 1~99, 상품은 20개까지입니다.

### `POST /cart/items`

설명:
- 장바구니에 상품을 담습니다. 이미 있는 상품이면 수량을 더하고, 담은 때와 순서는 바뀌지 않습니다.
- 재고보다 많이 담아도 받아들입니다. 재고가 모자란 것은 조회의 `availability`로 알립니다.
- 상품이 20개 이상인 장바구니에는 새 상품을 담을 수 없습니다. 이미 있는 상품의 수량은 더할 수 있습니다.

요청:
- Body

```json
{
  "productId": 123,
  "quantity": 2
}
```

- `productId`: 양의 정수, 필수
- `quantity`: 정수, 필수. 1 이상 99 이하

응답:
- HTTP Status: `201 Created`

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "productId": 123,
    "quantity": 5,
    "itemCount": 3
  }
}
```

- `quantity`: 담은 뒤 그 상품의 장바구니 수량
- `itemCount`: 장바구니에 담긴 상품의 개수. 수량의 합이 아닙니다.

아래 순서로 따져 먼저 걸린 오류 하나로 답합니다.
1. 필드가 없거나 정수가 아님, `productId`가 양수가 아님: `INVALID_REQUEST`
2. `quantity`가 1~99 밖: `CART_QUANTITY_OUT_OF_RANGE`
3. 상품이 없거나 삭제됐거나 판매 중지: `CART_PRODUCT_NOT_FOR_SALE`
4. 품절로 보이는 상품: `CART_PRODUCT_SOLD_OUT`
5. 장바구니에 없는 상품이고 상품이 20개 이상: `CART_FULL`
6. 더한 수량이 99 초과: `CART_QUANTITY_OUT_OF_RANGE`

### `GET /cart`

설명:
- 장바구니를 조회합니다. `items`는 담은 때의 내림차순(최근에 담은 상품이 위)이고, 담은 때가 같으면 나중에 만든 줄이 위입니다.
- 이름·가격·대표 사진은 저장해 둔 값이 아니라 지금 상품의 값입니다.
- 상품 행 자체가 없는 장바구니 상품은 응답에서 빼고 WARN 로그를 남깁니다.

요청:
- 요청 바디 없음
- 요청 파라미터 없음

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "items": [
      {
        "productId": 123,
        "name": "상품명",
        "price": 10000,
        "imageUrl": "https://...",
        "quantity": 5,
        "lineAmount": 50000,
        "availability": "INSUFFICIENT_STOCK",
        "stockQuantity": 3
      },
      {
        "productId": 456,
        "name": "판매를 멈춘 상품",
        "price": null,
        "imageUrl": null,
        "quantity": 1,
        "lineAmount": null,
        "availability": "DISCONTINUED",
        "stockQuantity": null
      }
    ],
    "itemCount": 2
  }
}
```

`availability`는 조회할 때의 상품과 재고로 정하며, 위에서부터 처음 맞는 값입니다.

| 값 | 뜻 | 함께 바뀌는 필드 |
| --- | --- | --- |
| `DISCONTINUED` | 삭제됐거나 판매 중지인 상품 | `price`·`imageUrl`·`lineAmount`가 `null` |
| `SOLD_OUT` | 품절로 보이는 상품 | 없음 |
| `INSUFFICIENT_STOCK` | 재고가 장바구니 수량보다 적음 | `stockQuantity`에 지금 재고. 나머지 값에서는 `null` |
| `AVAILABLE` | 살 수 있음 | 없음 |

- `imageUrl`은 대표 사진이 없는 상품이면 언제나 `null`입니다.
- 합계 금액은 주지 않습니다.

### `PATCH /cart/items/{productId}`

설명:
- 장바구니 상품의 수량을 보낸 값으로 바꿉니다. 판매 종료이거나 품절인 상품도, 재고보다 큰 수량으로도 바꿀 수 있습니다.

요청:
- Path
  - `productId`: 상품 번호. 양의 정수가 아니면 장바구니에 없는 상품으로 답합니다.
- Body

```json
{
  "quantity": 5
}
```

- `quantity`: 정수, 필수. 1 이상 99 이하

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "productId": 123,
    "quantity": 5,
    "itemCount": 3
  }
}
```

아래 순서로 따져 먼저 걸린 오류 하나로 답합니다.
1. `quantity`가 없거나 정수가 아님: `INVALID_REQUEST`
2. `quantity`가 1~99 밖: `CART_QUANTITY_OUT_OF_RANGE`
3. 장바구니에 없는 상품: `CART_ITEM_NOT_FOUND`

### `DELETE /cart/items?productIds=`

설명:
- 장바구니에서 상품을 하나 이상 한 번에 지웁니다. 모두 지워지거나 하나도 지워지지 않습니다.
- 장바구니에 없는 상품 번호는 이미 지운 것으로 보고 성공으로 답합니다.

요청:
- Query
  - `productIds`: 쉼표로 이은 상품 번호, 필수(예: `1,2,3`). 하나라도 양의 정수가 아니거나 빈 값이 있으면 `INVALID_REQUEST`이고 아무것도 지우지 않습니다.
- 요청 바디 없음

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "itemCount": 1
  }
}
```

장바구니 API 실패 응답:

| 코드 | HTTP Status | 언제 |
| --- | --- | --- |
| `INVALID_REQUEST` | 400 | 형식이 틀림. 필드를 가릴 수 있으면 `data`에 필드별 사유를 싣습니다 |
| `CART_QUANTITY_OUT_OF_RANGE` | 400 | 넣는 수량, 바꿀 수량, 더한 수량이 1~99 밖 |
| `UNAUTHORIZED` | 401 | 로그인하지 않음 |
| `CART_ITEM_NOT_FOUND` | 404 | 수량을 바꾸려는 상품이 장바구니에 없음 |
| `CART_PRODUCT_NOT_FOR_SALE` | 409 | 담으려는 상품이 없거나 삭제됐거나 판매 중지 |
| `CART_PRODUCT_SOLD_OUT` | 409 | 담으려는 상품이 품절로 보임 |
| `CART_FULL` | 409 | 상품이 20개 이상인 장바구니에 새 상품을 담음 |
| `INTERNAL_ERROR` | 500 | 서버가 처리하지 못함. 겹친 요청에 세 번 다 진 경우도 해당합니다 |

같은 장바구니에 요청이 겹치면 하나씩 차례로 처리한 것과 같은 결과가 됩니다. 겹쳐서 진 요청은 서버가 처음을 포함해 세 번까지 다시 처리합니다. 다만 응답의 `itemCount`에는 겹친 다른 요청의 결과가 반영될 수 있습니다.

주문 생성은 장바구니를 바꾸지 않습니다. 장바구니 주문(`orderSource`가 `CART`)의 결제가 완료되면, 서버가 결제 완료와 같은 트랜잭션에서 그 회원의 장바구니에서 주문한 상품을 주문 수량만큼 뺍니다. 별도 API는 없습니다. 남는 수량이 0 이하가 되면 장바구니 상품을 지우고, 장바구니에 없는 상품은 건너뜁니다. 이 빼기와 겹친 같은 상품의 담기·수량 변경·삭제는 빼기가 끝나기를 기다린 뒤 처리됩니다.

## 주문

### `POST /orders`

설명:
- 회원의 주문을 생성합니다. 만든 주문의 상품만큼 재고가 바로 줄고, 장바구니는 바꾸지 않습니다.
- 회원마다 진행 중인 주문은 많아야 하나입니다. 진행 중인 주문은 만료 시점(주문 시각 + 결제 기한) 전인 결제 전 주문, 또는 확인 중인 결제 시도가 있는 결제 전 주문입니다. 진행 중인 주문이 있으면 새 주문을 만들지 않고, 진행 중이 아닌 결제 전 주문이 남아 있으면 그 주문을 만료로 취소한 뒤 새 주문을 만듭니다.
- 단가는 주문을 처리할 때의 상품 가격이고, 주문 금액은 품목마다 단가 × 수량을 더한 값입니다.
- 중복 요청 방지를 위해 `Idempotency-Key` 헤더가 필요합니다.

요청:
- Header
  - `Idempotency-Key`: 필수, 1~64자
- Body

```json
{
  "items": [
    {
      "productId": 1,
      "quantity": 2
    }
  ],
  "expectedAmount": 20000,
  "orderSource": "CART"
}
```

- `items`: 1개 이상 필요. 같은 `productId`는 한 줄만
- `productId`: 양의 정수, 필수
- `quantity`: 1 이상 99 이하의 정수, 필수
- `expectedAmount`: 주문서에 보인 합계(본 금액). 양의 정수, 필수
- `orderSource`: 주문을 시작한 곳. `CART`(장바구니 주문) 또는 `DIRECT`(바로 주문), 필수. 실려 온 값을 그대로 저장하고 그 상품이 장바구니에 있는지 따지지 않습니다.
- 정수 필드에 `1.5`나 `"1"`을 실으면 `INVALID_REQUEST`입니다.

클라이언트는 주문하려는 의도마다 새 값을 만들고, 같은 주문서에서 다시 누를 때는 같은 값을 보냅니다. 응답을 받지 못했거나 서버 오류를 받은 뒤 다시 누른 것과 연달아 누른 것이 여기에 듭니다. 같은 값이 겹치면 안 되는 범위는 그 회원의 주문들이고, 값은 만료되지 않습니다.

같은 `Idempotency-Key`로 다시 오거나 동시에 온 요청은 새 주문을 만들지 않고 그 키에 묶인 주문을 지금 상태로 201에 담습니다. 그 사이 결제가 끝났거나 취소됐으면 `PAID`·`CANCELED`가 나옵니다. 상품별 수량·`expectedAmount`·`orderSource`가 그 주문과 다르면 `ORDER_IDEMPOTENCY_KEY_CONFLICT`로 거부합니다. 상품의 순서는 따지지 않습니다. 거부된 요청의 키는 어느 주문에도 묶이지 않습니다.

응답:
- HTTP Status: `201 Created`

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "orderId": 1,
    "totalPrice": 20000,
    "status": "INIT"
  }
}
```

실패 응답:

요청은 입력 제약 → 같은 키에 묶인 주문 → 진행 중인 주문 → 살 수 없는 상품 → 재고 → 본 금액 순으로 따져 처음 걸리는 것이 답합니다. 거부된 요청은 주문을 만들지 않고 재고를 바꾸지 않습니다. 같은 회원의 다른 주문 생성이나 주문 만료와 동시에 와서 경합에 지면 처음부터 다시 판정해 아래 코드 중 하나로 답합니다.

- `400 INVALID_REQUEST`: `Idempotency-Key` 헤더 누락·빈 값 또는 64자 초과, 본문의 입력 제약 위반, 같은 `productId`가 여러 줄
- `409 ORDER_IDEMPOTENCY_KEY_CONFLICT`: 그 `Idempotency-Key`에 묶인 주문과 상품별 수량·`expectedAmount`·`orderSource`가 다름
- `409 ORDER_IN_PROGRESS`: 그 회원에게 진행 중인 주문이 있음. 진행 중인 주문은 그대로입니다.
- `409 ORDER_PRODUCT_NOT_ORDERABLE`: 없거나 삭제됐거나 판매 중지인 상품이 있음. 셋을 가르지 않습니다.
- `409 ORDER_OUT_OF_STOCK`: 품절 상태이거나 재고가 주문 수량보다 적거나 재고 정보가 없는 상품이 있음
- `409 ORDER_AMOUNT_CHANGED`: `expectedAmount`가 지금 상품 가격으로 계산한 합계와 다름
- `500 INTERNAL_ERROR`: 서버가 처리하지 못함. 처리됐는지 알 수 없으니 같은 키와 같은 본문으로 다시 보냅니다. 경합에 세 번 다 진 경우도 여기에 듭니다.

### `GET /orders/in-progress`

설명:
- 로그인한 회원의 진행 중인 주문을 조회합니다(진행 중인 주문의 뜻은 `POST /orders`). 없으면 오류가 아니라 `order`가 `null`인 응답을 줍니다.

요청:
- 요청 바디·파라미터 없음

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "order": {
      "orderId": 12,
      "totalPrice": 20000,
      "orderSource": "CART",
      "pendingPaymentNumber": "PAY-01HXXX...",
      "items": [
        {
          "productId": 5,
          "productName": "상품 이름",
          "unitPrice": 10000,
          "quantity": 2
        }
      ]
    }
  }
}
```

- `pendingPaymentNumber`: 확인 중인 결제 시도가 있을 때만 그 결제 번호를 줍니다. 없으면 내보내지 않습니다.
- `items`: 주문에 담긴 순서대로 줍니다. `unitPrice`는 주문 시점 단가이고, `productName`은 지금 상품 이름입니다.

### `POST /orders/{orderId}/abandon`

설명:
- 회원이 자신의 결제 전 주문을 포기해 취소합니다(기존 주문 포기). 그 주문의 결제 대기 시도를 중단으로 끝내고, 같은 트랜잭션에서 주문 수량만큼 재고를 돌려놓습니다. 응답에서 취소로 보일 때 재고는 이미 돌아와 있습니다.
- 멱등 키를 받지 않습니다. 이미 취소된 주문으로 다시 오거나 동시에 오면 아무것도 바꾸지 않고 `CANCELED`를 돌려주며, 재고는 한 번만 돌아옵니다.
- 포기된 주문의 결제 대기 시도로 승인 요청이 오면 결제사를 부르지 않고 `ORDER_NOT_PAYABLE`로 거부합니다.

요청:
- Path
  - `orderId`: 주문 ID. 양의 정수
- 요청 바디 없음

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "orderId": 12,
    "status": "CANCELED"
  }
}
```

실패 응답:

요청은 입력 제약 → 주문 확인 → 취소 여부 → 결제 완료 여부 → 확인 중인 결제 시도 순으로 따져 처음 걸리는 것이 답합니다. 거부된 요청은 주문·결제 시도·재고를 바꾸지 않습니다. 승인·결제 시작·주문 만료와 동시에 와서 경합에 지면 처음부터 다시 판정해 아래 코드 중 하나로 답합니다.

- `400 INVALID_REQUEST`: `orderId`가 양의 정수가 아님
- `404 ORDER_NOT_FOUND`: 주문이 없거나 다른 회원의 주문
- `409 ORDER_ALREADY_PAID`: 결제가 완료된 주문. 부분취소로 `PAID`에 남은 주문도 같습니다.
- `409 PAYMENT_RESULT_PENDING`: 그 주문에 확인 중인 결제 시도가 있음
- `500 INTERNAL_ERROR`: 서버가 처리하지 못함. 경합에 세 번 다 진 경우도 여기에 듭니다.

### `POST /orders/{orderId}/cancel`

설명:
- 회원이 자신의 주문을 취소합니다. **`PAID`(결제 완료) 주문만 취소할 수 있습니다.**
- `INIT`(결제 전) 주문은 이 API로 취소할 수 없습니다. 그 주문에 걸린 결제의 유무·상태와 무관하게 취소 불가로 거부합니다. 결제 전 주문은 기존 주문 포기(`POST /orders/{orderId}/abandon`)로 취소하거나 주문 만료가 정리합니다.
- `PAID` 취소: **품목과 수량을 지정해 일부만 취소할 수 있습니다.** 지정한 품목의 취소수량이 오르고, 그 값어치만큼 환불이 열리며, 취소한 품목만 요청 수량만큼 재고가 복구됩니다. 모든 품목의 잔여수량이 0이 될 때에만 주문이 `CANCELED`로 전이합니다.
- 환불은 취소와 같은 트랜잭션에서 접수하고, 커밋한 뒤 바로 결제사 취소로 보내 그 결과를 응답에 담습니다. 결제사 장애로 보내지 못했거나 결과를 모르면 `PENDING`으로 답하고 서버가 배치로 이어서 진행합니다. 열린 때부터 1시간 안에 완료되지 않았거나 결제사가 거절한 환불은 운영자 환불 대상으로 넘기며(→ '관리자 환불'), 구매자에게는 완료될 때까지 `PENDING`으로 보입니다.
- **품목 목록을 생략하면 잔여가 남은 품목의 잔여 전부**를 취소합니다. 전액취소는 부분취소의 특수한 경우이며 같은 주소·같은 경로를 지납니다.
- 중복 요청 방지를 위해 `Idempotency-Key` 헤더가 필요합니다.

요청:
- Path
  - `orderId`: 주문 ID. 양의 정수
- Header
  - `Idempotency-Key`: 필수, 1~64자
- Body (선택 — 없으면 잔여 전부 취소)
  - `items`: 취소할 품목 목록. 없거나 비면 잔여가 남은 품목의 잔여 전부로 봅니다.
    - `items[].orderItemId`: 주문 품목 ID. 필수, 양의 정수.
    - `items[].quantity`: 취소 수량. 필수, 정수(`1.5`나 `"1"`은 받지 않습니다). 1보다 작으면 `CANCEL_ITEMS_INVALID`로 거부합니다.

```json
{
  "items": [
    { "orderItemId": 11, "quantity": 2 }
  ]
}
```

같은 `orderItemId`가 여러 줄로 오면 합치지 않고 거부합니다. 취소는 되돌릴 수 없어 모호한 의도를 서버가 해석해 실행하지 않습니다.

클라이언트는 취소 요청마다 고유값을 만들고, **재시도할 때는 같은 값과 같은 품목·수량을 다시 보냅니다.** 응답을 받지 못했을 때와 `PENDING`인 환불의 지금 상태를 알고 싶을 때가 여기에 듭니다. 값이 바뀌면 새 요청으로 처리되어 중복 방지가 무의미해집니다. 같은 값이 겹치면 안 되는 범위는 그 회원의 모든 취소이고, 값은 만료되지 않습니다.

응답:
- `refundStatus`: 이번 취소로 열린 환불의 상태. `PENDING`(진행 중) / `SUCCEEDED`(완료) 둘뿐이며, 내부 환불 상태 다섯이 아래처럼 접힙니다.

  | 내부 환불 상태 | `refundStatus` |
  | --- | --- |
  | `SUCCEEDED` | `SUCCEEDED` |
  | `READY` · `IN_PROGRESS` · `UNKNOWN` · `MANUAL_REVIEW` | `PENDING` |

- `refundedAmount`: 이번 요청으로 환불되는 금액 — **이번에 취소한 품목의 값어치**(`Σ(주문 시점 단가 × 취소 수량)`)입니다. 주문 총액도, 그 결제에 열린 환불 금액의 합도 아닙니다.
- `remainingAmount`: 앞으로 더 취소할 수 있는 금액(`승인 금액 − 돌려주기로 한 금액`). 취소 가능 여부 판정은 이 금액이 아니라 **품목별 잔여수량**이 합니다 — 두 값이 답하는 질문이 다릅니다. 결과를 모르는 환불도 한도를 이미 잡고 있어 여기서 빠지므로, "아직 안 돌아온 돈"이 아니라 취소 가능 금액입니다.

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "orderId": 1,
    "status": "CANCELED",
    "refundStatus": "SUCCEEDED",
    "refundedAmount": 10000,
    "remainingAmount": 0
  }
}
```

같은 `Idempotency-Key`로 다시 요청하면 새 환불을 만들지 않고 결제사에 취소를 새로 보내지도 않으며, 앞서 만든 환불의 결과를 응답합니다(실패가 아닙니다). `refundedAmount`는 그 취소를 받아들일 때의 값이고, `status`·`refundStatus`·`remainingAmount`는 지금 값입니다. 재생 여부는 **주문 상태가 아니라 그 회원·요청 키의 환불이 이미 있는가**로 판정하므로, 주문이 부분취소로 `PAID`에 남아 있거나 모두 취소돼 `CANCELED`가 됐어도 같게 동작합니다. 같은 키의 요청이 동시에 와도 환불은 하나만 생기고 모두 같은 결과를 받습니다.

**같은 키에 다른 주문이나 다른 품목·수량이 실려 오면 거부합니다.** 품목별 수량으로 대조하며 목록의 순서는 따지지 않습니다. 본문이 없는 요청과 빈 품목 목록은 같은 요청이고, 품목을 고르지 않은 요청과 남은 품목을 모두 골라 보낸 요청은 다른 요청입니다.

실패 응답:

요청은 입력 제약 → 주문 확인 → 같은 키의 환불 → 주문 상태 → 취소 품목 순으로 따져 처음 걸리는 것이 답합니다. 거부된 요청은 아무것도 바꾸지 않고 결제사 취소도 보내지 않습니다. 다른 취소와 동시에 와서 경합에 지면 처음부터 다시 판정해 아래 코드 중 하나로 답합니다.

- `400 INVALID_REQUEST`: `Idempotency-Key` 헤더 누락·빈 값 또는 64자 초과, `orderId`가 양의 정수가 아님, 목록에 `null` 원소, `orderItemId`가 없거나 양의 정수가 아님, `quantity`가 없거나 정수가 아님
- `404 ORDER_NOT_FOUND`: 주문이 없거나 다른 회원의 주문
- `409 CANCEL_IDEMPOTENCY_KEY_CONFLICT`: 그 `Idempotency-Key`가 이미 다른 주문이나 다른 품목·수량의 취소에 쓰였음. 앞 환불을 그대로 돌려주면 요청한 취소가 실행되지 않았는데 성공 응답이 나가므로 거부합니다.
- `409 ORDER_NOT_CANCELLABLE`: 주문이 결제 완료가 아님(`INIT`, 이미 `CANCELED`). 같은 키의 환불이 이미 있으면 상태를 보기 전에 그 결과를 돌려주므로, 취소로 종착한 주문의 재요청은 이 거부에 걸리지 않습니다.
- `400 CANCEL_ITEMS_INVALID`: 같은 `orderItemId`가 여러 줄, 그 주문에 없는 `orderItemId`, `quantity`가 1보다 작음. 남의 주문 품목인지 없는 품목인지 구분해 알려주지 않습니다.
- `409 CANCEL_QUANTITY_EXCEEDED`: 남은 수량보다 많이 취소하려 함. 한 품목이라도 넘으면 요청 전체가 거부됩니다. 잘못된 줄이 함께 있으면 `CANCEL_ITEMS_INVALID`가 먼저 답합니다.
- `500 INTERNAL_ERROR`: 서버가 처리하지 못함. 처리됐는지 알 수 없으니 같은 키와 같은 품목·수량으로 다시 보냅니다. 동시에 온 취소와의 경합에 세 번 다 진 경우도, 결제 완료 주문에 승인 결과를 모르는 결제가 함께 걸린 것처럼 생기지 않아야 할 조합도 여기에 듭니다.

### `GET /orders`

설명:
- 로그인한 회원의 주문 내역을 최신순으로 조회합니다. 주문 내역에 보이는 주문만 담습니다(아래 `historyStatus`).
- 커서 방식으로 나눠 보냅니다. 다음 페이지는 응답의 `nextCursor`를 `cursor`로 보내 받습니다. 목록을 넘기는 사이 주문이 생기거나 보이지 않게 돼도 계속 보이던 주문이 두 번 나오거나 빠지지 않고, 보이지 않는 주문이 섞여 있어도 보일 주문이 남아 있으면 `size`개를 채웁니다.
- 한 주문은 결제 시도가 여럿이어도 한 번만 나옵니다. 결제 번호와 시도마다의 결과는 내보내지 않습니다.
- 응답 하나의 값은 한 시점의 것입니다. 취소나 결제 확정이 조회와 겹쳐도 한 주문의 구분, 취소된 수량, 환불 요약이 서로 다른 때의 값으로 섞이지 않습니다.

요청:
- Query Parameter
  - `cursor`: 선택, 양의 정수. 앞 응답의 `nextCursor`를 그대로 보냅니다. 없으면 가장 최근 주문부터입니다.
  - `size`: 선택, 1 이상 50 이하의 정수. 기본값 20

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "orders": [
      {
        "orderId": 12,
        "orderedAt": "2026-11-23T12:30:05+09:00",
        "totalPrice": 20000,
        "productName": "첫 품목의 상품 이름",
        "itemCount": 2,
        "historyStatus": "PAID",
        "cancelRefund": {
          "amount": 10000,
          "status": "SUCCEEDED"
        },
        "rejectedRefund": null
      }
    ],
    "nextCursor": 12
  }
}
```

- `orderedAt`: 주문을 만든 시각. 초까지, 시간대를 붙여 줍니다.
- `productName`: 첫 품목의 상품 이름. 지금 상품 이름을 읽으므로 주문 뒤에 이름이 바뀌었으면 바뀐 이름이 나옵니다. 판매 중지되거나 삭제된 상품도 이름을 줍니다.
- `itemCount`: 품목 수
- `historyStatus`: 주문 내역 구분. 그 주문의 모든 결제 시도를 보고 아래 표를 위에서부터 따져 처음 걸리는 줄이 정합니다. 어느 줄에도 걸리지 않는 주문(결제를 시작하지 않았거나 결제 대기·실패·중단 시도뿐인 주문)은 목록에 없습니다.

  | 순서 | 조건 | 값 |
  | --- | --- | --- |
  | 1 | 확인 중(`IN_PROGRESS`·`UNKNOWN`)인 결제 시도가 있다 | `PENDING` (확인 중) |
  | 2 | 주문이 `PAID`다. 부분취소돼도 남은 품목이 있으면 여기 | `PAID` (결제 완료) |
  | 3 | `SUCCEEDED`인 결제 시도가 있고 주문이 `CANCELED`다 | `CANCELED` (전부 취소) |
  | 4 | `REJECTED`인 결제 시도가 있다 | `REJECTED` (결제 불성립) |

- `cancelRefund`: 취소 환불. 금액(`amount`)은 `SUCCEEDED`인 결제 시도에서 취소로 연 환불 금액의 합입니다. 취소한 적이 없으면 `null`입니다.
- `rejectedRefund`: 불성립 환불. 금액은 `REJECTED`인 모든 결제 시도의 돌려줄 금액을 더한 값입니다. 그런 시도가 없으면 `null`입니다.
- 두 환불의 `status`: 그 금액에 합친 환불 가운데 하나라도 완료가 아니면 `PENDING`(진행 중), 모두 완료면 `SUCCEEDED`(완료)입니다. 운영자 환불 대상인 환불도 `PENDING`입니다. 실제로 돌아간 금액 누계는 내보내지 않습니다.
- `nextCursor`: 더 읽을 주문이 없으면 `null`. 보이는 주문이 하나도 없으면 빈 `orders`와 `null`을 성공으로 줍니다.

실패 응답:
- `401 UNAUTHORIZED`: 로그인하지 않음. 입력 값이 틀렸어도 이 응답이 먼저입니다.
- `400 INVALID_REQUEST`: `cursor`가 양의 정수가 아니거나 `size`가 1~50의 정수가 아님

### `GET /orders/{orderId}`

설명:
- 로그인한 회원의 주문 하나를 품목과 함께 조회합니다. 값은 `GET /orders`의 한 줄과 같고 `items`를 더합니다.
- 다른 회원의 주문, 주문 내역에 보이지 않는 자기 주문, 없는 주문은 모두 같은 응답을 받습니다.

요청:
- Path
  - `orderId`: 주문 ID. 양의 정수

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "orderId": 12,
    "orderedAt": "2026-11-23T12:30:05+09:00",
    "totalPrice": 20000,
    "productName": "상품 이름",
    "itemCount": 1,
    "historyStatus": "PAID",
    "cancelRefund": {
      "amount": 10000,
      "status": "SUCCEEDED"
    },
    "rejectedRefund": null,
    "items": [
      {
        "orderItemId": 31,
        "productId": 5,
        "productName": "상품 이름",
        "unitPrice": 10000,
        "quantity": 2,
        "cancelledQuantity": 1
      }
    ]
  }
}
```

- `items`: 주문 생성에 실린 순서대로 줍니다. 같은 주문 멱등 키로 순서를 바꿔 다시 보냈어도 처음 주문 생성의 순서입니다. `unitPrice`는 주문 시점 단가이고, `cancelledQuantity`는 지금까지 취소된 수량입니다. 부분취소(`POST /orders/{orderId}/cancel`)에 보낼 `orderItemId`를 여기서 얻습니다.
- 나머지 필드는 `GET /orders`와 같습니다.

실패 응답:
- `401 UNAUTHORIZED`: 로그인하지 않음. 입력 값이 틀렸어도 이 응답이 먼저입니다.
- `400 INVALID_REQUEST`: `orderId`가 양의 정수가 아님. 주문이 있는지보다 먼저 따집니다.
- `404 ORDER_NOT_FOUND`: 주문이 없거나, 다른 회원의 주문이거나, 주문 내역에 보이지 않는 주문

## 결제

결제 API 세 개는 모두 로그인한 회원만 부를 수 있고, 응답 `data`는 아래 결제 시도 응답 하나입니다. 승인 요청·결제 상태 조회와 같은 키로 다시 보낸 결제 시작은 결제 시도의 지금 상태를 200으로 돌려주고, 오류는 '결제 오류 코드' 표의 거부에만 씁니다.

결제 시도 응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "paymentNumber": "PAY-01HXXX...",
    "status": "FAILED",
    "failureReason": "카드 한도 초과"
  }
}
```

- `paymentNumber`: 서버가 발급한 결제 번호. 결제창을 열 때와 승인 요청·결제 상태 조회의 경로에 씁니다.
- `status`: 내부 결제 상태와 아래처럼 대응합니다. 승인을 기다리는 결제와 결과를 모르는 결제는 회원이 할 일이 같아 `PENDING` 하나로 줍니다.

  | 응답 값 | 내부 결제 상태 | 뜻 |
  | --- | --- | --- |
  | `READY` | `READY` (주문을 결제할 수 있을 때) | 결제 대기 |
  | `PENDING` | `IN_PROGRESS` · `UNKNOWN` | 확인 중 |
  | `SUCCEEDED` | `SUCCEEDED` | 완료 |
  | `FAILED` | `FAILED` | 실패 |
  | `REJECTED` | `REJECTED` | 받아들이지 않음 |
  | `EXPIRED` | `EXPIRED` · `READY` (주문이 취소됐거나 결제 기한이 지났을 때) | 중단 |
- `failureReason`: `FAILED`이고 결제사가 알려 준 거절 사유가 있을 때만 줍니다.
- `refundAmount`: `REJECTED`일 때만 줍니다. 결제사가 승인했지만 받아들이지 않아 돌려줄 금액입니다.
- `amount`: 결제 시작 응답에만 줍니다. 그 결제 시도에 저장된 금액이며, 결제창을 이 금액으로 엽니다.
- 값이 없는 필드는 내보내지 않습니다.

`PENDING`은 서버가 결제사에 결제 키로 다시 확인해 결과를 정할 때까지 이어집니다. 승인 요청 시각부터 1시간이 넘도록 `PENDING`이면 운영자에게 알립니다. 시간이 지났다는 이유만으로 다른 값이 되지는 않습니다.

### `POST /payments`

설명:
- 결제를 시작합니다. 결제 시도를 하나 만들고 결제 번호와 금액을 돌려줍니다. 이 시도가 그 주문의 활성 결제 자리를 잡아 이중결제를 막습니다.
- 요청한 회원의 주문만 결제할 수 있습니다. 남의 주문 번호를 실으면 주문을 찾을 수 없음으로 거부하며, 그 주문이 있는지조차 드러내지 않습니다.
- 그 주문에 결제 대기인 앞 시도가 있으면 그 시도를 중단으로 끝내고 새 시도가 자리를 이어받습니다. 확인 중인 시도가 있으면 결과가 정해질 때까지 새 결제를 막습니다.
- 같은 주문이나 같은 키로 결제 시작이 동시에 오면 하나만 시도를 만들고, 나머지는 그 결과를 보고 처음부터 다시 판정해 답을 받습니다.

요청:
- Header
  - `Idempotency-Key`: 필수, 1~64자
- Body

```json
{
  "orderId": 1,
  "provider": "TOSSPAYMENTS"
}
```

- `orderId`: 주문 ID, 양의 정수, 필수
- `provider`: 필수. `TOSSPAYMENTS`만 받습니다.

클라이언트는 결제 시작 요청마다 고유값을 만들고, **재시도할 때는 같은 값을 다시 보냅니다** — 그래야 결제 시도가 하나만 생깁니다. 같은 값이 겹치면 안 되는 범위는 그 회원의 결제들입니다. **값을 화면·세션 단위로 붙들어 두면 안 됩니다** — 다른 주문의 결제를 시작할 때 그 값이 다시 나가면 서버가 거부합니다.

같은 `Idempotency-Key`로 다시 요청하면 새 시도를 만들지 않고, 주문 상태와 상관없이 그 키로 만든 시도의 지금 상태를 돌려줍니다.

응답 (200): 결제 시도 응답에 `amount`를 더한 것

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "paymentNumber": "PAY-01HXXX...",
    "status": "READY",
    "amount": 20000
  }
}
```

실패 응답:
- `400 INVALID_REQUEST`: `Idempotency-Key` 헤더 누락·빈 값 또는 64자 초과, `orderId`·`provider` 누락
- `400 PAYMENT_PG_NOT_SUPPORTED`: `provider`가 `TOSSPAYMENTS`가 아님
- `404 ORDER_NOT_FOUND`: 주문이 없거나 다른 회원의 주문
- `409 PAYMENT_IDEMPOTENCY_KEY_CONFLICT`: 같은 `Idempotency-Key`에 다른 주문이 실려 옴
- `409 ORDER_ALREADY_PAID`: 이미 결제된 주문
- `409 PAYMENT_RESULT_PENDING`: 그 주문에 확인 중인 시도가 있음
- `409 ORDER_NOT_PAYABLE`: 주문이 취소됐거나 결제 기한이 지남

### `POST /payments/{paymentNumber}/approve`

설명:
- 결제창 인증이 성공한 뒤 승인을 요청합니다. 서버가 결제사에 승인을 보내고, 그 답을 반영한 결제 시도의 지금 상태를 200으로 돌려줍니다.
- 결제창 금액이 주문 금액과 다르면 결제사를 부르지 않고 `FAILED`로 끝냅니다.
- 결제사가 승인했지만 받아들일 수 없는 승인(금액이 다르거나 주문이 이미 결제됐거나 취소된 경우 등)이면 `REJECTED`로 끝내고 돌려줄 금액을 줍니다.
- 결제사 답을 받지 못했거나 판단할 수 없으면 `PENDING`을 돌려줍니다. 서버가 결제 키로 다시 확인해 결과를 정하므로, 클라이언트는 승인 요청을 다시 보내지 않고 결제 상태 조회로 결과를 봅니다.
- 이미 승인 요청을 보낸 시도(확인 중·완료·실패·받아들이지 않음)로 다시 오면 결제사를 부르지 않고 지금 상태를 돌려줍니다.
- 결제사 실패가 이어져 서킷이 열려 있으면 결제사를 부르지 않고 `PAYMENT_PG_UNAVAILABLE`로 답합니다. 시도는 바뀌지 않아 같은 승인 요청을 다시 보낼 수 있습니다.

요청:
- Path
  - `paymentNumber`: 결제 번호
- Body

```json
{
  "paymentKey": "tgen_20261203...",
  "amount": 20000
}
```

- `paymentKey`: 결제창 인증 뒤 결제사가 준 결제 키. 필수, 1~200자
- `amount`: 결제창 금액. 필수, 양의 정수

응답 (200): 결제 시도 응답

실패 응답:
- `400 INVALID_REQUEST`: `paymentKey`·`amount` 누락이나 제약 위반
- `404 PAYMENT_NOT_FOUND`: 결제 번호가 없거나 다른 회원의 것. 6~64자 `[A-Za-z0-9_=-]` 형식이 아닌 번호도 같습니다.
- `409 ORDER_NOT_PAYABLE`: 결제 대기·중단인 시도인데 주문이 취소됐거나 결제 기한이 지남
- `409 PAYMENT_ATTEMPT_CLOSED`: 결제할 수 있는 주문의 중단된 시도로 승인이 옴. 결제를 다시 시작해야 합니다.
- `503 PAYMENT_PG_UNAVAILABLE`: 결제사 장애로 결제사에 승인을 보내지 않음
- `500 INTERNAL_ERROR`: 서버가 처리하지 못함. 승인 요청은 다시 보내지 않고 결제 상태 조회로 결과를 봅니다.

### `GET /payments/{paymentNumber}`

설명:
- 결제 시도의 지금 상태를 돌려줍니다. 결제사를 부르지 않습니다.

요청:
- Path
  - `paymentNumber`: 결제 번호

응답 (200): 결제 시도 응답

실패 응답:
- `404 PAYMENT_NOT_FOUND`: 결제 번호가 없거나 다른 회원의 것. 형식이 다른 번호도 같습니다.

### 결제 오류 코드

결제 API는 아래 코드와 공통 코드(`UNAUTHORIZED`, `INVALID_REQUEST`, `INTERNAL_ERROR`)만 냅니다.

| 코드 | HTTP | 의미 |
|---|---|---|
| `PAYMENT_PG_NOT_SUPPORTED` | 400 | 결제 시작의 결제 방식이 `TOSSPAYMENTS`가 아님 |
| `ORDER_NOT_FOUND` | 404 | 결제 시작의 주문이 없거나 다른 회원의 것 |
| `PAYMENT_NOT_FOUND` | 404 | 승인 요청·결제 상태 조회의 결제 번호가 없거나 다른 회원의 것 |
| `PAYMENT_IDEMPOTENCY_KEY_CONFLICT` | 409 | 결제 시도에 묶인 `Idempotency-Key`에 다른 주문이 실려 옴 |
| `ORDER_ALREADY_PAID` | 409 | 결제가 완료된 주문에 새 결제 시작이 옴 |
| `PAYMENT_RESULT_PENDING` | 409 | 확인 중인 시도가 있는 주문에 새 결제 시작이 옴 |
| `ORDER_NOT_PAYABLE` | 409 | 결제할 수 없는 주문에 새 결제 시작이 왔거나, 그 주문의 결제 대기·중단인 시도에 승인 요청이 옴. 다시 주문해야 합니다 |
| `PAYMENT_ATTEMPT_CLOSED` | 409 | 결제할 수 있는 주문의 중단된 시도에 승인 요청이 옴. 결제를 다시 시작해야 합니다 |
| `PAYMENT_PG_UNAVAILABLE` | 503 | 결제사 장애로 결제사에 승인을 보내지 않음. 시도는 바뀌지 않았습니다 |

## 관리자 환불

열린 때부터 1시간 안에 완료되지 않았거나 결제사가 취소를 거절한 환불은 운영자 환불 대상이 됩니다. 서버는 이 환불을 스스로 다시 조회하거나 보내지 않고, 운영자가 운영자 환불을 요청할 때만 결제사에 닿습니다. 두 API 모두 `ROLE_ADMIN` 권한이 필요하고, 구매자의 이름·이메일은 내보내지 않습니다.

- `reviewReason`: 운영자 환불 대상인 이유. `NOT_COMPLETED`(결제사의 거절 없이 완료되지 않음. 답이 없었거나, 이 환불의 취소인지 가를 수 없거나, 그 결제에 서버가 보내지 않은 취소가 있어 보내지 않은 경우) / `PG_REJECTED`(결제사가 이 환불의 취소를 거절함)
- `rejectReason`: `reviewReason`이 `PG_REJECTED`이고 결제사가 거절 이유를 알려 줬을 때 그 문구. 그 밖에는 `null`

### `GET /admin/refunds`

설명:
- 운영자 환불 대상을 환불이 열린 순서(`openedAt` 오름차순, 같으면 `refundId` 오름차순)로 20개씩 돌려줍니다.

요청:
- Query
  - `page`: 1 이상의 정수. 없으면 1

응답:

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "totalCount": 1,
    "totalPages": 1,
    "refunds": [
      {
        "refundId": 7,
        "orderId": 1,
        "paymentNumber": "PAY-01HXXX...",
        "refundedAmount": 10000,
        "openedAt": "2026-12-17T10:00:00",
        "reviewReason": "PG_REJECTED",
        "rejectReason": "취소할 수 없는 결제입니다"
      }
    ]
  }
}
```

- `totalPages`: 대상이 없으면 0. 마지막 쪽보다 큰 `page`는 빈 `refunds`를 돌려줍니다.
- `refundedAmount`: 그 환불 하나의 금액

실패 응답:
- `400 INVALID_REQUEST`: `page`가 1 이상의 정수가 아님
- `401 UNAUTHORIZED`, `403 FORBIDDEN`

### `POST /admin/refunds/{refundId}/retry`

설명:
- 운영자 환불 대상 하나를 운영자 환불합니다. 서버는 결제사에 그 결제를 먼저 조회합니다.
  - 이 환불의 결제사 취소가 있으면 보내지 않고 완료로 둡니다.
  - 이 환불의 취소가 없다고 확인되면 취소를 한 번 보냅니다. 조회한 잔액을 결제사의 잔액 확인 값으로 실어, 조회한 뒤 그 결제에 다른 취소가 생겼으면 결제사가 처리하지 않게 합니다.
  - 확인할 수 없거나 그 결제에 서버가 보내지 않은 취소가 있으면 보내지 않습니다.
- 같은 환불에 운영자 환불이 동시에 와도 결제사 취소는 많아야 하나입니다. 다른 운영자 환불이 처리 중이면 그 결과를 기다리지 않고 지금 상태를 돌려줍니다.
- 완료되지 않은 것은 오류가 아니라 200의 `PENDING`입니다. 이번에 정해진 이유와 거절 사유가 함께 나갑니다.
- 이미 완료된 환불이면 결제사를 부르지 않고 `SUCCEEDED`를 돌려줍니다.

요청:
- Path
  - `refundId`: 환불 번호. 1 이상의 정수
- 요청 바디 없음

응답 (200):

```json
{
  "code": "SUCCESS",
  "message": "OK",
  "data": {
    "refundId": 7,
    "refundStatus": "PENDING",
    "reviewReason": "NOT_COMPLETED",
    "rejectReason": null
  }
}
```

- `refundStatus`: `PENDING`(운영자 환불 대상으로 남음) / `SUCCEEDED`(완료)
- `reviewReason`: 완료면 `null`

실패 응답:
- `400 INVALID_REQUEST`: `refundId`가 1 이상의 정수가 아님
- `401 UNAUTHORIZED`, `403 FORBIDDEN`
- `404 REFUND_NOT_FOUND`: 환불이 없음
- `409 REFUND_NOT_RETRYABLE`: 아직 서버가 진행하고 있는 환불(운영자 환불 대상이 아님). 결제사 취소를 보내지 않습니다
