// 결제사가 정상으로 답할 때, 결제까지 마치는 주문 흐름이 트래픽 가정(load-test/README.md "트래픽 가정")의
// 속도에서 어떻게 응답하는지 잰다. 결제사는 load-test/fake-pg/의 가짜 결제사다.
import http from 'k6/http';
import { fail } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';

import { arrival, BASE_URL, listProducts, SUMMARY_TREND_STATS } from '../../lib/common.js';
import { call, newStepTrends, pay, PAYMENT_STEPS, record } from '../../lib/payment.js';

// 같은 회원이 동시에 흐름을 돌지 않을 만큼 넉넉히 둔다. 초당 200흐름이면 한 회원이 15초에 한 번 돈다.
const MEMBER_COUNT = 3000;
// 결제를 마친 주문 중 이 비율만큼 취소해 환불을 일으킨다.
const CANCEL_EVERY = 10;

const trends = newStepTrends(['cart_add', 'order_create', ...PAYMENT_STEPS, 'order_cancel', 'flow']);
const refundAmount = new Counter('refund_amount');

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

// 장바구니 담기 → 주문 → 결제(lib/payment.js) → (일부) 취소
function flow(data, stage) {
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

  if (!pay(trends, member, orderId, key, stage)) return;

  if (i % CANCEL_EVERY === 0) {
    res = call('POST', `/orders/${orderId}/cancel`, null, member, `c-${key}`, '/orders/{orderId}/cancel');
    if (!record(trends, 'order_cancel', stage, res, 200)) return;
    refundAmount.add(res.json('data.refundedAmount'));
  }

  if (stage) {
    trends[`flow_${stage}`].add(Date.now() - started);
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
