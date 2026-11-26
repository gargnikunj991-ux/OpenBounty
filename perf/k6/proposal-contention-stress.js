import http from 'k6/http';
import { check } from 'k6';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

export const options = {
  scenarios: {
    proposal_accept_contention: {
      executor: 'per-vu-iterations',
      vus: 10,
      iterations: 1,
      maxDuration: '30s',
    },
  },
  thresholds: {
    checks: ['rate>0.99'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export function setup() {
  const suffix = Date.now();
  const clientEmail = `load.client.${suffix}@openbounty.dev`;
  const password = 'LoadTestPass123!';

  http.post(
    `${BASE_URL}/api/auth/register`,
    JSON.stringify({ name: 'Load Client', email: clientEmail, password, role: 'ROLE_CLIENT' }),
    { headers: { 'Content-Type': 'application/json' } }
  );

  const clientLogin = http.post(
    `${BASE_URL}/api/auth/login`,
    JSON.stringify({ email: clientEmail, password }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  const clientToken = clientLogin.json('accessToken');

  const bountyRes = http.post(
    `${BASE_URL}/api/bounties`,
    JSON.stringify({
      title: `Contention Benchmark Bounty ${suffix}`,
      description: 'Concurrency stress benchmark validating pessimistic row locks.',
      category: 'BACKEND_API',
      rewardAmount: 2500.0,
      deadline: '2027-12-31',
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${clientToken}`,
        'Idempotency-Key': `bounty-create-${uuidv4()}`,
      },
    }
  );
  const bountyId = bountyRes.json('id');

  const proposalIds = [];
  for (let i = 0; i < 10; i++) {
    const devEmail = `load.dev.${suffix}.${i}@openbounty.dev`;
    http.post(
      `${BASE_URL}/api/auth/register`,
      JSON.stringify({ name: `Load Dev ${i}`, email: devEmail, password, role: 'ROLE_DEVELOPER' }),
      { headers: { 'Content-Type': 'application/json' } }
    );
    const devLogin = http.post(
      `${BASE_URL}/api/auth/login`,
      JSON.stringify({ email: devEmail, password }),
      { headers: { 'Content-Type': 'application/json' } }
    );
    const devToken = devLogin.json('accessToken');

    const propRes = http.post(
      `${BASE_URL}/api/bounties/${bountyId}/proposals`,
      JSON.stringify({
        approachDescription: `Concurrent benchmark proposal #${i}`,
        proposedAmount: 2000.0,
        estimatedDays: 7,
        milestones: [{ title: 'Deliverable 1', description: 'Complete benchmark work' }],
      }),
      {
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${devToken}`,
          'Idempotency-Key': `prop-create-${uuidv4()}`,
        },
      }
    );
    proposalIds.push(propRes.json('id'));
  }

  return { clientToken, proposalIds };
}

export default function (data) {
  const proposalId = data.proposalIds[(__VU - 1) % data.proposalIds.length];
  const res = http.patch(
    `${BASE_URL}/api/proposals/${proposalId}/accept`,
    null,
    {
      headers: {
        Authorization: `Bearer ${data.clientToken}`,
        'Idempotency-Key': `accept-${proposalId}`,
      },
    }
  );

  check(res, {
    'accept returns deterministic 200 or 409 conflict (never 5xx)': (r) => r.status === 200 || r.status === 409,
  });
}
