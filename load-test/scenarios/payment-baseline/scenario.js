// 결제사가 정상으로 답할 때, 결제까지 마치는 주문 흐름이 트래픽 가정(load-test/README.md "트래픽 가정")의
// 속도에서 어떻게 응답하는지 잰다. 결제사는 load-test/fake-pg/의 가짜 결제사다.
import http from 'k6/http';
import { fail } from 'k6';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

import {
  arrival,
  BASE_URL,
  listProducts,
  logUnexpected,
  SUMMARY_TREND_STATS,
  unexpectedResponses,
} from '../../lib/common.js';

// 같은 회원이 동시에 흐름을 돌지 않을 만큼 넉넉히 둔다. 초당 200흐름이면 한 회원이 15초에 한 번 돈다.
const MEMBER_COUNT = 3000;
// 결제를 마친 주문 중 이 비율만큼 취소해 환불을 일으킨다.
const CANCEL_EVERY = 10;

const STEPS = ['cart_add', 'order_create', 'payment_start', 'payment_approve', 'order_get', 'order_cancel', 'flow'];
const STAGES = ['base', 'double'];
const durations = {};
for (const step of STEPS) {
  for (const stage of STAGES) {
    durations[`${step}_${stage}`] = new Trend(`${step}_${stage}_duration`, true);
  }
}
const paymentApproved = new Counter('payment_approved');
const refundAmount = new Counter('refund_amount');
const flowUnexpected = new Counter('flow_unexpected');

export const options = {
  setupTimeout: '10m',
  summaryTrendStats: SUMMARY_TREND_STATS,
  scenarios: {
    // 워밍업: JVM과 DB 버퍼, 결제 경로를 데운다. 이 구간 수치는 보지 않는다.
    warmup: arrival('flowWarmup', 5, '0s', '30s', 100),
    base: arrival('flowBase', 100, '30s', '1m', 3000),
    double: arrival('flowDouble', 200, '1m30s', '1m', 3000),
  },
  // 응답 시간은 판정하지 않고 기록한다.
  thresholds: {
    unexpected_responses: ['rate<0.01'],
    payment_approved: ['count>0'],
  },
};

export function setup() {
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

// name: 주문 번호가 들어간 주소를 한 이름으로 묶는다. 주소마다 따로 기록하면 시계열이 요청 수만큼 늘어난다.
function call(method, path, body, member, idempotencyKey, name = path) {
  const headers = { 'Content-Type': 'application/json', Authorization: `Bearer ${member.token}` };
  if (idempotencyKey) {
    headers['Idempotency-Key'] = idempotencyKey;
  }
  const payload = body === null ? null : JSON.stringify(body);
  return http.request(method, `${BASE_URL}${path}`, payload, { headers, tags: { name } });
}

// 단계 하나의 응답을 판정하고 기록한다. 정상이 아니면 흐름을 멈추도록 false를 돌려준다.
function record(step, stage, res, expectedStatus) {
  const bad = res.status !== expectedStatus;
  unexpectedResponses.add(bad);
  if (bad) {
    flowUnexpected.add(1, { step });
    logUnexpected(res);
    return false;
  }
  if (stage) {
    durations[`${step}_${stage}`].add(res.timings.duration);
  }
  return true;
}

// 장바구니 담기 → 주문 → 결제 시작 → 결제창 인증(가짜) → 승인 → 주문 조회 → (일부) 취소
function flow(data, stage) {
  const i = exec.scenario.iterationInTest;
  const key = `${exec.scenario.name}-${i}`;
  const member = data.members[i % data.members.length];
  const productId = data.products[i % data.products.length];
  const started = Date.now();

  let res = call('POST', '/cart/items', { productId, quantity: 1 }, member);
  if (!record('cart_add', stage, res, 201)) return;

  res = call('POST', '/orders', { items: [{ productId, quantity: 1 }] }, member, `o-${key}`);
  if (!record('order_create', stage, res, 201)) return;
  const orderId = res.json('data.orderId');

  res = call('POST', '/payments', { orderId, provider: 'NAVERPAY' }, member, `p-${key}`);
  if (!record('payment_start', stage, res, 200)) return;
  const merchantPayKey = res.json('data.merchantPayKey');
  const amount = res.json('data.totalPayAmount');

  // 결제창 인증을 건너뛴다. 가짜 결제사는 결제 번호에 담긴 결제 키·금액·회원으로 승인에 답한다.
  const paymentId = `FAKE.${merchantPayKey}.${amount}.${member.id}`;
  res = call('POST', '/payments/naverpay/approve', { merchantPayKey, paymentId }, member);
  if (!record('payment_approve', stage, res, 200)) return;
  paymentApproved.add(1);

  res = call('GET', `/orders/${orderId}`, null, member, null, '/orders/{orderId}');
  if (!record('order_get', stage, res, 200)) return;

  if (i % CANCEL_EVERY === 0) {
    res = call('POST', `/orders/${orderId}/cancel`, null, member, `c-${key}`, '/orders/{orderId}/cancel');
    if (!record('order_cancel', stage, res, 200)) return;
    refundAmount.add(res.json('data.refundedAmount'));
  }

  if (stage) {
    durations[`flow_${stage}`].add(Date.now() - started);
  }
}

export function flowWarmup(data) {
  flow(data, null);
}

export function flowBase(data) {
  flow(data, 'base');
}

export function flowDouble(data) {
  flow(data, 'double');
}
