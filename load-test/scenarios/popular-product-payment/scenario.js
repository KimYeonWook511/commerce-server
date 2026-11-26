// 인기 상품이 열리자마자 주문이 몰릴 때, 주문에 성공한 회원이 곧바로 결제까지 가면 주문·결제·상품 조회가
// 어떻게 응답하는지 잰다. 주문만 보는 popular-product-order와 같은 속도·재고로 보내 결과를 비교한다.
import exec from 'k6/execution';

import { arrival, SUMMARY_TREND_STATS } from '../../lib/common.js';
import { newStepTrends, pay, PAYMENT_STEPS } from '../../lib/payment.js';
import { isCreated, memberOf, postOrder, setupPopular } from '../../lib/popular-order.js';

export { browseWarmup, browseBase, browseDouble } from '../../lib/common.js';

// paid_flow: 주문을 보낸 때부터 결제 뒤 주문 조회까지. 주문에 성공한 흐름만 센다.
const trends = newStepTrends([...PAYMENT_STEPS, 'paid_flow']);

export const options = {
  setupTimeout: '5m',
  summaryTrendStats: SUMMARY_TREND_STATS,
  scenarios: {
    // 워밍업: JVM과 DB 버퍼, 주문·결제 경로를 데운다. 이 구간 수치는 보지 않는다.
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
    payment_approved: ['count>0'],
  },
};

export function setup() {
  return setupPopular();
}

function orderAndPay(data, productId, stage) {
  const member = memberOf(data);
  const started = Date.now();
  const res = postOrder(member, productId, stage);
  if (!isCreated(res)) return;
  const key = `${exec.scenario.name}-${exec.scenario.iterationInTest}`;
  if (pay(trends, member, res.json('data.orderId'), key, stage) && stage) {
    trends[`paid_flow_${stage}`].add(Date.now() - started);
  }
}

export function orderWarmup(data) {
  orderAndPay(data, data.warmupProductId, null);
}

export function orderBase(data) {
  orderAndPay(data, data.popularProductId, 'base');
}

export function orderDouble(data) {
  orderAndPay(data, data.popularProductId, 'double');
}
