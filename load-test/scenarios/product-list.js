// 트래픽 가정(README "트래픽 가정")의 조회 속도에서 GET /products가 어떻게 응답하는지 잰다.
import http from 'k6/http';
import { fail } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

const baseDuration = new Trend('browse_base_duration', true);
const doubleDuration = new Trend('browse_double_duration', true);
const unexpected = new Counter('browse_unexpected');
const unexpectedResponses = new Rate('unexpected_responses');

const browse = (fn, rate, startTime, duration) => ({
  executor: 'constant-arrival-rate',
  exec: fn,
  rate,
  timeUnit: '1s',
  duration,
  startTime,
  preAllocatedVUs: 200,
  maxVUs: 2000,
});

export const options = {
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  scenarios: {
    // 워밍업: JVM과 DB 버퍼를 데운다. 이 구간 수치는 보지 않는다.
    warmup: browse('browseWarmup', 50, '0s', '30s'),
    base: browse('browseBase', 1000, '30s', '1m'),
    double: browse('browseDouble', 2000, '1m30s', '1m'),
  },
  // 응답 시간은 판정하지 않고 기록한다.
  thresholds: {
    unexpected_responses: ['rate<0.01'],
  },
};

export function setup() {
  const products = http.get(`${BASE_URL}/products`).json('data') || [];
  if (products.length === 0) {
    fail('상품이 없다. 측정용 DB에 seed-products.sql을 넣었는지 확인한다');
  }
}

function getProducts() {
  const res = http.get(`${BASE_URL}/products`);
  const bad = res.status !== 200;
  unexpectedResponses.add(bad);
  if (bad) {
    unexpected.add(1);
  }
  return res;
}

export function browseWarmup() {
  getProducts();
}

export function browseBase() {
  baseDuration.add(getProducts().timings.duration);
}

export function browseDouble() {
  doubleDuration.add(getProducts().timings.duration);
}
