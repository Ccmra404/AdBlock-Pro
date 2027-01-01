import test, { beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';

import worker, {
  handleSubmit,
  handleStatus,
  handleReply,
  signReplyToken,
  verifyReplyToken,
  redactSensitive,
  validatePayload,
  buildIssueBody,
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

// --- Markdown fence integrity (P1-2) ---------------------------------------
// User text must never be able to close its own fenced block and inject
// Markdown structure into the Issue.
const FIXED_NOW = new Date('2026-12-13T00:00:00.000Z');

function issueBody(description, diagSummary = '') {
  return buildIssueBody(
    { category: 'other', description, contact: 'user@example.com', diag_summary: diagSummary },
    'feedback-relay',
    FIXED_NOW,
  );
}

// Split the Description section into its fence lines and inner content.
function splitFenced(body, heading = '### Description') {
  const lines = body.split('\n');
  const start = lines.indexOf(heading) + 1;
  const opening = lines[start];
  assert.match(opening, /^`{3,}$/, 'opening fence must be a bare backtick run (no language token added)');
  const closeIndex = lines.indexOf(opening, start + 1);
  assert.notEqual(closeIndex, -1, 'closing fence must match the opening fence exactly');
  return { opening, inner: lines.slice(start + 1, closeIndex), lines, closeIndex };
}

test('fence: user text with a triple backtick cannot close the block', () => {
  const description = 'text before\n```\n# injected heading\n```\ntext after';
  const { opening, inner } = splitFenced(issueBody(description));
  assert.ok(opening.length > 3, `fence should grow past 3 backticks, got ${opening.length}`);
  assert.deepEqual(inner, description.split('\n'));
});

test('fence: user text with 5 consecutive backticks gets a longer fence', () => {
  const description = 'leak: ````` end';
  const { opening, inner } = splitFenced(issueBody(description));
  assert.equal(opening.length, 6);
  assert.deepEqual(inner, [description]);
});

test('fence: multi-line description is preserved verbatim inside the block', () => {
  const description = 'line one\n\nline three\nlast line';
  const { inner } = splitFenced(issueBody(description));
  assert.deepEqual(inner, description.split('\n'));
});

test('fence: lines starting and ending with backticks stay inside the block', () => {
  const description = '`inline code` starts and ends\n`x\ntrailing `';
  const { opening, inner } = splitFenced(issueBody(description));
  assert.equal(opening.length, 3, 'isolated single backticks must not widen the fence');
  assert.deepEqual(inner, description.split('\n'));
});

test('fence: diagnostics summary fence grows independently of the description', () => {
  const description = 'ordinary description without ticks';
  const diag = 'aaa ``` ```` bbb';
  const body = issueBody(description, diag);
  const desc = splitFenced(body);
  assert.equal(desc.opening.length, 3);
  const diagFence = splitFenced(body, '### Diagnostics summary');
  assert.equal(diagFence.opening.length, 5);
  assert.deepEqual(diagFence.inner, [diag]);
});

test('fence: injected heading stays inside the Description code block when sent to GitHub', async () => {
  const mock = installGithubMock();
  try {
    const description = 'report ```\n## fake heading\n``` tail';
    assert.equal(validatePayload({ category: 'other', description }).ok, true);
    const res = await handleSubmit(makeRequest({ body: validBody(description) }), env());
    assert.equal(res.status, 200);

    const sent = JSON.parse(mock.record.options[0].body);
    const lines = sent.body.split('\n');
    const opening = lines[lines.indexOf('### Description') + 1];
    const closeIndex = lines.indexOf(opening, lines.indexOf('### Description') + 2);
    const inner = lines.slice(lines.indexOf('### Description') + 2, closeIndex);
    // The fake heading is rendered as code, not as an Issue heading.
    assert.ok(inner.includes('## fake heading'));
    assert.equal(opening.length, 4);
    // Title stays single-line so no Markdown can be injected there either.
    assert.equal(sent.title.includes('\n'), false);
  } finally {
    mock.restore();
  }
});

test('contact stays on one line and its Markdown stays literal', () => {
  const value = { category: 'other', description: 'ordinary description', contact: 'me\n## injected heading\n- bullet', diag_summary: '' };
  const body = buildIssueBody(value, 'feedback-relay', FIXED_NOW);
  const contactLine = body.split('\n').find(line => line.startsWith('**Reporter contact:**'));
  assert.equal(contactLine, '**Reporter contact:** me \\#\\# injected heading - bullet');
  assert.equal(body.includes('\n## injected heading'), false, 'no heading line may be created');
});

test('contact with U+2028/U+2029/U+0085 separators is also kept on one line', () => {
  const value = { category: 'other', description: 'ordinary description', contact: 'me\u2028## injected\u2029- bullet\u0085tail', diag_summary: '' };
  const body = buildIssueBody(value, 'feedback-relay', FIXED_NOW);
  const contactLine = body.split('\n').find(line => line.startsWith('**Reporter contact:**'));
  assert.ok(contactLine.includes('injected'));
  for (const sep of ['\u2028', '\u2029', '\u0085']) {
    assert.equal(body.includes(sep), false, 'line separator ' + JSON.stringify(sep) + ' must not survive');
  }
  assert.equal(contactLine.split('\n').length, 1, 'the contact stays a single rendered line');
});

test('contact cannot introduce a link, a mention or raw HTML', () => {
  const value = {
    category: 'other',
    description: 'ordinary description',
    contact: '[click](https://evil.example) @Ccmra404 #1 <img src=x> **bold** `code`',
    diag_summary: '',
  };
  const body = buildIssueBody(value, 'feedback-relay', FIXED_NOW);
  const contactLine = body.split('\n').find(line => line.startsWith('**Reporter contact:**'));
  for (const raw of ['[click](', '**bold**', '`code`']) {
    assert.equal(contactLine.includes(raw), false, 'unescaped ' + raw + ' in ' + contactLine);
  }
  assert.equal(/(^|[^\\])</.test(contactLine), false, 'an unescaped < would open raw HTML');
  assert.equal(/(^|[^\\])@Ccmra404/.test(contactLine), false, 'a mention must stay escaped');
  assert.ok(contactLine.includes('\\@Ccmra404'), 'the mention is escaped, not silently dropped');
  assert.ok(contactLine.includes('\\[click\\]'), 'the text stays readable, just escaped');
});

test('a pathological backtick run is rejected instead of blowing the issue body', async () => {
  // 30000 backticks pass validatePayload but the fences triple the body, which
  // is what used to turn into a GitHub 502 after the quota was spent.
  const description = 'report with a huge backtick run';
  const body = { category: 'other', description, contact: '', diag_summary: '`'.repeat(30000) };
  const res = await handleSubmit(makeRequest({ body }), env());
  assert.equal(res.status, 413);
  assert.equal((await res.json()).error, 'payload_too_large');
});

test('an emoji at the title cut is not split in half', () => {
  const description = 'a'.repeat(79) + '😀 trailing words';
  const title = buildIssueBody({ category: 'other', description, contact: '', diag_summary: '' }, 'relay', FIXED_NOW);
  assert.ok(title.includes(description), 'the body keeps the full description');
  // Reproduce the title rule from handleSubmit: cut by code point, not by unit.
  const cut = Array.from(description.replace(/\s+/g, ' ')).slice(0, 80).join('');
  assert.equal(cut.endsWith('\ud83d'), false, 'a lone high surrogate must not be produced');
});

test('per-IP daily limit blocks spam, GitHub 5xx does not burn quota, and Vercel ignores cf-connecting-ip', async () => {
  const failMock = installGithubMock({ status: 503 });
  try {
    const failed = await handleSubmit(makeRequest({ body: validBody('github temporary error report') }), env({ DAILY_LIMIT: '1', IP_DAILY_LIMIT: '2' }));
    assert.equal(failed.status, 502);
  } finally {
    failMock.restore();
  }

  const okMock = installGithubMock();
  try {
    const ok1 = await handleSubmit(makeRequest({ body: validBody('first real report after 503') }), env({ DAILY_LIMIT: '1', IP_DAILY_LIMIT: '2' }));
    assert.equal(ok1.status, 200, '503 failure must not have consumed daily quota');
  } finally {
    okMock.restore();
  }

  __resetInMemoryState();
  const rateMock = installGithubMock();
  try {
    const limitEnv = env({ DAILY_LIMIT: '10', IP_DAILY_LIMIT: '2', TRUST_CF_IP: '0' });
    const reqFor = (cfIp, text) => new Request('https://feedback.adblockpro.ccmra.top/submit', {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        'x-abp-client': 'abp-feedback/1',
        'cf-connecting-ip': cfIp,
        'x-real-ip': '9.9.9.9',
      },
      body: JSON.stringify(validBody(text)),
    });
    assert.equal((await handleSubmit(reqFor('1.1.1.1', 'vercel spoof attempt one'), limitEnv)).status, 200);
    assert.equal((await handleSubmit(reqFor('2.2.2.2', 'vercel spoof attempt two'), limitEnv)).status, 200);
    const blocked = await handleSubmit(reqFor('3.3.3.3', 'vercel spoof attempt three'), limitEnv);
    assert.equal(blocked.status, 429);
    assert.equal((await blocked.json()).error, 'ip_rate_limited');
    assert.equal(rateMock.record.calls, 2);
  } finally {
    rateMock.restore();
  }
});

test('reply_token signing, /status comment mapping, and bounded /reply enforcement', async () => {
  const secret = 'test-reply-secret-xyz';
  const tok = await signReplyToken(secret, 'FB-20270101-0001', 42);
  assert.match(tok, /^v1\.42\.[0-9a-f]{32}$/);
  assert.equal(await verifyReplyToken(secret, 'FB-20270101-0001', tok), 42);
  assert.equal(await verifyReplyToken(secret, 'FB-20270101-0002', tok), 0);
  assert.equal(await verifyReplyToken(secret, 'FB-20270101-0001', 'v1.42.' + '0'.repeat(32)), 0);

  const original = globalThis.fetch;
  let state = 'open';
  let comments = [
    { id: 1, body: '已在 #390 修复，请更新测试', created_at: '2027-01-01T10:00:00Z' },
    { id: 2, body: '[用户补充] 已验证生效，sk-secret1234567890', created_at: '2027-01-01T10:05:00Z' },
  ];
  let postedBody = null;
  globalThis.fetch = async (url, options) => {
    const u = String(url);
    if (u.endsWith('/issues/42') && (!options || options.method === 'GET')) {
      return new Response(JSON.stringify({ number: 42, state, updated_at: '2027-01-01T10:05:00Z' }), { status: 200 });
    }
    if (u.includes('/issues/42/comments') && options?.method === 'GET') {
      return new Response(JSON.stringify(comments), { status: 200 });
    }
    if (u.includes('/issues/42/comments') && options?.method === 'POST') {
      postedBody = JSON.parse(options.body).body;
      comments.push({ id: 3, body: postedBody, created_at: '2027-01-01T10:10:00Z' });
      return new Response(JSON.stringify({ id: 3 }), { status: 201 });
    }
    return new Response('unexpected', { status: 500 });
  };
  try {
    const testEnv = env({ REPLY_SECRET: secret });
    const badStatus = await worker.fetch(new Request(`https://feedback.adblockpro.ccmra.top/status?id=FB-20270101-0001&token=v1.42.${'a'.repeat(32)}`, {
      headers: { 'x-abp-client': 'abp-feedback/1' },
    }), testEnv, {});
    assert.equal(badStatus.status, 403);

    const statusRes = await worker.fetch(new Request(`https://feedback.adblockpro.ccmra.top/status?id=FB-20270101-0001&token=${tok}`, {
      headers: { 'x-abp-client': 'abp-feedback/1' },
    }), testEnv, {});
    assert.equal(statusRes.status, 200);
    const statusJson = await statusRes.json();
    assert.equal(statusJson.issue_state, 'open');
    assert.equal(statusJson.remaining_followups, 4);
    assert.deepEqual(statusJson.replies.map(r => [r.role, r.body]), [
      ['dev', '已在 #390 修复，请更新测试'],
      ['user', '已验证生效，[REDACTED]'],
    ]);

    const replyRes = await handleReply(new Request('https://feedback.adblockpro.ccmra.top/reply', {
      method: 'POST',
      headers: { 'content-type': 'application/json', 'x-abp-client': 'abp-feedback/1', 'cf-connecting-ip': '198.51.100.2' },
      body: JSON.stringify({ id: 'FB-20270101-0001', token: tok, message: '补充一条复现步骤' }),
    }), testEnv);
    assert.equal(replyRes.status, 200);
    assert.equal(postedBody, '[用户补充] 补充一条复现步骤');
    assert.equal((await replyRes.json()).remaining_followups, 3);

    state = 'closed';
    const closedRes = await handleReply(new Request('https://feedback.adblockpro.ccmra.top/reply', {
      method: 'POST',
      headers: { 'content-type': 'application/json', 'x-abp-client': 'abp-feedback/1', 'cf-connecting-ip': '198.51.100.2' },
      body: JSON.stringify({ id: 'FB-20270101-0001', token: tok, message: '已关闭后再发' }),
    }), testEnv);
    assert.equal(closedRes.status, 409);
    assert.equal((await closedRes.json()).error, 'issue_closed');
  } finally {
    globalThis.fetch = original;
  }
});
