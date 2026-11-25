// 트래픽 가정(load-test/README.md "트래픽 가정")의 주문·조회 속도에서, 인기 상품 하나에 주문이 몰릴 때
// 주문과 상품 조회가 어떻게 응답하는지 잰다.
import http from 'k6/http';
import { fail } from 'k6';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

import {
  arrival,
  BASE_URL,
  listProducts,
  logUnexpected,
  responseCode,
  SUMMARY_TREND_STATS,
  unexpectedResponses,
} from '../../lib/common.js';

export { browseWarmup, browseBase, browseDouble } from '../../lib/common.js';

// 재고 잠금 경합은 상품 행에서 생기므로 회원 수는 결과에 영향이 없다. 회원들이 돌아가며 주문한다.
const MEMBER_COUNT = 1000;
// SOLD_OUT=1이면 시드가 재고를 적게 넣어 측정 중에 품절이 난다. 이때는 재고 부족 409가 정상 응답이다.
const SOLD_OUT = __ENV.SOLD_OUT === '1';
const OUT_OF_STOCK_CODE = 'STOCK-409';

const orderBaseDuration = new Trend('order_base_duration', true);
const orderDoubleDuration = new Trend('order_double_duration', true);
const soldOutBaseDuration = new Trend('sold_out_base_duration', true);
const soldOutDoubleDuration = new Trend('sold_out_double_duration', true);
const orderSuccess = new Counter('order_success');
const orderSoldOut = new Counter('order_sold_out');
const orderUnexpected = new Counter('order_unexpected');

http.setResponseCallback(SOLD_OUT ? http.expectedStatuses(200, 201, 409) : http.expectedStatuses(200, 201));

export const options = {
  setupTimeout: '5m',
  summaryTrendStats: SUMMARY_TREND_STATS,
  scenarios: {
    // 워밍업: JVM과 DB 버퍼, 주문 경로를 데운다. 이 구간 수치는 보지 않는다.
    warmup_browse: arrival('browseWarmup', 50, '0s', '30s', 200),
    warmup_order: arrival('orderWarmup', 5, '0s', '30s', 50),
    base_browse: arrival('browseBase', 1000, '30s', '1m', 2000),
    base_order: arrival('orderBase', 300, '30s', '1m', 3000),
    double_browse: arrival('browseDouble', 2000, '1m30s', '1m', 2000),
    double_order: arrival('orderDouble', 600, '1m30s', '1m', 3000),
  },
  // 응답 시간은 판정하지 않고 기록한다.
  thresholds: {
    unexpected_responses: ['rate<0.01'],
    order_success: ['count>0'],
  },
};

export function setup() {
  const products = listProducts();
  const popular = products.find((p) => p.name === '인기 상품');
  const warmup = products.find((p) => p.name === '워밍업 상품');
  if (!popular || !warmup) {
    fail('시드가 없다. 측정용 DB에 load-test/seed/products.sql과 이 시나리오의 seed.sql을 넣었는지 확인한다');
  }

  const tokens = [];
  const batchSize = 50;
  for (let start = 1; start <= MEMBER_COUNT; start += batchSize) {
    const requests = [];
    for (let i = start; i < start + batchSize && i <= MEMBER_COUNT; i++) {
      requests.push([
        'POST',
        `${BASE_URL}/auth/signup`,
        JSON.stringify({ email: `loadtest${i}@example.com`, password: 'password123', username: `lt${i}` }),
        { headers: { 'Content-Type': 'application/json' } },
      ]);
    }
    for (const res of http.batch(requests)) {
      if (res.status !== 201) {
        fail(`회원 가입 실패 status=${res.status}. 측정용 DB를 초기화하지 않고 다시 돌렸는지 확인한다`);
      }
      tokens.push(res.json('data.accessToken'));
    }
  }

  return { popularProductId: popular.productId, warmupProductId: warmup.productId, tokens };
}

function postOrder(data, productId) {
  const iteration = exec.scenario.iterationInTest;
  const res = http.post(
    `${BASE_URL}/orders`,
    JSON.stringify({ items: [{ productId, quantity: 1 }] }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${data.tokens[iteration % data.tokens.length]}`,
        'Idempotency-Key': `${exec.scenario.name}-${iteration}`,
      },
    },
  );
  const bad = res.status !== 201 && !isSoldOut(res);
  unexpectedResponses.add(bad);
  if (bad) {
    orderUnexpected.add(1);
    logUnexpected(res);
  }
  return res;
}

function isSoldOut(res) {
  return SOLD_OUT && res.status === 409 && responseCode(res) === OUT_OF_STOCK_CODE;
}

function recordOrder(res, successDuration, soldOutDuration) {
  if (res.status === 201) {
    orderSuccess.add(1);
    successDuration.add(res.timings.duration);
  } else if (isSoldOut(res)) {
    orderSoldOut.add(1);
    soldOutDuration.add(res.timings.duration);
  }
}

export function orderWarmup(data) {
  postOrder(data, data.warmupProductId);
}

export function orderBase(data) {
  recordOrder(postOrder(data, data.popularProductId), orderBaseDuration, soldOutBaseDuration);
}

export function orderDouble(data) {
  recordOrder(postOrder(data, data.popularProductId), orderDoubleDuration, soldOutDoubleDuration);
}
