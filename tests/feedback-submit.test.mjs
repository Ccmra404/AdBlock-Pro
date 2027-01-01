import test from 'node:test';
import assert from 'node:assert/strict';
import {
  readFileSync, writeFileSync, mkdirSync, chmodSync, existsSync,
} from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath, nativePath } from './shell-fixture.mjs';

const feedbackSource = readFileSync(new URL('../scripts/feedback-submit.sh', import.meta.url), 'utf8');
const diagSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');
const b64 = value => Buffer.from(String(value), 'utf8').toString('base64');

const lastJson = text => {
  const line = String(text ?? '').trim().split(/\r?\n/).filter(Boolean).pop() || '';
  return JSON.parse(line);
};

function feedbackFixture(t) {
  const f = rootFixture(t);
  f.addBusybox('Magisk');
  const dir = f.dir;
  const runtime = dir; // feedback-submit resolves scripts/ from ABP_AGH_DIR.
  const scripts = path.join(dir, 'scripts');
  const bin = path.join(dir, 'mock-bin');
  const tmp = path.join(dir, 'tmp');
  const out = path.join(dir, 'out');
  const state = path.join(dir, 'state');
  const proc = path.join(dir, 'proc');
  mkdirSync(scripts, { recursive: true });
  mkdirSync(bin, { recursive: true });
  mkdirSync(tmp, { recursive: true });
  mkdirSync(out, { recursive: true });
  mkdirSync(state, { recursive: true });
  mkdirSync(proc, { recursive: true });
  mkdirSync(path.join(dir, 'bin', 'data'), { recursive: true });

  const entry = path.join(scripts, 'feedback-submit.sh');
  writeFileSync(entry, feedbackSource);
  const diagEntry = path.join(scripts, 'diag-export.sh');
  writeFileSync(diagEntry, diagSource);

  const secrets = {
    adminAuth: 'ADMINAUTH-SECRET-9f8e7d',
    aiKey: 'sk-fake-AIKEY-49f2-zz',
    querylog: 'QUERYLOG-LEAK.example.com',
    blacklist: 'BLACKLIST-LEAK.example.org',
    whitelist: 'WHITELIST-LEAK.example.net',
    ssid: 'HomeNet-Secret-42',
    token: 'fake-log-token-123',
  };

  const settings = path.join(dir, 'settings.conf');
  writeFileSync(settings, [
    '# fake settings for the feedback test',
    'enable_iptables=true',
    'block_ipv6_dns=false',
    'enable_ipv6_dns=false',
    'block_dot_853=off',
    'notice_enabled=on',
    'redir_port=5591',
    'ai_api_key=' + secrets.aiKey,
    'trusted_wifi_ssids="' + secrets.ssid + ',OtherNetwork"',
    'unknown_future_key=' + secrets.token,
    '',
  ].join('\n'));
  writeFileSync(path.join(dir, 'admin.auth'), 'admin:' + secrets.adminAuth + '\n');
  writeFileSync(path.join(dir, 'abp-dns.json'), '{"auth":"' + secrets.adminAuth + '"}\n');
  writeFileSync(path.join(dir, 'bin/data/querylog.json'), '{"qname":"' + secrets.querylog + '"}\n');
  writeFileSync(path.join(state, 'blacklist.txt'), secrets.blacklist + '\n');
  writeFileSync(path.join(state, 'whitelist.txt'), secrets.whitelist + '\n');
  writeFileSync(path.join(state, 'dns-takeover'), 'on\n');
  writeFileSync(path.join(dir, 'bin.log'), [
    'banner line',
    '2026-12-12 10:00:01 connected to Wi-Fi SSID: "' + secrets.ssid + '"',
    '2026-12-12 10:00:02 Authorization: Basic QWRtaW46QWRtaW5BVVRILVNFQ1JFVA==',
    '2026-12-12 10:00:03 ai_api_key=' + secrets.aiKey,
    '2026-12-12 10:00:04 token: ' + secrets.token,
    '',
  ].join('\n'));
  writeFileSync(path.join(dir, 'service.log'), 'service log without secrets\n');

  writeFileSync(path.join(scripts, 'iptables.sh'), [
    '#!/bin/sh',
    'case "$1" in',
    '  diagnose-ipv4) printf "diag_ipv4_iptables_backend=nf_tables\\n" ;;',
    '  diagnose-ipv6) printf "diag_ipv6_mode=disabled\\n" ;;',
    'esac',
    '',
  ].join('\n'));
  writeFileSync(path.join(scripts, 'network-diagnostics.sh'),
    '#!/bin/sh\nprintf "diag_private_dns=off\\ndiag_vpn=not_detected\\n"\n');

  const moduleProp = path.join(dir, 'module.prop');
  writeFileSync(moduleProp, 'id=bindhosts_personal\nversion=v0.15.0\nversionCode=77\n');

  const trace = path.join(dir, 'curl-args.txt');
  const bodyCopy = path.join(dir, 'curl-body.json');
  const response = path.join(dir, 'curl-response.json');
  const curl = path.join(bin, 'curl');
  writeFileSync(curl, `#!/bin/sh
printf '%s\\n' "$*" >> "$CURL_TRACE"
out=''
body=''
while [ $# -gt 0 ]; do
  case "$1" in
    --output) shift; out=\${1:-} ;;
    --data-binary) shift; body=\${1:-}; body=\${body#@} ;;
  esac
  shift
done
[ -z "$body" ] || cp "$body" "$CURL_BODY_COPY" 2>/dev/null || :
if [ "\${CURL_EXIT:-0}" != 0 ]; then exit "\${CURL_EXIT}"; fi
if [ -n "$out" ]; then
  if [ -n "\${CURL_RESPONSE:-}" ] && [ -r "$CURL_RESPONSE" ]; then cp "$CURL_RESPONSE" "$out"; else : > "$out"; fi
fi
printf '%s' "\${CURL_HTTP:-200}"
`);
  chmodSync(curl, 0o755);

  const baseEnv = extra => ({
    ...f.env('Magisk'),
    PATH: bin + path.delimiter + process.env.PATH,
    ABP_AGH_DIR: shellPath(runtime),
    ABP_FEEDBACK_URL: 'https://feedback.invalid/submit',
    ABP_FEEDBACK_TMP_DIR: shellPath(tmp),
    ABP_DIAG_TMP_DIR: shellPath(tmp),
    ABP_DIAG_OUT_DIR: shellPath(out),
    ABP_DIAG_ARCHIVER: 'tar',
    ABP_DIAG_NOW: '20261212-101112',
    ABP_PROC_ROOT: shellPath(proc),
    ABP_SETTINGS_FILE: shellPath(settings),
    ABP_STATE_DIR: shellPath(state),
    ABP_MODULE_PROP: shellPath(moduleProp),
    CURL: shellPath(curl),
    CURL_TRACE: shellPath(trace),
    CURL_BODY_COPY: shellPath(bodyCopy),
    CURL_RESPONSE: shellPath(response),
    ...extra,
  });

  return {
    dir, runtime, secrets, entry, diagEntry, out, response,
    settings: text => writeFileSync(settings, text),
    body: () => existsSync(bodyCopy) ? readFileSync(bodyCopy, 'utf8') : '',
    calls: () => existsSync(trace) ? readFileSync(trace, 'utf8').split('\n').filter(Boolean) : [],
    run(args = [], extra = {}, spawnOptions = {}) {
      return spawnSync('bash', [shellPath(entry), ...args], {
        encoding: 'utf8', timeout: 120000, env: baseEnv(extra), ...spawnOptions,
      });
    },
    runDiag(args = [], extra = {}) {
      return spawnSync('bash', [shellPath(diagEntry), ...args], {
        encoding: 'utf8', timeout: 120000, env: baseEnv(extra),
      });
    },
  };
}

