import test from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import { readFileSync, writeFileSync, mkdirSync, chmodSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const diagSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');

test('diag-export --summary aggregates upstream_health and duplicate_rules without leaking private DoH URLs or IPv6 brackets', (t) => {
  // Android BusyBox awk (strict POSIX ERE) treats backslash literally inside [...].
  assert.ok(!diagSource.includes('[^\\]]'), 'diag-export.sh must use POSIX [^]] instead of GNU [^\\]]');
  const f = rootFixture(t);
  f.addBusybox('Magisk');
  const dir = f.dir;
  const scripts = path.join(dir, 'scripts');
  const tmp = path.join(dir, 'tmp');
  const out = path.join(dir, 'out');
  const proc = path.join(dir, 'proc');
  const state = path.join(dir, 'state');
  const bin = path.join(dir, 'bin');
  for (const p of [scripts, tmp, out, proc, state, bin]) mkdirSync(p, { recursive: true });
  const diagPath = path.join(scripts, 'diag-export.sh');
  writeFileSync(diagPath, diagSource);
  writeFileSync(path.join(dir, 'settings.conf'), 'enable_ipv6_dns=false\n');
  writeFileSync(path.join(dir, 'module.prop'), 'id=bindhosts_personal\nversion=v0.15.6\nversionCode=71\n');
  writeFileSync(path.join(dir, 'service.log'), 'service started\n');

  const statusJson = JSON.stringify({
    display_name: 'AdBlockPro DNS',
    duplicate_rules: 21,
    upstream_health: [
      { server: 'https://secret.nextdns.io/abc123?token=topsecret999', avg_ms: 18, successes: 40, failures: 0, penalized: false },
      { server: 'tls://[2400:3200::1]:853', avg_ms: 410, successes: 2, failures: 5, penalized: true },
    ],
  });
  const statsJson = JSON.stringify({
    unblocked_sdk_counts: { umeng: 12 },
    retry_storms: [
      { uid: 10201, domain: 'secret-storm.private.example', count: 240, window_seconds: 60 },
      { uid: 10202, domain: 'another-storm.private.example', count: 120, window_seconds: 60 },
    ],
  });
  const appRulesJson = JSON.stringify({
    app_rules: {
      '10201': ['@@||private-app-allow.example^'],
      '10202': ['||private-app-block.example^', '@@||second.example^'],
    },
    app_rule_packages: {
      '10201': '0:com.private.secretapp',
    },
  });
  const mockCurl = path.join(bin, 'curl');
  writeFileSync(mockCurl, `#!/bin/sh
case "$*" in
  *"/control/stats"*) printf '%s' '${statsJson}' ;;
  *"/api/v1/status"*) printf '%s' '${statusJson}' ;;
  *"/api/v1/filtering/app_rules"*) printf '%s' '${appRulesJson}' ;;
  *) exit 22 ;;
esac
`);
  chmodSync(mockCurl, 0o755);

  const sockPath = path.join(dir, 'abp.sock');
  const server = net.createServer();
  return new Promise((resolve, reject) => {
    server.once('error', () => {
      // Fallback for Windows hosts without AF_UNIX `[ -S ]` support in MSYS2:
      // exercise the exact awk block extracted from scripts/diag-export.sh.
      const m = diagSource.match(/st_parsed=\$\(printf '%s' "\$st_raw" \| "\$BB" awk '([\s\S]*?)' 2>\/dev\/null\)/);
      assert.ok(m, 'upstream_health awk extractor not found');
      const r = spawnSync('awk', [m[1]], { input: statusJson, encoding: 'utf8' });
      assert.equal(r.status, 0, r.stderr);
      assert.equal(r.stdout.trim(), '21 total:2,penalized:1,min_ms:18,max_ms:410,failures:5');
      assert.ok(!r.stdout.includes('nextdns'));
      assert.ok(!r.stdout.includes('topsecret999'));
      assert.ok(!r.stdout.includes('2400:3200'));
      const rsMatch = diagSource.match(/rs_parsed=\$\(printf '%s' "\$sdk_raw" \| "\$BB" awk '([\s\S]*?)' 2>\/dev\/null\)/);
      assert.ok(rsMatch, 'retry_storms_count awk extractor not found');
      const rsRes = spawnSync('awk', [rsMatch[1]], { input: statsJson, encoding: 'utf8' });
      assert.equal(rsRes.status, 0, rsRes.stderr);
      assert.equal(rsRes.stdout.trim(), '2');
      assert.ok(!rsRes.stdout.includes('secret-storm'));
      const arMatch = diagSource.match(/ar_parsed=\$\(printf '%s' "\$ar_raw" \| "\$BB" awk '([\s\S]*?)' 2>\/dev\/null\)/);
      assert.ok(arMatch, 'app_rules_uid_count awk extractor not found');
      const arRes = spawnSync('awk', [arMatch[1]], { input: appRulesJson, encoding: 'utf8' });
      assert.equal(arRes.status, 0, arRes.stderr);
      assert.equal(arRes.stdout.trim(), '2');
      assert.ok(!arRes.stdout.includes('private-app-allow'));
      assert.ok(!arRes.stdout.includes('com.private.secretapp'));
      resolve();
    });
    server.listen(sockPath, () => {
      t.after(() => server.close());
      const res = spawnSync('sh', [shellPath(diagPath), '--summary'], {
        encoding: 'utf8',
        timeout: 15_000,
        env: {
          ...f.env('Magisk'),
          ABP_AGH_DIR: shellPath(dir),
          ABP_DIAG_TMP_DIR: shellPath(tmp),
          ABP_DIAG_OUT_DIR: shellPath(out),
          ABP_DIAG_ARCHIVER: 'tar',
          ABP_DIAG_NOW: '20261225-120000',
          ABP_PROC_ROOT: shellPath(proc),
          ABP_SETTINGS_FILE: shellPath(path.join(dir, 'settings.conf')),
          ABP_STATE_DIR: shellPath(state),
          ABP_MODULE_DIR: shellPath(dir),
          ABP_CONTROL_SOCK: shellPath(sockPath),
          ABP_CURL: shellPath(mockCurl),
        },
      });
      try {
        assert.equal(res.status, 0, res.stderr);
        assert.ok(res.stdout.includes('duplicate_rules_count=21'), res.stdout);
        assert.ok(res.stdout.includes('retry_storms_count=2'), res.stdout);
        assert.ok(res.stdout.includes('app_rules_uid_count=2'), res.stdout);
        assert.ok(
          res.stdout.includes('upstream_health_summary=total:2,penalized:1,min_ms:18,max_ms:410,failures:5'),
          res.stdout,
        );
        assert.ok(!res.stdout.includes('nextdns'), 'private DoH host leaked');
        assert.ok(!res.stdout.includes('topsecret999'), 'private DoH token leaked');
        assert.ok(!res.stdout.includes('2400:3200'), 'IPv6 upstream address leaked');
        assert.ok(!res.stdout.includes('secret-storm'), 'retry storm domain leaked');
        assert.ok(!res.stdout.includes('private-app-allow'), 'app rule domain leaked');
        assert.ok(!res.stdout.includes('com.private.secretapp'), 'app rule package leaked');
        resolve();
      } catch (err) {
        reject(err);
      }
    });
  });
});
