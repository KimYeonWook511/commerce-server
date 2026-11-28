// 결제사가 정상으로 답할 때, 결제까지 마치는 주문 흐름이 트래픽 가정(load-test/README.md "트래픽 가정")의
// 속도에서 어떻게 응답하는지 잰다. 결제사는 load-test/fake-pg/의 가짜 결제사다.
import { arrival, SUMMARY_TREND_STATS } from '../../lib/common.js';
import { CART_PAYMENT_STEPS, cartPaymentFlow, newStepTrends, setupCartPayment } from '../../lib/payment.js';

const trends = newStepTrends(CART_PAYMENT_STEPS);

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
  return setupCartPayment();
}

export function flowWarmup(data) {
  cartPaymentFlow(trends, data, null);
}

export function flowBase(data) {
  cartPaymentFlow(trends, data, 'base');
}

export function flowDouble(data) {
  cartPaymentFlow(trends, data, 'double');
}
