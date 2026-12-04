# Data Model: member-f03-v5

식별·상태·전이의 정본은 `upstream/domain/member.md`다. 여기는 이 서버에서 그것을 어디에 어떻게 두는지만 적는다.

## 엔티티

### 회원 (`Member`, MySQL `tbl_member`)

저장하는 이메일과 이름은 다듬은 값이다. 다듬기와 형식은 member 도메인의 값 객체 `MemberEmail`·`MemberUsername`에 두고, 이 값 객체는 다듬고 형식을 통과한 값으로만 만들어진다. `Member.createUser`는 문자열이 아니라 이 두 값 객체를 받아, 회원을 만드는 길이 다듬지 않은 값을 저장하지 못하게 한다.

이메일 규칙을 쓰는 곳(가입·로그인의 요청 검증, 로그인 판정, 회원 조회, 회원 만들기)은 모두 `MemberEmail`을 거친다. `MemberEmail`은 다듬기만 하는 함수, 예외 없이 형식·길이를 판정하는 함수, 받은 값을 다듬은 뒤 판정을 통과하면 만드는 팩토리를 내놓고, 회원 조회(`MemberRepository`·`FindMemberService`의 이메일 조회)는 `MemberEmail`을 받는다. 팩토리에 다듬어도 판정을 어기는 값이 오면 호출한 쪽의 잘못이라 `IllegalArgumentException`을 던지고, 그 메시지에 받은 값을 싣지 않는다(`docs/conventions/logging.md` "민감 정보 마스킹"). `MemberUsername`도 같다. 비밀번호 길이 판정도 member 도메인 한 곳에 두고 가입 요청 검증과 로그인 판정이 함께 부른다.

| 값 | 다듬기 | 형식·길이 |
| --- | --- | --- |
| 이메일 | 앞뒤의 U+0020만 떼고 ASCII `A`~`Z`만 소문자로 바꾼다 | 모든 글자가 U+0021~U+007E, `@` 하나, `@` 앞뒤가 비지 않음, `@` 뒤에 `.`. 1~50자 |
| 이름 | 앞뒤의 U+0020만 뗀다 | 1~12자 |
| 비밀번호 | 다듬지 않는다 | 8~20자(공백도 센다). 로그인에서 이 길이가 아니면 bcrypt를 부르지 않는다(`architecture.md` "로그인") |

- 길이는 `String.length()`(UTF-16 코드 단위)다. 그래서 8~20자 비밀번호는 UTF-8로 많아야 60바이트이고, bcrypt가 비교하는 72바이트 안에 늘 다 들어간다.
- `String.trim()`과 `toLowerCase()`는 쓰지 않는다. 앞의 것은 제어 문자까지 떼고, 뒤의 것은 ASCII 밖 글자도 바꾼다.
- 역할: 가입은 늘 `ROLE_USER`다. 응답과 access token의 역할은 그 요청이 회원을 읽은 때의 값이다.

### 로그인 (Redis)

도메인 타입 없이 `LoginStore` port의 메서드 `create`·`rotate`·`end`로만 다룬다. 각 메서드가 하는 일은 아래 "상태 전이" 표가 정본이다. port는 로그인 번호(`sid`)·토큰 번호(`jti`) 같은 값만 받고, Redis 키는 adapter가 만든다.

| 무엇 | 값 |
| --- | --- |
| 키 | `auth:login:{sid}` (Hash) |
| `jti` 필드 | 최신 refresh token의 토큰 번호 |
| `preJti` 필드 | 바로 직전 refresh token의 토큰 번호. 재발급이 없었으면 없다 |
| `rotatedAt` 필드 | `preJti`를 `jti`로 바꾼 재발급을 받아들인 때(epoch 밀리초, 아래 "시각") |
| TTL | 같은 요청에서 발급한 refresh token에 실린 `exp`(초 단위) × 1000에 끝나게 잡는다(`PEXPIREAT`). `create`·`rotate`가 받는 `exp`도 이 값이다. 만들 때와 재발급이 받아들여질 때 다시 잡는다 |

- 로그인 번호와 토큰 번호는 서버가 만드는 무작위 UUID 문자열이다.
- 회원 번호는 값에 두지 않고 서명된 refresh token에서 읽는다.

### refresh token (JWT, refresh 서명 키)

| 클레임 | 값 |
| --- | --- |
| `sub` | 회원 번호 |
| `sid` | 로그인 번호 |
| `jti` | 토큰 번호 |
| `type` | `REFRESH_TOKEN` |
| `exp` | 발급한 때부터 7일 |

- 역할은 싣지 않는다. 재발급이 회원을 다시 읽는다.
- `sid`나 `jti`가 없으면 재발급을 거부한다.
- access token은 지금 그대로다(`sub`·`role`·`type`, `exp` 30분).

