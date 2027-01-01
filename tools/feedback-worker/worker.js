// Cloudflare Worker: AdBlock Pro feedback relay.
//
// Receives the sanitized payload produced by bin/curl (`abp-feedback/1`) and
// opens an Issue in the private repo Ccmra404/AdBlock-Pro-Feedback.
//
// Zero dependencies. Exports:
//   default { fetch }              -> Cloudflare entrypoint
//   redactSensitive(text)          -> secondary secret scrubber
//   validatePayload(payload)       -> strict schema check
//   handleSubmit(request, env)     -> POST /submit handler (testable)
//   buildIssueBody(value, ip, now) -> Issue Markdown body builder (testable)
//   __resetInMemoryState()         -> test-only state reset

const CATEGORIES = new Set(['ad_leak', 'false_positive', 'network_conflict', 'other']);
const CLIENT_HEADER = 'abp-feedback/1';
const MAX_BODY_BYTES = 65536; // 64 KB hard limit
const MAX_DESCRIPTION = 2000;
const MIN_DESCRIPTION = 6;
const MAX_CONTACT = 120;
const MAX_DIAG = 49152;
// GitHub caps an issue body at 65536 characters; keep a margin because the
// fences and headings expand whatever the reporter sent.
const MAX_ISSUE_BODY_CHARS = 60000;
const DEDUP_TTL_MS = 10 * 60 * 1000; // 10 minutes
const DEFAULT_REPO = 'Ccmra404/AdBlock-Pro-Feedback';
const DEFAULT_DAILY_LIMIT = 80;
const DEFAULT_IP_DAILY_LIMIT = 5;
const DEFAULT_IP_REPLY_LIMIT = 20;
const REPLY_PREFIX = '[用户补充]';
const MAX_USER_FOLLOWUPS = 5;
const MIN_FOLLOWUP = 2;
const MAX_FOLLOWUP = 1500;
const RECEIPT_PATTERN = /^FB-\d{8}-\d{4,}$/;

