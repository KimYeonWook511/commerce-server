// 인기 상품 하나에 주문이 몰릴 때 주문과 상품 조회가 어떻게 되는지 잰다.
// 시드(seed-popular-order.sql)를 넣은 측정용 DB에 띄운 앱을 대상으로 한다. 절차는 README의 "인기 상품 주문 측정".
import http from 'k6/http';
import { fail } from 'k6';
import exec from 'k6/execution';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const ORDER_VUS = 100;
const BROWSE_RATE = 50;

const browseBaselineDuration = new Trend('browse_baseline_duration', true);
const browseContentionDuration = new Trend('browse_contention_duration', true);
const orderSuccessDuration = new Trend('order_success_duration', true);
const orderSoldOutDuration = new Trend('order_sold_out_duration', true);
const orderSuccess = new Counter('order_success');
const orderSoldOut = new Counter('order_sold_out');
const orderUnexpected = new Counter('order_unexpected');
const browseUnexpected = new Counter('browse_unexpected');
const unexpectedResponses = new Rate('unexpected_responses');

// 품절 거절(409)은 이 측정에서 정상 응답이다.
http.setResponseCallback(http.expectedStatuses(200, 201, 409));

const browse = (fn, startTime, duration) => ({
  executor: 'constant-arrival-rate',
  exec: fn,
  rate: BROWSE_RATE,
  timeUnit: '1s',
  duration,
  startTime,
  preAllocatedVUs: 50,
  maxVUs: 300,
});

export const options = {
  setupTimeout: '2m',
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  scenarios: {
    // 워밍업: JVM과 DB 버퍼를 데운다. 이 구간 수치는 보지 않는다.
    warmup_browse: browse('browseWarmup', '0s', '30s'),
    warmup_order: {
      executor: 'constant-arrival-rate',
      exec: 'orderWarmup',
      rate: 5,
      timeUnit: '1s',
      duration: '30s',
      startTime: '0s',
      preAllocatedVUs: 5,
      maxVUs: 20,
    },
    // 대조: 주문 없이 조회만 보낸다.
    browse_baseline: browse('browseBaseline', '30s', '1m'),
    // 경합: 조회를 같은 속도로 유지하면서 회원들이 인기 상품을 쉬지 않고 주문한다.
    // 주문에 sleep을 두지 않는다. 재고 행 하나에 최대 압력이 걸릴 때를 재는 것이 목적이다.
    browse_contention: browse('browseContention', '1m30s', '2m'),
    order_contention: {
      executor: 'constant-vus',
      exec: 'orderPopular',
      vus: ORDER_VUS,
      duration: '2m',
      startTime: '1m30s',
    },
  },
  // 응답 시간은 판정하지 않는다. 기능이 바뀌어도 지켜져야 하는 것과 측정이 성립했는지만 본다.
  thresholds: {
    unexpected_responses: ['rate<0.01'],
    order_success: ['count>0'],
    order_sold_out: ['count>0'],
  },
};

export function setup() {
  const products = http.get(`${BASE_URL}/products`).json('data') || [];
  const popular = products.find((p) => p.name === '인기 상품');
  const warmup = products.find((p) => p.name === '워밍업 상품');
  if (!popular || !warmup) {
    fail('시드가 없다. 측정용 DB에 seed-popular-order.sql을 넣었는지 확인한다');
  }

  const tokens = [];
  for (let i = 1; i <= ORDER_VUS; i++) {
    const res = http.post(
      `${BASE_URL}/auth/signup`,
      JSON.stringify({ email: `loadtest${i}@example.com`, password: 'password123', username: `lt${i}` }),
      { headers: { 'Content-Type': 'application/json' } },
    );
    if (res.status !== 201) {
      fail(`회원 가입 실패 status=${res.status}. 측정용 DB를 초기화하지 않고 다시 돌렸는지 확인한다`);
    }
    tokens.push(res.json('data.accessToken'));
  }

  return { popularProductId: popular.productId, warmupProductId: warmup.productId, tokens };
}

function getProducts() {
  const res = http.get(`${BASE_URL}/products`);
  const unexpected = res.status !== 200;
  unexpectedResponses.add(unexpected);
  if (unexpected) {
    browseUnexpected.add(1);
    logUnexpected(res);
  }
  return res;
}

export function browseWarmup() {
  getProducts();
}

export function browseBaseline() {
  browseBaselineDuration.add(getProducts().timings.duration);
}

export function browseContention() {
  browseContentionDuration.add(getProducts().timings.duration);
}

function postOrder(data, productId) {
  const token = data.tokens[exec.vu.idInTest % data.tokens.length];
  return http.post(
    `${BASE_URL}/orders`,
    JSON.stringify({ items: [{ productId, quantity: 1 }] }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
        'Idempotency-Key': `${exec.scenario.name}-${exec.scenario.iterationInTest}`,
      },
    },
  );
}

export function orderWarmup(data) {
  const res = postOrder(data, data.warmupProductId);
  const unexpected = res.status !== 201;
  unexpectedResponses.add(unexpected);
  if (unexpected) {
    orderUnexpected.add(1);
    logUnexpected(res);
  }
}

export function orderPopular(data) {
  const res = postOrder(data, data.popularProductId);
  if (res.status === 201) {
    orderSuccess.add(1);
    orderSuccessDuration.add(res.timings.duration);
    unexpectedResponses.add(false);
  } else if (res.status === 409 && responseCode(res) === 'STOCK-409') {
    orderSoldOut.add(1);
    orderSoldOutDuration.add(res.timings.duration);
    unexpectedResponses.add(false);
  } else {
    orderUnexpected.add(1);
    unexpectedResponses.add(true);
    logUnexpected(res);
  }
}

function responseCode(res) {
  try {
    return res.json('code');
  } catch (e) {
    return null;
  }
}

// 비정상 응답이 몰리면 로그가 넘치므로 VU당 처음 몇 건만 남긴다.
let loggedUnexpected = 0;
function logUnexpected(res) {
  if (loggedUnexpected < 3) {
    loggedUnexpected++;
    console.warn(`unexpected scenario=${exec.scenario.name} status=${res.status} code=${responseCode(res)}`);
  }
}
