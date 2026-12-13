import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, existsSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath, nativePath } from './shell-fixture.mjs';

// The diagnostic bundle must keep the log structure but never leak what the
// user browsed or the subscription token embedded in a filter URL.
const diagSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');

const SAMPLES = {
  qname: 'private-browsing-site.example',
  otherDomain: 'another-private-host.example',
  token: 'SUB-TOKEN-9f8e7d',
  password: 'hunter2pass',
  host: 'sub.secret-provider.example',
};

function fixture(t) {
  const f = rootFixture(t);
  f.addBusybox('Magisk');
  const dir = f.dir;
  const scripts = path.join(dir, 'scripts');
  const tmp = path.join(dir, 'tmp');
  const out = path.join(dir, 'out');
  const proc = path.join(dir, 'proc');
  const state = path.join(dir, 'state');
  for (const p of [scripts, tmp, out, proc, state, path.join(dir, 'bin', 'data')]) mkdirSync(p, { recursive: true });
  writeFileSync(path.join(scripts, 'diag-export.sh'), diagSource);
  writeFileSync(path.join(dir, 'settings.conf'), 'enable_iptables=true\ntrusted_wifi_ssids="HomeNet"\n');
  writeFileSync(path.join(dir, 'module.prop'), 'id=bindhosts_personal\nversion=v0.15.0\nversionCode=65\n');
  writeFileSync(path.join(dir, 'bin.log'), [
    '2026-12-12 10:00:05 blocked qname=' + SAMPLES.qname + ' type=A rule="||ads.example^" list=10007 cname=',
    '2026-12-12 10:00:06 fetcher: download https://' + SAMPLES.host + '/api/v1/client/subscribe?token=' + SAMPLES.token + ': unexpected status 502',
    '2026-12-12 10:00:07 fetcher: download https://user:' + SAMPLES.password + '@cdn.example/file.txt failed',
    '2026-12-12 10:00:08 resolved domain=' + SAMPLES.otherDomain + ' status=ok',
    '2026-12-12 10:00:09 engine started listen=127.0.0.1:5591',
    '2026-12-12 10:00:10 fetch https://lists.example/filters/ads.txt ok',
    '2026-12-12 10:00:11 subscription_url=https://node.example/api/v1/client/tokenabc failed',
    '2026-12-12 10:00:12 rule_source_url=https://src.example/rules/ads.txt timeout',
    '2026-12-12 10:00:13 mirrored registry https://lists.example/registry/ads.txt ok',
    '',
  ].join('\n'));
  writeFileSync(path.join(dir, 'service.log'), 'service started\n');

  const env = extra => ({
    ...f.env('Magisk'),
    ABP_AGH_DIR: shellPath(dir),
    ABP_DIAG_TMP_DIR: shellPath(tmp),
    ABP_DIAG_OUT_DIR: shellPath(out),
    ABP_DIAG_ARCHIVER: 'tar',
    ABP_DIAG_NOW: '20261212-101112',
    ABP_PROC_ROOT: shellPath(proc),
    ABP_SETTINGS_FILE: shellPath(path.join(dir, 'settings.conf')),
    ABP_STATE_DIR: shellPath(state),
    ABP_MODULE_PROP: shellPath(path.join(dir, 'module.prop')),
    ...extra,
  });
  return {
    dir, out,
    run(args = [], extra = {}) {
      return spawnSync('bash', [shellPath(path.join(scripts, 'diag-export.sh')), ...args],
        { encoding: 'utf8', timeout: 120000, env: env(extra) });
    },
    archiveOf(stdout) {
      const line = String(stdout || '').trim().split(/\r?\n/).filter(Boolean).pop() || '';
      return { path: line, native: nativePath(line) };
    },
  };
}

const member = archive => spawnSync('tar', ['-xOzf', archive], { encoding: 'utf8' });

test('log tails keep their structure while domains and subscription tokens are removed', t => {
  const f = fixture(t);
  const r = f.run();
  assert.equal(r.status, 0, r.stderr);
  const archive = f.archiveOf(r.stdout);
  assert.ok(existsSync(archive.native), 'archive exists: ' + archive.path);

  const dump = member(archive.path);
  assert.equal(dump.status, 0, dump.stderr);
  const text = dump.stdout;

  assert.ok(text.includes('qname=[redacted] type=A'), 'the label and the matched rule stay readable');
  assert.ok(text.includes('https://[redacted-host]/[redacted-path]'), 'a sensitive URL keeps only its scheme');
  assert.ok(!text.includes(SAMPLES.host), 'the per-user subscription host is gone');
  assert.ok(!text.includes('cdn.example'), 'a URL with embedded credentials is fully stripped');
  assert.ok(text.includes('domain=[redacted] status=ok'), 'the domain label keeps its shape');
  assert.ok(text.includes('engine started listen=127.0.0.1:5591'), 'unrelated diagnostics are untouched');
  assert.ok(text.includes('fetch https://lists.example/filters/ads.txt ok'),
    'a public list URL keeps its path: support still sees which resource failed');
  assert.ok(text.includes('subscription_url=https://[redacted-host]/[redacted-path]'),
    'an explicit subscription field loses host and path even without a query string');
  assert.ok(text.includes('rule_source_url=https://[redacted-host]/[redacted-path]'),
    'an explicit rule-source field is redacted');
  assert.ok(text.includes('mirrored registry https://lists.example/registry/ads.txt ok'),
    'a broad word such as registry must not trigger redaction (D7)');
  assert.ok(!text.includes('tokenabc'), 'the subscription path token never survives');

  const leaked = {
    qname: SAMPLES.qname, otherDomain: SAMPLES.otherDomain, token: SAMPLES.token,
    password: SAMPLES.password, host: SAMPLES.host,
  };
  for (const [label, secret] of Object.entries(leaked)) {
    assert.ok(!text.includes(secret), 'the bundle leaks ' + label);
  }
  assert.ok(!text.includes('?token='), 'no subscription query string survives');
});

test('the pre-flight scan aborts the export when a qname slips past redaction', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted.txt');
  writeFileSync(extra, 'blocked qname=leaked-host.example type=A\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /qname-value/);
});

test('the pre-flight scan aborts the export when a domain label slips past redaction', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted-domain.txt');
  writeFileSync(extra, 'resolved domain=leaked-host.example status=ok\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /domain-value/);
});

test('the pre-flight scan aborts the export when a domain label slips past redaction', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted-domain.txt');
  writeFileSync(extra, 'resolved domain=leaked-host.example status=ok\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /domain-value/);
});

test('the pre-flight scan aborts the export when a subscription field keeps its host', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted-sub.txt');
  writeFileSync(extra, 'subscription_url=https://node.example/api/v1/client/abc timeout\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /subscription-url/);
});

test('the pre-flight scan aborts the export when a URL query slips past redaction', t => {
  const f = fixture(t);
  const extra = path.join(f.dir, 'unredacted-url.txt');
  writeFileSync(extra, 'fetcher: download https://node.example/sub?id=12345\n');
  const r = f.run([], { ABP_DIAG_EXTRA_TEXT: shellPath(extra) });
  assert.equal(r.status, 3, r.stderr);
  assert.match(r.stderr, /url-query/);
});