// --- Secondary redaction ---------------------------------------------------
// Each pattern replaces the credential itself, keeping the surrounding key so
// the report stays readable while the secret is gone.
const REDACTION_RULES = [
  [/(Authorization:\s*(?:Basic|Bearer))\s+[^\s"',}]+/gi, '$1 [REDACTED]'],
  [/(admin:)[0-9a-fA-F]{16,}/g, '$1[REDACTED]'],
  [/sk-[A-Za-z0-9_-]{12,}/g, '[REDACTED]'],
  [/AIza[A-Za-z0-9_-]{20,}/g, '[REDACTED]'],
  [/ghp_[A-Za-z0-9]{20,}/g, '[REDACTED]'],
  [/github_pat_[A-Za-z0-9_]{20,}/g, '[REDACTED]'],
];

export function redactSensitive(input) {
  if (typeof input !== 'string' || input.length === 0) return '';
  let out = input;
  for (const [pattern, replacement] of REDACTION_RULES) {
    out = out.replace(pattern, replacement);
  }
  return out;
}

// --- Validation ------------------------------------------------------------
export function validatePayload(payload) {
  const errors = [];
  if (payload === null || typeof payload !== 'object' || Array.isArray(payload)) {
    return { ok: false, errors: ['payload must be a JSON object'], value: null };
  }

  const category = payload.category;
  if (typeof category !== 'string' || !CATEGORIES.has(category)) {
    errors.push('category must be one of ad_leak, false_positive, network_conflict, other');
  }

  let description = '';
  if (typeof payload.description !== 'string') {
    errors.push('description must be a string');
  } else {
    description = payload.description.trim();
    if (description.length < MIN_DESCRIPTION || description.length > MAX_DESCRIPTION) {
      errors.push(`description length must be ${MIN_DESCRIPTION}..${MAX_DESCRIPTION}`);
    }
  }

  let contact = '';
  if (payload.contact !== undefined && payload.contact !== null) {
    if (typeof payload.contact !== 'string') {
      errors.push('contact must be a string');
    } else {
      contact = payload.contact.trim();
      if (contact.length > MAX_CONTACT) {
        errors.push(`contact length must be 0..${MAX_CONTACT}`);
      }
    }
  }

  let diag = '';
  if (payload.diag_summary !== undefined && payload.diag_summary !== null) {
    if (typeof payload.diag_summary !== 'string') {
      errors.push('diag_summary must be a string');
    } else {
      diag = payload.diag_summary;
      if (diag.length > MAX_DIAG) {
        errors.push(`diag_summary length must be 0..${MAX_DIAG}`);
      }
    }
  }

  if (errors.length > 0) return { ok: false, errors, value: null };
  return { ok: true, errors: [], value: { category, description, contact, diag_summary: diag } };
}

// --- State store -----------------------------------------------------------
// One counter per UTC day doubles as the daily limit tally and the receipt
// sequence number. Dedup entries expire after 10 minutes. When a KV namespace
// is bound it survives isolate recycling; otherwise it is per-isolate memory.
const memory = {
  seq: new Map(), // date -> number of issues created today
  ipCount: new Map(), // date:ipHash -> number of issues created today by IP
  dedup: new Map(), // key -> { id, expires }
};

export function __resetInMemoryState() {
  memory.seq.clear();
  memory.ipCount.clear();
  memory.dedup.clear();
}

function makeStore(env) {
  const kv = env && env.FEEDBACK_KV;
  return {
    async getSeq(date) {
      if (kv) {
        const raw = await kv.get(`seq:${date}`);
        return raw ? Number.parseInt(raw, 10) || 0 : 0;
      }
      return memory.seq.get(date) || 0;
    },
    async setSeq(date, n) {
      if (kv) {
        await kv.put(`seq:${date}`, String(n));
        return;
      }
      memory.seq.set(date, n);
    },
    async getIpCount(date, ipHash) {
      const k = `${date}:${ipHash}`;
      if (kv) {
        const raw = await kv.get(`ip:${k}`);
        return raw ? Number.parseInt(raw, 10) || 0 : 0;
      }
      return memory.ipCount.get(k) || 0;
    },
    async setIpCount(date, ipHash, n) {
      const k = `${date}:${ipHash}`;
      if (kv) {
        await kv.put(`ip:${k}`, String(n), { expirationTtl: 86400 });
        return;
      }
      memory.ipCount.set(k, n);
    },
    async getDedup(key) {
      if (kv) return (await kv.get(`dedup:${key}`)) || null;
      const entry = memory.dedup.get(key);
      if (!entry) return null;
      if (entry.expires <= Date.now()) {
        memory.dedup.delete(key);
        return null;
      }
      return entry.id;
    },
    async setDedup(key, id) {
      if (kv) {
        await kv.put(`dedup:${key}`, id, { expirationTtl: 600 });
        return;
      }
      memory.dedup.set(key, { id, expires: Date.now() + DEDUP_TTL_MS });
    },
  };
}

// --- Helpers ---------------------------------------------------------------
function json(status, body) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'content-type': 'application/json; charset=utf-8' },
  });
}

async function sha256Hex(text) {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

function utcDateKey(date = new Date()) {
  const y = date.getUTCFullYear();
  const m = String(date.getUTCMonth() + 1).padStart(2, '0');
  const d = String(date.getUTCDate()).padStart(2, '0');
  return `${y}${m}${d}`;
}

async function hmacHex(secret, message) {
  const key = await crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign'],
  );
  const sig = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(message));
  return Array.from(new Uint8Array(sig))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

function timingSafeEqualStr(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) {
    diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  }
  return diff === 0;
}

export async function signReplyToken(secret, receipt, issueNumber) {
  if (!secret || !RECEIPT_PATTERN.test(String(receipt || '')) || !Number.isSafeInteger(issueNumber) || issueNumber <= 0) {
    return '';
  }
  const sig = (await hmacHex(secret, `abp-fb-v1|${receipt}|${issueNumber}`)).slice(0, 32);
  return `v1.${issueNumber}.${sig}`;
}