function assertNoSecrets(text, secrets) {
  for (const [label, secret] of Object.entries(secrets)) {
    assert.ok(!text.includes(secret), `leaked ${label}`);
  }
}

// --------------------------------------------------- diag --summary ----

test('diag-export.sh --summary emits a bounded plain-text summary without secrets', t => {
  const f = feedbackFixture(t);
  const r = f.runDiag(['--summary']);
  assert.equal(r.status, 0, r.stderr);
  assert.ok(Buffer.byteLength(r.stdout, 'utf8') <= 24576, 'summary stays within 24 KB');
  assert.match(r.stdout, /module_version=v0\.15\.0/);
  assert.match(r.stdout, /module_version_code=77/);
  assert.match(r.stdout, /"engine":"abp-dns"/);
  assert.match(r.stdout, /diag_ipv4_iptables_backend=nf_tables/);
  // The WebUI promises "automatically attach sanitized logs": the summary must
  // really carry the redacted log tails and the triage sections.
  assert.match(r.stdout, /## 日志尾部（脱敏/);
  assert.match(r.stdout, /===== service.log \(last 25 lines\) =====/);
  assert.match(r.stdout, /===== bin.log \(last 30 lines\) =====/);
  assert.match(r.stdout, /### 进程与权限现场/);
  assert.match(r.stdout, /## 最近一次 WebUI 任务（脱敏）/);
  assert.match(r.stdout, /### 时区、策略与统计/);
  assert.match(r.stdout, /diagnostic_version=2/);
  assert.match(r.stdout, /redaction_status=pass/);
  assertNoSecrets(r.stdout, f.secrets);
  assert.doesNotMatch(r.stdout, /^admin\.auth$|querylog\.json|blacklist\.txt|whitelist\.txt/m,
    'forbidden file names stay out of the summary');
});

// ---------------------------------------------------------- preview ----

test('--preview prints the sanitized summary and never touches the network', t => {
  const f = feedbackFixture(t);
  const description = '打开 XX App 仍有开屏广告';
  const contact = '酷安 ID 12345';
  const r = f.run(['preview', '--kind', 'ad_leak', '--description', b64(description), '--contact', b64(contact), '--diag', '1']);
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /问题类型：广告漏拦/);
  assert.ok(r.stdout.includes(description));
  assert.ok(r.stdout.includes(contact));
  assert.match(r.stdout, /附带脱敏诊断摘要：是/);
  assert.match(r.stdout, /----- 脱敏诊断摘要 -----/);
  assert.match(r.stdout, /module_version=v0\.15\.0/);
  assert.match(r.stdout, /## 日志尾部（脱敏/);
  assertNoSecrets(r.stdout, f.secrets);
  assert.deepEqual(f.calls(), [], 'preview must not call curl');
});

test('--preview with --diag 0 omits the summary', t => {
  const f = feedbackFixture(t);
  const r = f.run(['preview', '--kind', 'other', '--description', b64('只是一条简短的反馈'), '--diag', '0']);
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /附带脱敏诊断摘要：否/);
  assert.doesNotMatch(r.stdout, /脱敏诊断摘要 -----/);
  assert.deepEqual(f.calls(), []);
});

// ----------------------------------------------------------- submit ----

test('submit posts JSON through bin/curl and returns the receipt id', t => {
  const f = feedbackFixture(t);
  writeFileSync(f.response, JSON.stringify({ ok: true, id: 'FB-20261212-AB12CD' }) + '\n');
  const description = '打开 XX App 仍有开屏广告';
  const contact = 'kept@example.invalid';
  const r = f.run(['submit', '--kind', 'ad_leak', '--description', b64(description), '--contact', b64(contact), '--diag', '1']);
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(lastJson(r.stdout), { ok: true, id: 'FB-20261212-AB12CD' });

  const calls = f.calls();
  assert.equal(calls.length, 1);
  const call = calls[0];
  for (const needle of [
    '--connect-timeout 8', '--max-time 15',
    '-H Content-Type: application/json', '-H X-ABP-Client: abp-feedback/1',
    '--data-binary @', 'https://feedback.invalid/submit',
  ]) {
    assert.ok(call.includes(needle), 'curl arg: ' + needle + ' in ' + call);
  }

  const body = JSON.parse(f.body());
  assert.equal(body.schema_version, 1);
  assert.equal(body.category, 'ad_leak');
  assert.equal(body.description, description);
  assert.equal(body.contact, contact);
  assert.equal(body.include_diag, true);
  assert.match(body.diag_summary, /module_version=v0\.15\.0/);
  assert.equal(body.kind, undefined, 'the retired kind field is gone');
  assert.equal(body.summary, undefined, 'the retired summary field is gone');
  assertNoSecrets(JSON.stringify(body), f.secrets);
  assert.ok(Buffer.byteLength(f.body(), 'utf8') <= 65536, 'payload stays within 64 KB');
});

test('payload strings with quotes, backslashes and newlines round-trip safely', t => {
  const f = feedbackFixture(t);
  writeFileSync(f.response, JSON.stringify({ ok: true, id: 'FB-20261212-ESCAPE' }) + '\n');
  const description = '引号"和\\反斜杠\n第二行 <script>alert(1)</script>';
  const contact = 'a"b\\c';
  const r = f.run(['submit', '--kind', 'other', '--description', b64(description), '--contact', b64(contact), '--diag', '0']);
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(lastJson(r.stdout), { ok: true, id: 'FB-20261212-ESCAPE' });
  const body = JSON.parse(f.body());
  assert.equal(body.description, description);
  assert.equal(body.contact, contact);
});

test('a carriage return inside the description keeps the payload valid JSON', t => {
  const f = feedbackFixture(t);
  writeFileSync(f.response, JSON.stringify({ ok: true, id: 'FB-20261212-CR01' }) + '\n');
  // A CR pasted from Windows lands mid-line, where the old escaper let it
  // through and the worker answered invalid_json.
  const description = 'first part\rsecond part with enough text';
  const r = f.run(['submit', '--kind', 'other', '--description', b64(description), '--diag', '0']);
  assert.equal(r.status, 0, r.stderr);
  assert.equal(JSON.parse(f.body()).description, description);
});

test('a carriage return inside the description keeps the payload valid JSON', t => {
  const f = feedbackFixture(t);
  writeFileSync(f.response, JSON.stringify({ ok: true, id: 'FB-20261212-CR01' }) + '\n');
  // A CR pasted from Windows lands mid-line, where the old escaper let it
  // through and the worker answered invalid_json.
  const description = 'first part\rsecond part with enough text';
  const r = f.run(['submit', '--kind', 'other', '--description', b64(description), '--diag', '0']);
  assert.equal(r.status, 0, r.stderr);
  assert.equal(JSON.parse(f.body()).description, description);
});

test('offline submit keeps the built payload and returns a clean error', t => {
  const f = feedbackFixture(t);
  const description = '断网时也要保留这段描述';
  const r = f.run(['submit', '--kind', 'network_conflict', '--description', b64(description), '--diag', '0'],
    { CURL_EXIT: '28' });
  assert.equal(r.status, 1);
  const reply = lastJson(r.stdout);
  assert.equal(reply.ok, false);
  assert.equal(reply.error, 'offline');
  assert.match(reply.message, /网络不可用或超时/);
  assert.ok(f.body().includes(description), 'the payload still carries the user description');
});

test('HTTP 429 is reported as rate_limited without clearing the request', t => {
  const f = feedbackFixture(t);
  writeFileSync(f.response, '{"ok":false,"error":"rate_limited"}\n');
  const r = f.run(['submit', '--kind', 'other', '--description', b64('请求过于频繁时的反馈'), '--diag', '1'],
    { CURL_HTTP: '429' });
  assert.equal(r.status, 1);
  const reply = lastJson(r.stdout);
  assert.equal(reply.ok, false);
  assert.equal(reply.error, 'rate_limited');
  assert.ok(f.body().includes('请求过于频繁时的反馈'));
});

test('submit refuses a payload above 64 KB before calling curl', t => {
  const f = feedbackFixture(t);
  const huge = 'a'.repeat(70000);
  // The base64 body travels on stdin: a 93 KB argument cannot be spawned on
  // Windows (ENAMETOOLONG), and very long reports would hit argv limits elsewhere.
  const r = f.run(['submit', '--kind', 'other', '--description', '-', '--diag', '1'], {}, { input: b64(huge) });
  assert.equal(r.status, 1);
  const reply = lastJson(r.stdout);
  assert.equal(reply.ok, false);
  assert.equal(reply.error, 'payload_too_large');
  assert.deepEqual(f.calls(), [], 'the oversized request must never reach the network');
});

test('a stdin description is decoded like an argv description', t => {
  const f = feedbackFixture(t);
  writeFileSync(f.response, JSON.stringify({ ok: true, id: 'FB-20261212-STDIN' }) + '\n');
  const description = '从标准输入传入的反馈内容';
  const r = f.run(['submit', '--kind', 'other', '--description', '-', '--diag', '0'], {}, { input: b64(description) });
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(lastJson(r.stdout), { ok: true, id: 'FB-20261212-STDIN' });
  assert.equal(JSON.parse(f.body()).description, description);
});

test('an undecodable stdin description is reported instead of sent', t => {
  const f = feedbackFixture(t);
  const r = f.run(['submit', '--kind', 'other', '--description', '-', '--diag', '0'], {}, { input: 'not-base64!!' });
  assert.equal(r.status, 1);
  assert.equal(lastJson(r.stdout).error, 'invalid_description');
  assert.deepEqual(f.calls(), [], 'a broken stdin body must never reach the network');
});

test('an undecodable stdin description is reported instead of sent', t => {
  const f = feedbackFixture(t);
  const r = f.run(['submit', '--kind', 'other', '--description', '-', '--diag', '0'], {}, { input: 'not-base64!!' });
  assert.equal(r.status, 1);
  assert.equal(lastJson(r.stdout).error, 'invalid_description');
  assert.deepEqual(f.calls(), [], 'a broken stdin body must never reach the network');
});

test('an empty stdin description is rejected before contacting the network', t => {
  const f = feedbackFixture(t);
  const r = f.run(['submit', '--kind', 'other', '--description', '-', '--diag', '0'], {}, { input: '' });
  assert.equal(r.status, 1);
  assert.equal(lastJson(r.stdout).error, 'description_too_short');
  assert.deepEqual(f.calls(), []);
});

test('an invalid kind or a too-short description is rejected early', t => {
  const f = feedbackFixture(t);
  const kind = f.run(['submit', '--kind', 'not-a-kind', '--description', b64('足够长的描述内容'), '--diag', '0']);
  assert.equal(kind.status, 2);

  const short = f.run(['submit', '--kind', 'other', '--description', b64('短'), '--diag', '0']);
  assert.equal(short.status, 1);
  assert.equal(lastJson(short.stdout).error, 'description_too_short');
  assert.deepEqual(f.calls(), []);
});

// ------------------------------------------------ local export fallback ----

test('export packages the description into a local diagnostic archive', t => {
  const f = feedbackFixture(t);
  const description = '没有网络时也要能导出这段描述';
  const contact = 'fallback@example.invalid';
  const r = f.run(['export', '--kind', 'other', '--description', b64(description), '--contact', b64(contact)]);
  assert.equal(r.status, 0, r.stderr);
  const reply = lastJson(r.stdout);
  assert.equal(reply.ok, true);
  assert.ok(existsSync(nativePath(reply.path)), 'archive exists: ' + reply.path);
  assert.match(path.basename(reply.path), /^adblock-pro-diag-20261212-101112(-\d+)?\.tar\.gz$/);

  const listing = spawnSync('tar', ['-tzf', shellPath(reply.path)], { encoding: 'utf8' });
  assert.equal(listing.status, 0, listing.stderr);
  assert.match(listing.stdout, /user-note\.txt/);
  const note = spawnSync('tar', ['-xOzf', shellPath(reply.path), './user-note.txt'], { encoding: 'utf8' });
  assert.equal(note.status, 0, note.stderr);
  assert.ok(note.stdout.includes(description));
  assert.ok(note.stdout.includes(contact));
});

test('submit preserves reply_token when present, and status / reply talk to worker cleanly', t => {
  const f = feedbackFixture(t);
  const tok = `v1.42.${'a'.repeat(32)}`;
  writeFileSync(f.response, JSON.stringify({ ok: true, id: 'FB-20261212-0001', reply_token: tok }) + '\n');
  const sub = f.run(['submit', '--kind', 'other', '--description', b64('测试保留 reply_token'), '--diag', '0']);
  assert.equal(sub.status, 0, sub.stderr);
  assert.deepEqual(lastJson(sub.stdout), { ok: true, id: 'FB-20261212-0001', reply_token: tok });

  writeFileSync(f.response, JSON.stringify({
    ok: true,
    id: 'FB-20261212-0001',
    issue_state: 'open',
    remaining_followups: 4,
    replies: [{ id: 1, role: 'dev', body: '已修复', created_at: '2026-12-12T00:00:00Z' }],
  }) + '\n');
  const st = f.run(['status', '--id', 'FB-20261212-0001', '--token', tok]);
  assert.equal(st.status, 0, st.stderr);
  assert.equal(lastJson(st.stdout).replies[0].body, '已修复');
  assert.ok(f.calls().at(-1).includes(`https://feedback.invalid/status?id=FB-20261212-0001&token=${tok}`));

  writeFileSync(f.response, JSON.stringify({ ok: true, id: 'FB-20261212-0001', remaining_followups: 3 }) + '\n');
  const rp = f.run(['reply', '--id', 'FB-20261212-0001', '--token', tok, '--description', b64('补充日志已验证')]);
  assert.equal(rp.status, 0, rp.stderr);
  assert.equal(lastJson(rp.stdout).remaining_followups, 3);
  assert.deepEqual(JSON.parse(f.body()), { id: 'FB-20261212-0001', token: tok, message: '补充日志已验证' });
});
