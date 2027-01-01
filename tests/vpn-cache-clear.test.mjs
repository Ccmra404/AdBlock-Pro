import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';

// When a VPN/network outage ends and DNS takeover resumes, the resolver is
// asked for a silent cache clear. It must be best effort: a missing credential,
// curl or control API may never block the restoration.
const source = readFileSync(new URL('../scripts/vpn-compat.sh', import.meta.url), 'utf8');
const helperSource = source.slice(
  source.indexOf('silent_cache_clear() {'),
  source.indexOf('\ndns_listener_ready() {'),
);

function fixture(t, { auth = 'admin:password\n', curl = true } = {}) {
  const root = mkdtempSync(path.join(tmpdir(), 'abp-vpn-cache-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const agh = path.join(root, 'agh');
  mkdirSync(path.join(agh, 'bin'), { recursive: true });
  if (auth !== null) writeFileSync(path.join(agh, 'admin.auth'), auth);

  const calls = path.join(root, 'curl-calls.txt');
  const fakeCurl = path.join(agh, 'bin/curl');
  if (curl) {
    writeFileSync(fakeCurl, `#!/bin/sh
printf '%s\\n' "$*" >> "$CURL_CALLS"
exit "\${CURL_EXIT:-0}"
`);
    chmodSync(fakeCurl, 0o755);
  }

  const script = path.join(root, 'clear.sh');
  writeFileSync(script, `#!/bin/sh
AGH_DIR=${shellPath(agh)}
${helperSource}
silent_cache_clear
echo "rc=$?"
`);

  function run(env = {}) {
    // An absolute shell path keeps spawn working even when a test overrides
    // PATH to hide curl from the script.
    const shell = existsSync('/bin/bash') ? '/bin/bash' : 'bash';
    return spawnSync(shell, [script], {
      encoding: 'utf8', timeout: 10000,
      env: { ...process.env, CURL_CALLS: calls, ...env },
    });
  }
  const read = file => (existsSync(file) ? readFileSync(file, 'utf8') : '');
  return { run, calls: () => read(calls), curlPath: fakeCurl };
}

test('a resumed takeover posts a silent cache clear to the local control API', t => {
  const f = fixture(t);
  const result = f.run({ CURL: shellPath(f.curlPath) });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout.trim(), 'rc=0');
  const call = f.calls();
  assert.match(call, /-X POST/);
  assert.match(call, /--data-binary \{\}/);
  assert.match(call, /--user admin:password/);
  assert.match(call, /http:\/\/127\.0\.0\.1:3000\/control\/cache_clear/);
});

test('a failing control API never blocks the takeover', t => {
  const f = fixture(t);
  const result = f.run({ CURL: shellPath(f.curlPath), CURL_EXIT: '22' });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout.trim(), 'rc=0');
});

test('missing credentials or curl skip the cache clear silently', t => {
  const noAuth = fixture(t, { auth: null });
  const noAuthResult = noAuth.run({ CURL: shellPath(noAuth.curlPath) });
  assert.equal(noAuthResult.status, 0, noAuthResult.stderr);
  assert.equal(noAuthResult.stdout.trim(), 'rc=0');
  assert.equal(noAuth.calls(), '');

  const noCurl = fixture(t, { curl: false });
  const noCurlResult = noCurl.run({ PATH: shellPath(path.dirname(noCurl.curlPath)), CURL: '' });
  assert.equal(noCurlResult.status, 0, noCurlResult.stderr);
  assert.equal(noCurlResult.stdout.trim(), 'rc=0');
});

test('apply_redirect preserves warm cache on clean start while clearing on VPN/Wi-Fi resume', () => {
  const applyStart = source.indexOf('apply_redirect() {');
  const applyEnd = source.indexOf('\nstart_guard() {', applyStart);
  assert.ok(applyStart > 0 && applyEnd > applyStart);
  const body = source.slice(applyStart, applyEnd);
  assert.match(body, /\[\s*"\$\{1:-\}"\s*=\s*start\s*\]\s*\|\|\s*silent_cache_clear/);
  assert.match(source, /start-redirect\)\s*apply_redirect start\s*;;/);
});
