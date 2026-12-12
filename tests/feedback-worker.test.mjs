import test, { beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';

import worker, {
  handleSubmit,
  redactSensitive,
  validatePayload,
  __resetInMemoryState,
} from '../tools/feedback-worker/worker.js';

const REPO = 'Ccmra404/AdBlock-Pro-Feedback';
const SUBMIT_URL = 'https://feedback.adblockpro.ccmra.top/submit';

function makeRequest({
  body,
  raw = null,
  method = 'POST',
  contentType = 'application/json',
  client = 'abp-feedback/1',
  ip = '203.0.113.7',
} = {}) {
  const payload = raw !== null ? raw : JSON.stringify(body);
  const headers = {};
  if (contentType !== null) headers['content-type'] = contentType;
  if (client !== null) headers['x-abp-client'] = client;
  if (ip !== null) headers['cf-connecting-ip'] = ip;
  const hasBody = method !== 'GET' && method !== 'HEAD';
  return new Request(SUBMIT_URL, {
    method,
    headers,
    body: hasBody ? payload : undefined,
  });
}

function env(overrides = {}) {
  return { GITHUB_TOKEN: 'ghp_testtokenvalue000000000000', GITHUB_REPO: REPO, ...overrides };
}

function validBody(description = 'Ads still show on example.com home page') {
  return { category: 'ad_leak', description, contact: 'user@example.com', diag_summary: 'dns: ok' };
}

function installGithubMock({ status = 201, throwOnCall = false } = {}) {
  const record = { calls: 0, urls: [], options: [] };
  const original = globalThis.fetch;
  globalThis.fetch = async (url, options) => {
    record.calls += 1;
    record.urls.push(String(url));
    record.options.push(options);
    if (throwOnCall) throw new Error('network down');
    return new Response(JSON.stringify({ number: 42, html_url: `https://github.com/${REPO}/issues/42` }), {
      status,
      headers: { 'content-type': 'application/json' },
    });
  };
  return { record, restore: () => { globalThis.fetch = original; } };
}

beforeEach(() => __resetInMemoryState());
afterEach(() => __resetInMemoryState());

test('valid submission returns 200 with FB receipt and no private repo URL', async () => {
  const mock = installGithubMock();
  try {
    const res = await handleSubmit(makeRequest({ body: validBody() }), env());
    assert.equal(res.status, 200);
    const text = await res.text();
    assert.match(JSON.parse(text).id, /^FB-\d{8}-\d{4}$/);
    assert.equal(JSON.parse(text).ok, true);

    // No private repo URL / name / issue number leaks to the client.
    for (const leak of [REPO, 'github.com', 'AdBlock-Pro-Feedback', 'api.github.com', 'html_url']) {
      assert.equal(text.includes(leak), false, `response leaked ${leak}`);
    }

    assert.equal(mock.record.calls, 1);
    assert.equal(mock.record.urls[0], `https://api.github.com/repos/${REPO}/issues`);
    assert.equal(mock.record.options[0].headers.Authorization, `Bearer ${env().GITHUB_TOKEN}`);
    assert.equal(mock.record.options[0].headers.Accept, 'application/vnd.github+json');
  } finally {
    mock.restore();
  }
});

test('redactSensitive strips all six secret patterns', () => {
  const secrets = {
    basic: 'Authorization: Basic dXNlcjpwYXNzd29yZA==',
    bearer: 'Authorization: Bearer abcDEF123456ghiJKL',
    admin: 'admin:0123456789abcdef0123',
    sk: `sk-${'AbCdEfGhIjKlMnOp'}`,
    aiza: `AIza${'A'.repeat(30)}`,
    ghp: `ghp_${'B'.repeat(30)}`,
    pat: `github_pat_${'C'.repeat(40)}`,
  };
  const input = [
    secrets.basic,
    secrets.bearer,
    secrets.admin,
    `${secrets.sk} foo`,
    `key=${secrets.aiza}`,
    `token ${secrets.ghp}`,
    `pat ${secrets.pat}`,
  ].join('\n');

  const out = redactSensitive(input);
  assert.equal(out.includes('dXNlcjpwYXNzd29yZA=='), false);
  assert.equal(out.includes('abcDEF123456ghiJKL'), false);
  assert.equal(out.includes('0123456789abcdef0123'), false);
  assert.equal(out.includes(secrets.sk), false);
  assert.equal(out.includes(secrets.aiza), false);
  assert.equal(out.includes(secrets.ghp), false);
  assert.equal(out.includes(secrets.pat), false);

  const redactions = (out.match(/\[REDACTED\]/g) || []).length;
  assert.equal(redactions, 7, `expected 7 redactions, got ${redactions}: ${out}`);
  assert.equal(redactSensitive(''), '');
});

test('oversized body is rejected with 413 before GitHub call', async () => {
  const mock = installGithubMock();
  try {
    const raw = `{"category":"other","description":"${'a'.repeat(70000)}"}`;
    const res = await handleSubmit(makeRequest({ raw }), env());
    assert.equal(res.status, 413);
    assert.equal(mock.record.calls, 0);
  } finally {
    mock.restore();
  }
});

test('missing X-ABP-Client header is rejected with 403', async () => {
  const mock = installGithubMock();
  try {
    const res = await handleSubmit(makeRequest({ body: validBody(), client: null }), env());
    assert.equal(res.status, 403);
    assert.equal(mock.record.calls, 0);
  } finally {
    mock.restore();
  }
});

test('wrong content type is rejected with 400', async () => {
  const mock = installGithubMock();
  try {
    const res = await handleSubmit(makeRequest({ body: validBody(), contentType: 'text/plain' }), env());
    assert.equal(res.status, 400);
    assert.equal(mock.record.calls, 0);
  } finally {
    mock.restore();
  }
});

test('non-POST method is rejected with 405', async () => {
  const mock = installGithubMock();
  try {
    const res = await handleSubmit(makeRequest({ method: 'GET' }), env());
    assert.equal(res.status, 405);
    assert.equal(mock.record.calls, 0);
  } finally {
    mock.restore();
  }
});

test('invalid category is rejected with 400', async () => {
  const mock = installGithubMock();
  try {
    const res = await handleSubmit(makeRequest({ body: { ...validBody(), category: 'spam' } }), env());
    assert.equal(res.status, 400);
    assert.equal(mock.record.calls, 0);
  } finally {
    mock.restore();
  }
});

test('too-short description is rejected with 400', async () => {
  const mock = installGithubMock();
  try {
    const res = await handleSubmit(makeRequest({ body: { category: 'other', description: 'abc' } }), env());
    assert.equal(res.status, 400);
    assert.equal(mock.record.calls, 0);
  } finally {
    mock.restore();
  }
});

test('validatePayload accepts trimmed bounds and rejects overflow', () => {
  assert.equal(validatePayload({ category: 'other', description: '  hello!  ' }).value.description, 'hello!');
  assert.equal(validatePayload({ category: 'other', description: 'a'.repeat(2001) }).ok, false);
  assert.equal(validatePayload({ category: 'other', description: 'hello!', contact: 'x'.repeat(121) }).ok, false);
  assert.equal(validatePayload({ category: 'other', description: 'hello!', diag_summary: 'x'.repeat(49153) }).ok, false);
  assert.equal(validatePayload({ category: 'other', description: 'hello!', diag_summary: 'x'.repeat(49152) }).ok, true);
});

test('10-minute idempotency dedup avoids a second GitHub call', async () => {
  const mock = installGithubMock();
  try {
    const body = validBody('Duplicate request should dedupe cleanly');
    const first = await handleSubmit(makeRequest({ body }), env());
    const second = await handleSubmit(makeRequest({ body }), env());
    assert.equal(first.status, 200);
    assert.equal(second.status, 200);
    const id1 = (await first.json()).id;
    const id2 = (await second.json()).id;
    assert.equal(id1, id2);
    assert.equal(mock.record.calls, 1, 'GitHub API must be called exactly once');
  } finally {
    mock.restore();
  }
});

test('daily circuit breaker returns 429 once DAILY_LIMIT is reached', async () => {
  const mock = installGithubMock();
  try {
    const limitEnv = env({ DAILY_LIMIT: '2' });
    const r1 = await handleSubmit(makeRequest({ body: validBody('first unique report one') }), limitEnv);
    const r2 = await handleSubmit(makeRequest({ body: validBody('second unique report two') }), limitEnv);
    const r3 = await handleSubmit(makeRequest({ body: validBody('third unique report three') }), limitEnv);
    assert.equal(r1.status, 200);
    assert.equal(r2.status, 200);
    assert.equal(r3.status, 429);
    assert.equal((await r3.json()).error, 'daily_limit_reached');
    assert.equal(mock.record.calls, 2);
  } finally {
    mock.restore();
  }
});

test('GitHub failure surfaces as 502 without leaking details', async () => {
  const mock = installGithubMock({ status: 401 });
  try {
    const res = await handleSubmit(makeRequest({ body: validBody('github rejects this one') }), env());
    assert.equal(res.status, 502);
    const text = await res.text();
    assert.equal(text.includes(REPO), false);
    assert.equal(text.includes('401'), false);
  } finally {
    mock.restore();
  }
});

test('default export routes /submit and 404s unknown paths', async () => {
  const mock = installGithubMock();
  try {
    const ok = await worker.fetch(makeRequest({ body: validBody('routed through default export') }), env(), {});
    assert.equal(ok.status, 200);

    const missing = await worker.fetch(new Request('https://feedback.adblockpro.ccmra.top/nope'), env(), {});
    assert.equal(missing.status, 404);
  } finally {
    mock.restore();
  }
});
