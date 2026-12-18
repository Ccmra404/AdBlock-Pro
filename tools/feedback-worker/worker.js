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

export function buildIssueBody(value, ip, now) {
  const descriptionFence = fenceFor(value.description);
  // contact is free text rendered outside any fence: collapse every line
  // separator (CR, LF, U+0085, U+2028, U+2029) and escape Markdown so it can
  // never inject structure or a link into the Issue.
  const contactLines = String(value.contact || '').replace(/[\r\n\u2028\u2029\u0085\v\f]+/g, ' ').trim();
  const contact = markdownInline(contactLines || '(none)');
  const lines = [
    `**Category:** ${value.category}`,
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
    return json(200, { ok: true, id: existing });
  }

  // Build the body before consuming daily quota: fences make the body up to
  // three times the reported text, so an oversized one must be rejected
  // instead of failing at the GitHub API after the quota was spent.
  const issue = {
    // Truncate by code point so a surrogate pair is never split.
    title: `[feedback] ${value.category}: ${Array.from(description.replace(/\s+/g, ' ')).slice(0, 80).join('')}`,
    body: buildIssueBody({ ...value, description, contact, diag_summary: diag }, ip, new Date()),
    labels: ['feedback'],
  };
  if (issue.body.length > MAX_ISSUE_BODY_CHARS) {
    return json(413, { ok: false, error: 'payload_too_large' });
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

  let ghResponse;
  try {
    ghResponse = await fetch(`https://api.github.com/repos/${repo}/issues`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        Accept: 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28',
        'Content-Type': 'application/json',
        'User-Agent': 'adblock-pro-feedback',
      },
      body: JSON.stringify(issue),
    });
  } catch {
    return json(502, { ok: false, error: 'github_unreachable' });
  }

  if (!ghResponse || !ghResponse.ok) {
    return json(502, { ok: false, error: 'github_rejected' });
  }

  const next = used + 1;
  await store.setSeq(dateKey, next);
  await store.setIpCount(dateKey, ipHash, ipUsed + 1);
  const receipt = `FB-${dateKey}-${String(next).padStart(4, '0')}`;
  await store.setDedup(dedupKey, receipt);
  // Never leak the private repo URL or Issue number back to the client.
  return json(200, { ok: true, id: receipt });
}

// --- Cloudflare entrypoint -------------------------------------------------
export async function handleFetch(request, env, _ctx) {
  const url = new URL(request.url);
  if (url.pathname === '/submit') {
    return handleSubmit(request, env);
  }
  if (url.pathname === '/' || url.pathname === '/health') {
    return json(200, { ok: true, service: 'adblock-pro-feedback' });
  }
  return json(404, { ok: false, error: 'not_found' });
}

export default { fetch: handleFetch };
