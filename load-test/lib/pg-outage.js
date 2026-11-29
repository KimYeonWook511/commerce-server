// 결제사가 측정 도중 3분 동안 답하지 않는 시나리오들이 함께 쓰는 구간·속도·장애 스위치·승인 응답 판정.
// 시나리오끼리 결과를 비교할 수 있도록 한 곳에 둔다.
import http from 'k6/http';
import { sleep } from 'k6';
import exec from 'k6/execution';

import { arrival, getProducts, responseCode } from './common.js';
import { CART_PAYMENT_STEPS, cartPaymentFlow, newStepTrends } from './payment.js';

const FAKE_PG = `http://127.0.0.1:${__ENV.FAKE_PG_PORT || '18090'}`;

// 측정 시작부터의 시각(ms). 앞 30초는 워밍업이라 기록하지 않는다.
export const PREFAULT_START = 30_000;
export const FAULT_START = 90_000;
export const FAULT_EARLY_END = 120_000;
export const FAULT_END = 270_000;
export const RECOVERY_END = 390_000;

export const STAGES = ['prefault', 'fault_early', 'fault_late', 'recovery'];
const trends = newStepTrends([...CART_PAYMENT_STEPS, 'browse'], STAGES);

// 장애 동안 승인이 받는 응답. 결제사를 부르지 않고 거절한 503과, 읽기 제한 시간에 끊겨 결과를 모르는 409다.
const EXPECTED_APPROVE_FAILURES = { 503: 'PAYMENT-503-1', 409: 'PAYMENT-409-13' };

// 흐름 초당 20건과 상품 목록 조회 초당 200건, 장애 스위치. exec 함수 이름은 flow·browse·faultSwitch다.
export function outageScenarios() {
  return {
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
  };
}

// 요청을 보낸 시각이 속한 구간. scenarioOffset은 부르는 scenario가 측정 시작부터 몇 ms 뒤에 시작했는지다.
export function stageAt(sentAt, scenarioOffset = 0) {
  const t = sentAt - (exec.scenario.startTime - scenarioOffset);
  if (t < PREFAULT_START || t >= RECOVERY_END) return null;
  if (t < FAULT_START) return 'prefault';
  if (t < FAULT_EARLY_END) return 'fault_early';
  if (t < FAULT_END) return 'fault_late';
  return 'recovery';
}

function expectedApproveFailure(res) {
  return EXPECTED_APPROVE_FAILURES[res.status] === responseCode(res);
}

export function outageFlow(data) {
  cartPaymentFlow(trends, data, stageAt, expectedApproveFailure);
}

export function outageBrowse() {
  const res = getProducts();
  const stage = stageAt(Date.now() - res.timings.duration);
  if (res.status === 200 && stage) {
    trends[`browse_${stage}`].add(res.timings.duration);
  }
}

// 장애가 들어가지 않은 회차가 결과를 거짓으로 채우지 않게, 켜기·끄기가 실패하면 측정을 실패로 끝낸다.
function setFault(endpoints, label, values, action) {
  for (const endpoint of endpoints) {
    const body = JSON.stringify(Object.assign({ endpoint }, values));
    const res = http.post(`${FAKE_PG}/__fault`, body, {
      headers: { 'Content-Type': 'application/json' },
      tags: { name: '/__fault' },
    });
    if (res.status !== 200) {
      exec.test.abort(`가짜 결제사 ${label} 장애 ${action}에 실패했다 endpoint=${endpoint} status=${res.status}`);
    }
  }
  console.info(`가짜 결제사 ${label} 장애 ${action}`);
}

// endpoints를 모두 처리한 뒤 70초 붙잡는다. 우리 서버의 읽기 제한 시간 10초보다 길어 모든 호출이 응답 없음으로 끝난다.
// 장애 스위치 scenario(측정 시작 1분 30초에 시작)에서 부른다.
export function switchFault(endpoints, label) {
  setFault(endpoints, label, { hang_rate: 1, hang_ms: 70000 }, '켜기');
  sleep(Math.max(0, exec.scenario.startTime + (FAULT_END - FAULT_START) - Date.now()) / 1000);
  setFault(endpoints, label, { hang_rate: 0 }, '끄기');
}
