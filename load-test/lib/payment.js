// 주문 뒤 결제를 마치는 흐름. 결제사는 load-test/fake-pg/의 가짜 결제사다. 결제를 쓰는 시나리오들이 함께 쓴다.
import http from 'k6/http';
import { fail } from 'k6';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

import { BASE_URL, listProducts, logUnexpected, unexpectedResponses } from './common.js';

const STAGES = ['base', 'double'];
export const PAYMENT_STEPS = ['payment_start', 'payment_approve', 'order_get'];
// 장바구니 담기부터 취소까지 도는 흐름(cartPaymentFlow)의 단계. flow는 흐름 전체다.
export const CART_PAYMENT_STEPS = ['cart_add', 'order_create', ...PAYMENT_STEPS, 'order_cancel', 'flow'];

// 같은 회원이 동시에 흐름을 돌지 않을 만큼 넉넉히 둔다. 초당 200흐름이면 한 회원이 15초에 한 번 돈다.
const MEMBER_COUNT = 3000;
// 결제를 마친 주문 중 이 비율만큼 취소해 환불을 일으킨다.
const CANCEL_EVERY = 10;

const paymentApproved = new Counter('payment_approved');
const refundAmount = new Counter('refund_amount');
const flowUnexpected = new Counter('flow_unexpected');

// 단계마다 구간별 응답 시간 metric을 만든다. k6 metric은 초기화 단계에서만 만들 수 있다.
export function newStepTrends(steps, stages = STAGES) {
  const trends = {};
  for (const step of steps) {
    for (const stage of stages) {
      trends[`${step}_${stage}`] = new Trend(`${step}_${stage}_duration`, true);
    }
  }
  return trends;
}

// stage가 함수면 요청을 보낸 시각(ms)으로 구간을 정한다. 응답이 늦은 요청도 보낸 시각의 구간에 쌓이게 하려는 것이다.
function stageOf(stage, sentAt) {
  return typeof stage === 'function' ? stage(sentAt) : stage;
}

// 회원 요청 하나를 http.batch에 넣는 형태([method, url, body, params])로 만든다.
// name: 주문 번호가 들어간 주소를 한 이름으로 묶는다. 주소마다 따로 기록하면 시계열이 요청 수만큼 늘어난다.
export function request(method, path, body, member, idempotencyKey, name = path) {
  const headers = { 'Content-Type': 'application/json', Authorization: `Bearer ${member.token}` };
  if (idempotencyKey) {
    headers['Idempotency-Key'] = idempotencyKey;
  }
  const payload = body === null ? null : JSON.stringify(body);
  return [method, `${BASE_URL}${path}`, payload, { headers, tags: { name } }];
}

export function call(method, path, body, member, idempotencyKey, name = path) {
  return http.request(...request(method, path, body, member, idempotencyKey, name));
}

// 결제창 인증을 건너뛴다. 가짜 결제사는 결제 번호에 담긴 결제 키·금액·회원으로 승인에 답한다.
export function fakePaymentId(merchantPayKey, amount, member) {
  return `FAKE.${merchantPayKey}.${amount}.${member.id}`;
}

// 단계 하나의 응답을 판정하고 기록한다. 정상이 아니면 흐름을 멈추도록 false를 돌려준다.
// expected: 정상 응답의 상태 코드, 또는 응답을 받아 정상인지 돌려주는 함수.
export function record(trends, step, stage, res, expected) {
  const bad = typeof expected === 'function' ? !expected(res) : res.status !== expected;
  unexpectedResponses.add(bad);
  if (bad) {
    flowUnexpected.add(1, { step });
    logUnexpected(res);
    return false;
  }
  const s = stageOf(stage, Date.now() - res.timings.duration);
  if (s) {
    trends[`${step}_${s}`].add(res.timings.duration);
  }
  return true;
}