export async function verifyReplyToken(secret, receipt, token) {
  if (!secret || !RECEIPT_PATTERN.test(String(receipt || '')) || typeof token !== 'string') return 0;
  const match = /^v1\.([1-9]\d{0,9})\.([0-9a-f]{32})$/.exec(token.trim());
  if (!match) return 0;
  const issueNumber = Number.parseInt(match[1], 10);
  if (!Number.isSafeInteger(issueNumber) || issueNumber <= 0) return 0;
  const expected = (await hmacHex(secret, `abp-fb-v1|${receipt}|${issueNumber}`)).slice(0, 32);
  return timingSafeEqualStr(match[2], expected) ? issueNumber : 0;
}

function replySecretFromEnv(env) {
  return (env && (env.REPLY_SECRET || env.GITHUB_TOKEN)) || '';
}

function ghHeaders(token) {
  return {
    Authorization: `Bearer ${token}`,
    Accept: 'application/vnd.github+json',
    'X-GitHub-Api-Version': '2022-11-28',
    'Content-Type': 'application/json',
    'User-Agent': 'adblock-pro-feedback',
  };
}

function clientIp(request, env = {}) {
  const trustCf = env.TRUST_CF_IP !== '0' && !env.VERCEL;
  return (
    (trustCf ? request.headers.get('cf-connecting-ip') : null) ||
    request.headers.get('x-vercel-forwarded-for')?.split(',')[0].trim() ||
    request.headers.get('x-real-ip') ||
    (request.headers.get('x-forwarded-for') || '').split(',')[0].trim() ||
    '0.0.0.0'
  );
}

