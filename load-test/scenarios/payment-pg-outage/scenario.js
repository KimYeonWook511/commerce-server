// 결제사가 3분 동안 승인에 답하지 않을 때 결제와 무관한 API가 어떻게 응답하는지 잰다.
// 결제 흐름은 payment-baseline과 같고, 가짜 결제사(load-test/fake-pg/)의 승인 장애를 측정 도중에 켜고 끈다.
// 구간·속도·장애 스위치는 lib/pg-outage.js에 있다.
import { SUMMARY_TREND_STATS } from '../../lib/common.js';
import { setupCartPayment } from '../../lib/payment.js';
import { outageBrowse, outageFlow, outageScenarios, switchFault } from '../../lib/pg-outage.js';

export const options = {
  setupTimeout: '10m',
  summaryTrendStats: SUMMARY_TREND_STATS,
  scenarios: outageScenarios(),
  // 응답 시간은 판정하지 않고 기록한다.
  thresholds: {
    unexpected_responses: ['rate<0.01'],
    payment_approved: ['count>0'],
  },
};

export function setup() {
  return setupCartPayment();
}

export function flow(data) {
  outageFlow(data);
}

export function browse() {
  outageBrowse();
}

export function faultSwitch() {
  switchFault(['APPROVE'], '승인');
}
