import test from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';

const diagScript = new URL('../scripts/diag-export.sh', import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1');

test('diag-export --summary aggregates upstream_health and duplicate_rules without leaking private DoH URLs or IPv6 brackets', (t) => {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-diag-uh-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const agh = path.join(dir, 'agh');
  const state = path.join(dir, 'state');
  const mod = path.join(dir, 'mod');
  const bin = path.join(dir, 'bin');
  for (const p of [agh, path.join(agh, 'bin'), path.join(agh, 'run'), path.join(agh, 'scripts'), state, mod, bin]) {
    mkdirSync(p, { recursive: true });
  }
  writeFileSync(path.join(mod, 'module.prop'), 'version=v0.15.6\nversionCode=71\n');
  writeFileSync(path.join(agh, 'settings.conf'), 'enable_ipv6_dns=false\n');

  // Mock a Unix domain socket path? BusyBox/sh `[ -S "$sdk_sock" ]` requires a real socket,
  // so create a short-lived local Unix domain socket if supported or test via node net.createServer.
  const sockPath = path.join(dir, 'abp.sock');
  const mockCurl = path.join(bin, 'curl');
  const statusJson = JSON.stringify({
    display_name: 'AdBlockPro DNS',
    duplicate_rules: 21,
    upstream_health: [
      { server: 'https://secret.nextdns.io/abc123?token=topsecret999', avg_ms: 18, successes: 40, failures: 0, penalized: false },
      { server: 'tls://[2400:3200::1]:853', avg_ms: 410, successes: 2, failures: 5, penalized: true },
    ],
  });
  const statsJson = JSON.stringify({ unblocked_sdk_counts: { umeng: 12 } });
  writeFileSync(mockCurl, `#!/bin/sh
case "$*" in
  *"/control/stats"*) printf '%s' '${statsJson}' ;;
  *"/api/v1/status"*) printf '%s' '${statusJson}' ;;
  *) exit 22 ;;
esac
`);
  chmodSync(mockCurl, 0o755);

  // Create a real Unix socket so `[ -S "$sdk_sock" ]` evaluates true on POSIX/Git-Bash/Linux.
  // If the host OS cannot bind Unix sockets in temp dir (rare Windows cases), verify the awk
  // parser logic directly as a fallback while Linux CI exercises the full diag-export.sh run.
  const server = net.createServer();
  return new Promise((resolve, reject) => {
    server.once('error', () => {
      // Fallback for Windows hosts without AF_UNIX `[ -S ]` support in MSYS2:
      // exercise the exact awk block extracted from scripts/diag-export.sh.
      const src = readFileSync(diagScript, 'utf8');
      const m = src.match(/st_parsed=\$\(printf '%s' "\$st_raw" \| "\$BB" awk '([\s\S]*?)' 2>\/dev\/null\)/);
      assert.ok(m, 'upstream_health awk extractor not found');
      const r = spawnSync('awk', [m[1]], { input: statusJson, encoding: 'utf8' });
      assert.equal(r.status, 0, r.stderr);
      assert.equal(r.stdout.trim(), '21 total:2,penalized:1,min_ms:18,max_ms:410,failures:5');
      assert.ok(!r.stdout.includes('nextdns'));
      assert.ok(!r.stdout.includes('topsecret999'));
      assert.ok(!r.stdout.includes('2400:3200'));
      resolve();
    });
    server.listen(sockPath, () => {
      t.after(() => server.close());
      const res = spawnSync('sh', [shellPath(diagScript), '--summary'], {
        encoding: 'utf8',
        timeout: 15_000,
        env: {
          ...process.env,
          ABP_AGH_DIR: shellPath(agh),
          ABP_STATE_DIR: shellPath(state),
          ABP_MODULE_DIR: shellPath(mod),
          ABP_CONTROL_SOCK: shellPath(sockPath),
          ABP_CURL: shellPath(mockCurl),
        },
      });
      try {
        assert.equal(res.status, 0, res.stderr);
        assert.ok(res.stdout.includes('duplicate_rules_count=21'), res.stdout);
        assert.ok(
          res.stdout.includes('upstream_health_summary=total:2,penalized:1,min_ms:18,max_ms:410,failures:5'),
          res.stdout,
        );
        assert.ok(!res.stdout.includes('nextdns'), 'private DoH host leaked');
        assert.ok(!res.stdout.includes('topsecret999'), 'private DoH token leaked');
        assert.ok(!res.stdout.includes('2400:3200'), 'IPv6 upstream address leaked');
        resolve();
      } catch (err) {
        reject(err);
      }
    });
  });
});
