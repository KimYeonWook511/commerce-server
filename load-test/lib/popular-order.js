// 인기 상품 주문 흐름. 인기 상품 하나에 주문이 몰리는 시나리오들이 함께 쓴다.
import http from 'k6/http';
import { fail } from 'k6';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

import { BASE_URL, listProducts, logUnexpected, responseCode, unexpectedResponses } from './common.js';

// 재고 잠금 경합은 상품 행에서 생기므로 회원 수는 결과에 영향이 없다. 회원들이 돌아가며 주문한다.
const MEMBER_COUNT = 1000;
// SOLD_OUT=1이면 시드가 재고를 적게 넣어 측정 중에 품절이 난다. 이때는 재고 부족 409가 정상 응답이다.
export const SOLD_OUT = __ENV.SOLD_OUT === '1';
const OUT_OF_STOCK_CODE = 'ORDER_OUT_OF_STOCK';

const orderDurations = {
  base: new Trend('order_base_duration', true),
  double: new Trend('order_double_duration', true),
};
const soldOutDurations = {
  base: new Trend('sold_out_base_duration', true),
  double: new Trend('sold_out_double_duration', true),
};
const orderSuccess = new Counter('order_success');
const orderSoldOut = new Counter('order_sold_out');
const orderUnexpected = new Counter('order_unexpected');

http.setResponseCallback(SOLD_OUT ? http.expectedStatuses(200, 201, 409) : http.expectedStatuses(200, 201));

// 인기 상품과 워밍업 상품을 찾고 회원을 가입시킨다.
export function setupPopular() {
  const products = listProducts();
  const popular = products.find((p) => p.name === '인기 상품');
  const warmup = products.find((p) => p.name === '워밍업 상품');
  if (!popular || !warmup) {
    fail('시드가 없다. 측정용 DB에 load-test/seed/products.sql과 이 시나리오의 seed.sql을 넣었는지 확인한다');
  }

  const members = [];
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
      members.push({ id: res.json('data.member.memberId'), token: res.json('data.accessToken') });
    }
  }

  return {
    popularProductId: popular.productId,
    popularPrice: popular.price,
    warmupProductId: warmup.productId,
    warmupPrice: warmup.price,
    members,
  };
}

export function memberOf(data) {
  return data.members[exec.scenario.iterationInTest % data.members.length];
}

export function isCreated(res) {
  return res.status === 201;
}

function isSoldOut(res) {
  return SOLD_OUT && res.status === 409 && responseCode(res) === OUT_OF_STOCK_CODE;
}

// 상품 하나를 한 개 바로 주문한다. stage가 있으면 응답 시간을 그 구간 metric에 기록한다.
// price: 상품 목록에서 읽은 가격. 서버가 계산한 합계와 다르면 주문이 거부된다.
export function postOrder(member, productId, stage, price) {
  const iteration = exec.scenario.iterationInTest;
  const res = http.post(
    `${BASE_URL}/orders`,
    JSON.stringify({ items: [{ productId, quantity: 1 }], expectedAmount: price, orderSource: 'DIRECT' }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${member.token}`,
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
  if (stage && res.status === 201) {
    orderSuccess.add(1);
    orderDurations[stage].add(res.timings.duration);
  } else if (stage && isSoldOut(res)) {
    orderSoldOut.add(1);
    soldOutDurations[stage].add(res.timings.duration);
  }
  return res;
}
