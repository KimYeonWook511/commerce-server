// 결제사가 3분 동안 승인에 답하지 않을 때 결제와 무관한 API가 어떻게 응답하는지 잰다.
// 결제 흐름은 payment-baseline과 같고, 가짜 결제사(load-test/fake-pg/)의 승인 장애를 측정 도중에 켜고 끈다.
import http from 'k6/http';
import { sleep } from 'k6';
import exec from 'k6/execution';

import { arrival, getProducts, responseCode, SUMMARY_TREND_STATS } from '../../lib/common.js';
import { CART_PAYMENT_STEPS, cartPaymentFlow, newStepTrends, setupCartPayment } from '../../lib/payment.js';

const FAKE_PG = `http://127.0.0.1:${__ENV.FAKE_PG_PORT || '18090'}`;

// 측정 시작부터의 시각(ms). 앞 30초는 워밍업이라 기록하지 않는다.
const PREFAULT_START = 30_000;
const FAULT_START = 90_000;
const FAULT_EARLY_END = 120_000;
const FAULT_END = 270_000;
const RECOVERY_END = 390_000;

const STAGES = ['prefault', 'fault_early', 'fault_late', 'recovery'];
const trends = newStepTrends([...CART_PAYMENT_STEPS, 'browse'], STAGES);

// 장애 동안 승인이 받는 응답. 결제사를 부르지 않고 거절한 503과, 읽기 제한 시간에 끊겨 결과를 모르는 409다.
const EXPECTED_APPROVE_FAILURES = { 503: 'PAYMENT-503-1', 409: 'PAYMENT-409-13' };

export const options = {
  setupTimeout: '10m',
  summaryTrendStats: SUMMARY_TREND_STATS,
  scenarios: {
    flow: arrival('flow', 20, '0s', '6m30s', 3000),
    browse: arrival('browse', 200, '0s', '6m30s', 2000),
    fault_switch: {
      executor: 'per-vu-iterations',
      exec: 'faultSwitch',
      vus: 1,
      iterations: 1,
      startTime: '1m30s',
      maxDuration: '3m30s',
    },
  },
  // 응답 시간은 판정하지 않고 기록한다.
  thresholds: {
    unexpected_responses: ['rate<0.01'],
    payment_approved: ['count>0'],
  },
};

// 요청을 보낸 시각이 속한 구간. 흐름·조회 scenario는 측정 시작과 함께 시작하므로 그 시작 시각을 기준으로 쓴다.
function stageAt(sentAt) {
  const t = sentAt - exec.scenario.startTime;
  if (t < PREFAULT_START || t >= RECOVERY_END) return null;
  if (t < FAULT_START) return 'prefault';
  if (t < FAULT_EARLY_END) return 'fault_early';
  if (t < FAULT_END) return 'fault_late';
  return 'recovery';
}

function expectedApproveFailure(res) {
  return EXPECTED_APPROVE_FAILURES[res.status] === responseCode(res);
}

export function setup() {
  return setupCartPayment();
}

export function flow(data) {
  cartPaymentFlow(trends, data, stageAt, expectedApproveFailure);
}

export function browse() {
  const res = getProducts();
  const stage = stageAt(Date.now() - res.timings.duration);
  if (res.status === 200 && stage) {
    trends[`browse_${stage}`].add(res.timings.duration);
  }
}

// 장애가 들어가지 않은 회차가 결과를 거짓으로 채우지 않게, 켜기·끄기가 실패하면 측정을 실패로 끝낸다.
function setFault(values, action) {
  const body = JSON.stringify(Object.assign({ endpoint: 'APPROVE' }, values));
  const res = http.post(`${FAKE_PG}/__fault`, body, {
    headers: { 'Content-Type': 'application/json' },
    tags: { name: '/__fault' },
  });
  if (res.status !== 200) {
    exec.test.abort(`가짜 결제사 승인 장애 ${action}에 실패했다 status=${res.status}`);
  }
  console.info(`가짜 결제사 승인 장애 ${action}`);
}

// 승인을 모두 처리한 뒤 70초 붙잡는다. 우리 서버의 읽기 제한 시간 10초보다 길어 모든 승인이 응답 없음으로 끝난다.
export function faultSwitch() {
  setFault({ hang_rate: 1, hang_ms: 70000 }, '켜기');
  sleep(Math.max(0, exec.scenario.startTime + (FAULT_END - FAULT_START) - Date.now()) / 1000);
  setFault({ hang_rate: 0 }, '끄기');
}