## 관계

- 로그인 → 회원: refresh token의 `sub`로만 가리킨다. 회원 하나에 로그인 여럿.

## 상태 전이 (lifecycle)

| from | to | 무엇이 | `LoginStore` | Redis |
| --- | --- | --- | --- | --- |
| (없음) | 유효 | 가입·로그인이 받아들여졌다 | `create` | Lua 한 번으로 `HSET key jti {jti}`와 `PEXPIREAT key exp` |
| 유효 | 유효 | 재발급 | `rotate` → 교체 | Lua 1, Lua 2(아래) |
| 유효 | 유효 | 바로 직전 refresh token으로, 잰 시각으로 바뀐 지 10초 안에 닿은 재발급 | `rotate` → 보류 | Lua 3. 바꾸지 않는다 |
| 끝남 | 끝남 | 로그아웃·끝냄·TTL로 키가 없는 로그인의 재발급 | `rotate` → 보류 | 키가 없어 바꾸지 않는다 |
| 유효 | 끝남 | 바로 직전 refresh token으로, 잰 시각으로 바뀐 지 10초가 지나 닿은 재발급 | `rotate` → 끝냄 | Lua 3. `DEL key` |
| 유효 | 끝남 | 바로 직전보다 앞의 refresh token으로 재발급 | `rotate` → 끝냄 | Lua 4. `DEL key` |
| 유효 | 끝남 | 그 로그인의 refresh token으로 로그아웃 | `end` | `DEL key`. 토큰 번호를 보지 않는다 |
| 유효 | 끝남 | 7일 동안 재발급이 없었다 | — | TTL이 지운다. 같은 시각에 refresh token도 만료된다 |

`rotate`의 결과는 교체·보류·끝냄이다. 보류와 끝냄은 모두 `REFRESH_TOKEN_REJECTED`로 답하고, 보류는 로그인을 바꾸지 않는다. 이 문서들에서 "거부"는 그 응답을 가리킨다.

`rotate(sid, 쿠키의 jti, 새 jti, 닿은 때, exp)`는 adapter가 키와 받아들인 때(아래 "시각")를 더해 Lua를 부른다. Lua는 키가 없으면 보류하고, 있으면 위에서부터 처음 맞는 줄을 따른다.

1. `jti`가 새 jti: 교체(응답은 성공, 키는 그대로). Redis 클라이언트가 답을 못 받은 명령을 다시 보낸 경우다. 새 jti는 요청마다 새로 만드는 값이라 다른 요청이 이 줄로 성공하지 않는다.
2. `jti`가 쿠키의 jti: 교체. `preJti`←쿠키의 jti, `jti`←새 jti, `rotatedAt`←받아들인 때, `PEXPIREAT key exp`.
3. `preJti`가 쿠키의 jti: 닿은 때 − `rotatedAt` < 10,000ms면 보류, 아니면 `DEL key` 하고 끝냄. 끝냄이면 그 차이(지난 시간)를 함께 돌려준다.
4. 그 밖(바로 직전보다 앞의 refresh token): `DEL key` 하고 끝냄. 언제 바뀌었는지 남기지 않으므로 지난 시간은 모른다(빈 값).

**시각**

- 닿은 때는 재발급 요청이 `/auth/reissue`에만 걸린 가장 앞 필터에 닿은 때다. 받아들인 때는 adapter가 Lua를 보내기 직전 시각에 자기 Redis 명령 제한 시간 설정(`spring.data.redis.timeout`, 지금 200ms)을 더한 값이다. 둘 다 `Clock`으로 잰다. 이 문서들에서 "받아들인 때"는 이 잰 값이고, 실제로 Redis가 실행한 순간은 "받아들여진 때"라 쓴다.
- 받아들인 때를 늦게 잡아, 잰 시각의 판정은 끝내야 할 쪽보다 보류 쪽으로 기운다.
- 오차의 폭(`upstream/spec.md` Edge Cases가 서버에 맡긴 것)은 방향마다 이렇다.
  - 보류 쪽: 쿠키의 refresh token을 바꾼 재발급이 Lua를 보낸 때부터 10,000ms 이상 10,200ms 미만에 닿은 재발급은 끝내지 않고 보류한다. 그 Lua를 보낸 때 + 200ms가 `rotatedAt`이다. 200ms는 Redis 명령 제한 시간 설정을 따라간다.
  - 끝냄 쪽: 앱이 잴 수 없어 숫자로 정하지 않는다. 아래 원인이 합쳐 제한 시간(200ms)을 넘을 때만, 실제로 10초 안에 닿은 재발급이 끝난다.