// 결제 시작 → 결제창 인증(가짜) → 승인 → 주문 조회. 승인까지 성공하고 끝까지 정상이면 true를 돌려준다.
// expectedFailure: 승인이 200이 아니어도 예상한 응답으로 볼지 판정한다. 예상한 응답이면 주문 조회까지 가고 false를 돌려준다.
export function pay(trends, member, orderId, key, stage, expectedFailure = () => false) {
  let res = call('POST', '/payments', { orderId, provider: 'NAVERPAY' }, member, `p-${key}`);
  if (!record(trends, 'payment_start', stage, res, 200)) return false;
  const merchantPayKey = res.json('data.merchantPayKey');
  const amount = res.json('data.totalPayAmount');

  const paymentId = fakePaymentId(merchantPayKey, amount, member);
  res = call('POST', '/payments/naverpay/approve', { merchantPayKey, paymentId }, member);
  if (!record(trends, 'payment_approve', stage, res, (r) => r.status === 200 || expectedFailure(r))) return false;
  const approved = res.status === 200;
  if (approved) {
    paymentApproved.add(1);
  }

  res = call('GET', `/orders/${orderId}`, null, member, null, '/orders/{orderId}');
  return record(trends, 'order_get', stage, res, 200) && approved;
}

// 장바구니 흐름에 쓸 상품과 회원을 준비한다. 가입은 비밀번호 해시 계산이 무거워 흐름마다 하지 않고 여기서 한다.
export function setupCartPayment() {
  const products = listProducts().map((p) => p.productId);
  if (products.length === 0) {
    fail('상품이 없다. 측정용 DB에 load-test/seed/products.sql과 이 시나리오의 seed.sql을 넣었는지 확인한다');
  }

  const members = [];
  const batchSize = 50;
  for (let start = 1; start <= MEMBER_COUNT; start += batchSize) {
    const requests = [];
    for (let i = start; i < start + batchSize && i <= MEMBER_COUNT; i++) {
      requests.push([
        'POST',
        `${BASE_URL}/auth/signup`,
        JSON.stringify({ email: `payment${i}@example.com`, password: 'password123', username: `pm${i}` }),
        { headers: { 'Content-Type': 'application/json' } },
      ]);
    }
    for (const res of http.batch(requests)) {
      if (res.status !== 201) {
        fail(`회원 가입 실패 status=${res.status}. 측정용 DB를 초기화하지 않고 다시 돌렸는지 확인한다`);
      }
      members.push({ id: res.json('data.member.memberId'), token: res.json('data.accessToken') });
    }
  }
  return { products, members };
}

// 주문 전체를 취소한다. 정상이면 환불 금액을 기록하고 응답을, 아니면 null을 돌려준다. expected는 record와 같다.
export function cancelOrder(trends, step, stage, member, orderId, key, expected = 200) {
  const res = call('POST', `/orders/${orderId}/cancel`, null, member, key, '/orders/{orderId}/cancel');
  if (!record(trends, step, stage, res, expected)) return null;
  refundAmount.add(res.json('data.refundedAmount'));
  return res;
}

// 장바구니 담기 → 주문 → 결제(pay) → (일부) 취소. trends는 CART_PAYMENT_STEPS로 만든다.
export function cartPaymentFlow(trends, data, stage, expectedFailure) {
  const i = exec.scenario.iterationInTest;
  const key = `${exec.scenario.name}-${i}`;
  const member = data.members[i % data.members.length];
  const productId = data.products[i % data.products.length];
  const started = Date.now();

  let res = call('POST', '/cart/items', { productId, quantity: 1 }, member);
  if (!record(trends, 'cart_add', stage, res, 201)) return;

  res = call('POST', '/orders', { items: [{ productId, quantity: 1 }] }, member, `o-${key}`);
  if (!record(trends, 'order_create', stage, res, 201)) return;
  const orderId = res.json('data.orderId');

  if (!pay(trends, member, orderId, key, stage, expectedFailure)) return;

  if (i % CANCEL_EVERY === 0 && !cancelOrder(trends, 'order_cancel', stage, member, orderId, `c-${key}`)) return;

  const s = stageOf(stage, started);
  if (s) {
    trends[`flow_${s}`].add(Date.now() - started);
  }
}
