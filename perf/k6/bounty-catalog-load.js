import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  scenarios: {
    catalog_reads: {
      executor: 'constant-arrival-rate',
      rate: 1000,
      timeUnit: '1s',
      duration: '30s',
      preAllocatedVUs: 100,
      maxVUs: 300,
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<30', 'p(99)<50'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export default function () {
  const catalogRes = http.get(`${BASE_URL}/api/bounties?page=0&size=10&sort=createdAt,desc`);
  check(catalogRes, {
    'catalog status is 200 or 429': (r) => r.status === 200 || r.status === 429,
    'correlation id present': (r) => Boolean(r.headers['X-Correlation-Id'] || r.headers['X-Correlation-ID']),
  });

  const analyticsRes = http.get(`${BASE_URL}/api/analytics/overview`);
  check(analyticsRes, {
    'analytics status is 200 or 429': (r) => r.status === 200 || r.status === 429,
  });

  sleep(0.05);
}