// User-supplied text may itself contain backtick runs. A fixed three-backtick
// fence would let that text close the block early and inject Markdown
// structure (headings, mentions, links) into the Issue. The fence is always
// longer than the longest run found in the text, and it carries no info string
// (a language token could itself be attacker-controlled and break the fence).
function fenceFor(text) {
  let longest = 0;
  for (const run of String(text).match(/`+/g) || []) {
    if (run.length > longest) longest = run.length;
  }
  return '`'.repeat(Math.max(3, longest + 1));
}

// A field rendered outside a fence must not create links, mentions,
// cross-references or raw HTML, so its Markdown metacharacters stay literal.
function markdownInline(value) {
  return String(value).replace(/[\\`*_[\]()<>#@!~|]/g, '\\$&');
}

export function buildIssueBody(value, ip, now, receipt = '') {
  const descriptionFence = fenceFor(value.description);
  // contact is free text rendered outside any fence: collapse every line
  // separator (CR, LF, U+0085, U+2028, U+2029) and escape Markdown so it can
  // never inject structure or a link into the Issue.
  const contactLines = String(value.contact || '').replace(/[\r\n\u2028\u2029\u0085\v\f]+/g, ' ').trim();
  const contact = markdownInline(contactLines || '(none)');
  const lines = [
    `**Category:** ${value.category}`,
    ...(receipt ? [`**Receipt:** ${markdownInline(receipt)}`] : []),
    `**Submitted (UTC):** ${now.toISOString()}`,
    `**Reporter contact:** ${contact}`,
    `**Source:** ${ip === 'unknown' ? 'unknown' : 'feedback-relay'}`,
    '',
    '### Description',
    descriptionFence,
    value.description,
    descriptionFence,
  ];
  if (value.diag_summary) {
    const diagFence = fenceFor(value.diag_summary);
    lines.push('', '### Diagnostics summary', diagFence, value.diag_summary, diagFence);
  }
  return lines.join('\n');
}

// --- POST /submit ----------------------------------------------------------
export async function handleSubmit(request, env = {}) {
  if ((request.method || 'GET').toUpperCase() !== 'POST') {
    return json(405, { ok: false, error: 'method_not_allowed' });
  }

  const contentType = (request.headers.get('content-type') || '').toLowerCase();
  if (!/^application\/json\b/.test(contentType.trim())) {
    return json(400, { ok: false, error: 'unsupported_media_type' });
  }

  if (request.headers.get('x-abp-client') !== CLIENT_HEADER) {
    return json(403, { ok: false, error: 'forbidden_client' });
  }

  // Reject oversized bodies before JSON parsing.
  const declared = Number.parseInt(request.headers.get('content-length') || '', 10);
  if (Number.isFinite(declared) && declared > MAX_BODY_BYTES) {
    return json(413, { ok: false, error: 'payload_too_large' });
  }
  const raw = await request.text();
  if (new TextEncoder().encode(raw).length > MAX_BODY_BYTES) {
    return json(413, { ok: false, error: 'payload_too_large' });
  }

  let payload;
  try {
    payload = JSON.parse(raw);
  } catch {
    return json(400, { ok: false, error: 'invalid_json' });
  }

  const result = validatePayload(payload);
  if (!result.ok) {
    return json(400, { ok: false, error: 'invalid_payload', details: result.errors });
  }

  const value = result.value;
  const description = redactSensitive(value.description);
  const contact = redactSensitive(value.contact);
  const diag = redactSensitive(value.diag_summary);

  const repo = env.GITHUB_REPO || DEFAULT_REPO;
  const token = env.GITHUB_TOKEN;
  if (!token) {
    return json(500, { ok: false, error: 'relay_not_configured' });
  }

  const ip = clientIp(request, env);
  const store = makeStore(env);
  const dateKey = utcDateKey();
  const ipHash = await sha256Hex(ip);
  const dedupKey = await sha256Hex(`${ip}|${value.category}|${description.slice(0, 200)}`);

  // 10-minute idempotency: return the existing receipt, do not re-open.
  const existing = await store.getDedup(dedupKey);
  if (existing) {
    if (typeof existing === 'string' && existing.startsWith('{')) {
      try {
        const parsed = JSON.parse(existing);
        if (parsed && parsed.id) {
          return json(200, {
            ok: true,
            id: parsed.id,
            ...(parsed.reply_token ? { reply_token: parsed.reply_token } : {}),
          });
        }
      } catch { /* fall through */ }
    }
    return json(200, { ok: true, id: existing });
  }

  const ipLimit = Number.parseInt(env.IP_DAILY_LIMIT || '', 10) || DEFAULT_IP_DAILY_LIMIT;
  const ipUsed = await store.getIpCount(dateKey, ipHash);
  if (ipUsed >= ipLimit) {
    return json(429, { ok: false, error: 'ip_rate_limited' });
  }

  const limit = Number.parseInt(env.DAILY_LIMIT || '', 10) || DEFAULT_DAILY_LIMIT;
  const used = await store.getSeq(dateKey);
  if (used >= limit) {
    return json(429, { ok: false, error: 'daily_limit_reached' });
  }

  const next = used + 1;
  const receipt = `FB-${dateKey}-${String(next).padStart(4, '0')}`;

  // Build the body before consuming the GitHub call: fences make the body up to
  // three times the reported text, so an oversized one must be rejected first.
  const issue = {
    // Truncate by code point so a surrogate pair is never split.
    title: `[feedback] ${value.category}: ${Array.from(description.replace(/\s+/g, ' ')).slice(0, 80).join('')}`,
    body: buildIssueBody({ ...value, description, contact, diag_summary: diag }, ip, new Date(), receipt),
    labels: ['feedback'],
  };
  if (issue.body.length > MAX_ISSUE_BODY_CHARS) {
    return json(413, { ok: false, error: 'payload_too_large' });
  }

  let ghResponse;
  try {
    ghResponse = await fetch(`https://api.github.com/repos/${repo}/issues`, {
      method: 'POST',
      headers: ghHeaders(token),
      body: JSON.stringify(issue),
    });
  } catch {
    return json(502, { ok: false, error: 'github_unreachable' });
  }

  if (!ghResponse || !ghResponse.ok) {
    return json(502, { ok: false, error: 'github_rejected' });
  }

  let ghData = null;
  try {
    ghData = await ghResponse.json();
  } catch { /* optional metadata */ }
  const issueNumber = Number(ghData?.number);
  const replyToken = await signReplyToken(replySecretFromEnv(env), receipt, issueNumber);

  await store.setSeq(dateKey, next);
  await store.setIpCount(dateKey, ipHash, ipUsed + 1);
  await store.setDedup(dedupKey, replyToken ? JSON.stringify({ id: receipt, reply_token: replyToken }) : receipt);
  // Never leak the private repo URL or raw html_url back to the client.
  return json(200, {
    ok: true,
    id: receipt,
    ...(replyToken ? { reply_token: replyToken } : {}),
  });
}

async function fetchIssueAndComments(repo, token, issueNumber) {
  const headers = ghHeaders(token);
  const [issueRes, commentsRes] = await Promise.all([
    fetch(`https://api.github.com/repos/${repo}/issues/${issueNumber}`, { method: 'GET', headers }),
    fetch(`https://api.github.com/repos/${repo}/issues/${issueNumber}/comments?per_page=30`, { method: 'GET', headers }),
  ]);
  if (!issueRes || !issueRes.ok || !commentsRes || !commentsRes.ok) {
    return null;
  }
  const [issueJson, commentsJson] = await Promise.all([issueRes.json(), commentsRes.json()]);
  return { issue: issueJson, comments: Array.isArray(commentsJson) ? commentsJson : [] };
}

function normalizeThreadComments(comments) {
  return comments.map((c) => {
    const rawBody = String(c?.body || '').trim();
    const isUser = rawBody.startsWith(REPLY_PREFIX);
    const body = (isUser ? rawBody.slice(REPLY_PREFIX.length) : rawBody).trim().slice(0, 2000);
    return {
      id: Number(c?.id) || 0,
      role: isUser ? 'user' : 'dev',
      body: redactSensitive(body),
      created_at: String(c?.created_at || ''),
    };
  }).filter((c) => c.body.length > 0);
}

// --- GET /status?id=FB-...&token=v1.... ------------------------------------
export async function handleStatus(request, env = {}) {
  if ((request.method || 'GET').toUpperCase() !== 'GET') {
    return json(405, { ok: false, error: 'method_not_allowed' });
  }
  if (request.headers.get('x-abp-client') !== CLIENT_HEADER) {
    return json(403, { ok: false, error: 'forbidden_client' });
  }
  const token = env.GITHUB_TOKEN;
  const repo = env.GITHUB_REPO || DEFAULT_REPO;
  if (!token) {
    return json(500, { ok: false, error: 'relay_not_configured' });
  }
  const url = new URL(request.url);
  const receipt = String(url.searchParams.get('id') || '').trim();
  const replyToken = String(url.searchParams.get('token') || '').trim();
  const issueNumber = await verifyReplyToken(replySecretFromEnv(env), receipt, replyToken);
  if (!issueNumber) {
    return json(403, { ok: false, error: 'invalid_reply_token' });
  }
  let data;
  try {
    data = await fetchIssueAndComments(repo, token, issueNumber);
  } catch {
    return json(502, { ok: false, error: 'github_unreachable' });
  }
  if (!data) {
    return json(502, { ok: false, error: 'github_rejected' });
  }
  const replies = normalizeThreadComments(data.comments);
  const userFollowups = replies.filter((r) => r.role === 'user').length;
  return json(200, {
    ok: true,
    id: receipt,
    issue_state: data.issue?.state === 'closed' ? 'closed' : 'open',
    updated_at: String(data.issue?.updated_at || ''),
    remaining_followups: Math.max(0, MAX_USER_FOLLOWUPS - userFollowups),
    replies,
  });
}

// --- POST /reply -----------------------------------------------------------
export async function handleReply(request, env = {}) {
  if ((request.method || 'GET').toUpperCase() !== 'POST') {
    return json(405, { ok: false, error: 'method_not_allowed' });
  }
  const contentType = (request.headers.get('content-type') || '').toLowerCase();
  if (!/^application\/json\b/.test(contentType.trim())) {
    return json(400, { ok: false, error: 'unsupported_media_type' });
  }
  if (request.headers.get('x-abp-client') !== CLIENT_HEADER) {
    return json(403, { ok: false, error: 'forbidden_client' });
  }
  const declared = Number.parseInt(request.headers.get('content-length') || '', 10);
  if (Number.isFinite(declared) && declared > MAX_BODY_BYTES) {
    return json(413, { ok: false, error: 'payload_too_large' });
  }
  const raw = await request.text();
  if (new TextEncoder().encode(raw).length > MAX_BODY_BYTES) {
    return json(413, { ok: false, error: 'payload_too_large' });
  }
  let payload;
  try {
    payload = JSON.parse(raw);
  } catch {
    return json(400, { ok: false, error: 'invalid_json' });
  }
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) {
    return json(400, { ok: false, error: 'invalid_payload' });
  }
  const receipt = String(payload.id || '').trim();
  const replyToken = String(payload.token || '').trim();
  const message = typeof payload.message === 'string' ? redactSensitive(payload.message.trim()) : '';
  if (message.length < MIN_FOLLOWUP || message.length > MAX_FOLLOWUP) {
    return json(400, { ok: false, error: 'invalid_message' });
  }
  const token = env.GITHUB_TOKEN;
  const repo = env.GITHUB_REPO || DEFAULT_REPO;
  if (!token) {
    return json(500, { ok: false, error: 'relay_not_configured' });
  }
  const issueNumber = await verifyReplyToken(replySecretFromEnv(env), receipt, replyToken);
  if (!issueNumber) {
    return json(403, { ok: false, error: 'invalid_reply_token' });
  }

  const ip = clientIp(request, env);
  const store = makeStore(env);
  const dateKey = utcDateKey();
  const ipHash = await sha256Hex(`reply:${ip}`);
  const ipLimit = Number.parseInt(env.IP_REPLY_LIMIT || '', 10) || DEFAULT_IP_REPLY_LIMIT;
  const ipUsed = await store.getIpCount(dateKey, ipHash);
  if (ipUsed >= ipLimit) {
    return json(429, { ok: false, error: 'ip_rate_limited' });
  }

  let data;
  try {
    data = await fetchIssueAndComments(repo, token, issueNumber);
  } catch {
    return json(502, { ok: false, error: 'github_unreachable' });
  }
  if (!data) {
    return json(502, { ok: false, error: 'github_rejected' });
  }
  if (data.issue?.state === 'closed') {
    return json(409, { ok: false, error: 'issue_closed' });
  }
  const userFollowups = normalizeThreadComments(data.comments).filter((r) => r.role === 'user').length;
  if (userFollowups >= MAX_USER_FOLLOWUPS) {
    return json(429, { ok: false, error: 'followup_limit_reached' });
  }

  let postRes;
  try {
    postRes = await fetch(`https://api.github.com/repos/${repo}/issues/${issueNumber}/comments`, {
      method: 'POST',
      headers: ghHeaders(token),
      body: JSON.stringify({ body: `${REPLY_PREFIX} ${message}` }),
    });
  } catch {
    return json(502, { ok: false, error: 'github_unreachable' });
  }
  if (!postRes || !postRes.ok) {
    return json(502, { ok: false, error: 'github_rejected' });
  }
  await store.setIpCount(dateKey, ipHash, ipUsed + 1);
  return json(200, {
    ok: true,
    id: receipt,
    remaining_followups: Math.max(0, MAX_USER_FOLLOWUPS - userFollowups - 1),
  });
}

// --- Cloudflare entrypoint -------------------------------------------------
export async function handleFetch(request, env, _ctx) {
  const url = new URL(request.url);
  if (url.pathname === '/submit') {
    return handleSubmit(request, env);
  }
  if (url.pathname === '/status') {
    return handleStatus(request, env);
  }
  if (url.pathname === '/reply') {
    return handleReply(request, env);
  }
  if (url.pathname === '/' || url.pathname === '/health') {
    return json(200, { ok: true, service: 'adblock-pro-feedback' });
  }
  return json(404, { ok: false, error: 'not_found' });
}

export default { fetch: handleFetch };
