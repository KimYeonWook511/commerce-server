// 트래픽 가정(load-test/README.md "트래픽 가정")의 주문·조회 속도에서, 인기 상품 하나에 주문이 몰릴 때
// 주문과 상품 조회가 어떻게 응답하는지 잰다.
import { arrival, SUMMARY_TREND_STATS } from '../../lib/common.js';
import { memberOf, postOrder, setupPopular } from '../../lib/popular-order.js';

export { browseWarmup, browseBase, browseDouble } from '../../lib/common.js';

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
  return setupPopular();
}

export function orderWarmup(data) {
  postOrder(memberOf(data), data.warmupProductId, null, data.warmupPrice);
}

export function orderBase(data) {
  postOrder(memberOf(data), data.popularProductId, 'base', data.popularPrice);
}

export function orderDouble(data) {
  postOrder(memberOf(data), data.popularProductId, 'double', data.popularPrice);
}