- 그 밖에 잰 시각이 실제와 어긋나 판정이 달라지는 원인으로 알려진 것은 아래다.
  - 보류가 되는 쪽: 서버 벽시계가 뒤로 간 경우.
  - 끝냄이 되는 쪽: 서버가 연결을 받은 뒤 필터에 닿기까지 기다린 시간(예: 처리 스레드를 기다린 시간). 시각을 읽은 뒤 Lua를 보내기 전 앱이 멈춘 시간(예: GC). Spring이 `EVALSHA`가 `NOSCRIPT`로 실패한 뒤 `EVAL`을 다시 보내 걸린 시간(Redis가 다시 켜진 직후). 제한 시간을 넘겨 실패한 교체가 늦게 실행된 경우(이때는 새 쿠키가 전달되지 않아 어차피 다시 로그인한다). 서버 벽시계가 앞으로 뛴 경우.
- 지금 앱 서버는 한 대라 두 시각을 같은 시계로 잰다.

**그 밖의 규칙**

- 바로 직전보다 앞의 refresh token은 바뀐 지 10초 안이어도 끝낸다(Lua 4). 같은 기기의 재발급이 늦게 닿는 사이 재발급이 두 번 받아들여지면 회원 자신의 로그인이 끝날 수 있다. 서버는 웹이 재발급을 겹쳐 보내지 않는다고 기대하지 않고 이 판정대로 처리한다. `upstream/spec.md` Edge Cases가 받아들인다.
- 만료된 refresh token은 Lua에 닿기 전에 거부된다. 쿠키 `Max-Age`가 `exp`보다 늦게 끝나는 사이에 바뀌기 전의 refresh token이 와도 로그인을 끝내지 못한다. `upstream/spec.md` Edge Cases가 받아들인다.
- 7일은 발급한 때부터 세고, `exp`는 초 아래를 버린다. 그래서 refresh token은 받아들여진 때부터 7일보다 조금 일찍 만료되고 7일을 넘겨 쓰이지는 않는다(`spec.md` Clarifications). 일찍 오는 폭은 버린 초 아래(1초 미만)에, 발급부터 받아들여지기까지(대개 Redis 명령 제한 시간 200ms 안이고 위 "시각"의 끝냄 쪽 원인만큼 더)를 더한 만큼이다. 만료는 닿은 때가 아니라 검증하는 때의 `Clock`으로 본다. 쿠키 `Max-Age`가 초 단위라 웹에서는 드러나지 않는다.
- TTL은 `exp`와 같은 시각으로 잡지만 Redis 서버 시계로 재므로 앱 서버 시계와의 차이만큼 어긋날 수 있다. 어느 쪽이 먼저 끝나도 그 refresh token의 재발급은 거부된다.
- 끝남은 키가 없는 것이다. 키는 새 로그인 번호로만 다시 생기므로 끝난 로그인은 유효로 돌아가지 않는다.
- 보류는 키를 바꾸지 않는다. 끝냄은 키를 지워, 그 전후로 받아들여진 다른 재발급이 준 refresh token도 그 뒤 거부된다.
- Redis가 다시 켜지거나 복원되면 생긴 로그인이 없어지거나, 끝난 로그인이 되살아나거나, 이어지던 로그인이 끊길 수 있다. `upstream/spec.md` Edge Cases가 받아들인다.

## 불변식 (invariants)

- 같은 이메일의 회원은 하나: `uk_member_email` 유일 제약. 가입은 먼저 찾고, 남은 동시 충돌은 adapter가 `EMAIL_ALREADY_REGISTERED`로 바꾼다.
- 한 로그인에 재발급을 받을 수 있는 refresh token은 하나: `jti`가 토큰 번호 하나이고 교체·끝냄은 Lua 한 번으로 원자적이다.
- 바로 직전 refresh token으로 잰 시각으로 바뀐 지 10초가 지나 재발급하면 그 로그인이 끝나고, 10초 안에 닿은 재발급은 끝내지 않는다: `preJti`와 `rotatedAt`으로 Lua 3이 판정한다. 바로 직전보다 앞의 refresh token과 잰 시각이 실제와 어긋나는 경우는 위 "그 밖의 규칙"과 "시각".
- 한 로그인의 전이는 다른 로그인을 바꾸지 않는다: 모든 명령이 키 하나만 다룬다.
- 로그아웃·끝냄 뒤 재발급 없음: `DEL` 뒤의 Lua는 키가 없어 보류한다. Lua가 먼저 끝났으면 `DEL`이 그 값을 지운다.
- 운영 Redis는 `maxmemory`가 없어 메모리 축출로 키가 지워지지 않는다.
