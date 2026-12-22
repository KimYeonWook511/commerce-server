// 여러 시나리오가 함께 쓰는 k6 코드. 조회 metric 이름을 시나리오끼리 같게 둬 결과를 비교할 수 있게 한다.
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Rate, Trend } from 'k6/metrics';

export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export const SUMMARY_TREND_STATS = ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'];

// 정상 응답이 아닌 요청의 비율. 시나리오마다 threshold로 판정한다.
export const unexpectedResponses = new Rate('unexpected_responses');

const browseBaseDuration = new Trend('browse_base_duration', true);
const browseDoubleDuration = new Trend('browse_double_duration', true);
const browseUnexpected = new Counter('browse_unexpected');

// 정해진 속도로 요청을 보내는 k6 시나리오 설정.
export function arrival(fn, rate, startTime, duration, maxVUs, preAllocatedVUs = Math.min(100, maxVUs)) {
  return {
    executor: 'constant-arrival-rate',
    exec: fn,
    rate,
    timeUnit: '1s',
    duration,
    startTime,
    preAllocatedVUs,
    maxVUs,
  };
}

// 목록은 한 페이지에 20개라 마지막 페이지까지 돌며 모은다.
export function listProducts() {
  const products = [];
  for (let page = 1; ; page++) {
    const data = http.get(`${BASE_URL}/products?page=${page}`).json('data');
    if (!data || !data.products) {
      return products;
    }
    products.push(...data.products);
    if (page >= data.totalPages) {
      return products;
    }
  }
}

export function getProducts() {
  const res = http.get(`${BASE_URL}/products`);
  const bad = res.status !== 200;
  unexpectedResponses.add(bad);
  if (bad) {
    browseUnexpected.add(1);
    logUnexpected(res);
  }
  return res;
}

export function browseWarmup() {
  getProducts();
}

export function browseBase() {
  browseBaseDuration.add(getProducts().timings.duration);
}

export function browseDouble() {
  browseDoubleDuration.add(getProducts().timings.duration);
}

export function responseCode(res) {
  try {
    return res.json('code');
  } catch (e) {
    return null;
  }
}

// 비정상 응답이 몰리면 로그가 넘치므로 VU당 처음 몇 건만 남긴다.
let loggedUnexpected = 0;
export function logUnexpected(res) {
  if (loggedUnexpected < 3) {
    loggedUnexpected++;
    console.warn(`unexpected scenario=${exec.scenario.name} status=${res.status} code=${responseCode(res)}`);
  }
}
