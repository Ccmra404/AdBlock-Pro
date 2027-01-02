import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { shellPath } from './shell-fixture.mjs';

const rawScript = readFileSync(new URL('../scripts/iptables.sh', import.meta.url), 'utf8');

function setupFixture(t, { settings = '', failBootstrap = false, failOuterSync = false } = {}) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-reconcile-outer-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const bin = path.join(dir, 'bin');
  const state = path.join(dir, 'state');
  mkdirSync(bin, { recursive: true });
  mkdirSync(state, { recursive: true });

  const settingsFile = path.join(dir, 'settings.conf');
  writeFileSync(
    settingsFile,
    `adg_user=root\nadg_group=net_raw\nredir_port=5591\nenable_ipv6_dns=false\nblock_ipv6_dns=false\nblock_dot_853=off\nblock_httpdns=off\nblock_doh=off\n${settings}\n`,
  );
  const bb = path.join(bin, 'bb');
  writeFileSync(bb, '#!/bin/sh\nexec "$@"\n');
  chmodSync(bb, 0o755);
  const baseFile = path.join(dir, 'base.sh');
  writeFileSync(baseFile, `BB='${shellPath(bb)}'\nlog() { :; }\n`);

  const logFile = path.join(dir, 'bootstrap.log');
  const mockBootstrap = path.join(bin, 'adblock-bootstrap');
  const exitLogic = failBootstrap
    ? 'exit 1\n'
    : failOuterSync
      ? 'case "$*" in *"--mode outer-sync"*) exit 1 ;; esac\nexit 0\n'
      : 'exit 0\n';
  writeFileSync(
    mockBootstrap,
    `#!/bin/sh\nprintf '%s\\n' "$*" >> '${shellPath(logFile)}'\n${exitLogic}`,
  );
  chmodSync(mockBootstrap, 0o755);

  const mockIpt = path.join(bin, 'iptables');
  writeFileSync(mockIpt, '#!/bin/sh\ncase "$*" in *" -S PREROUTING"*) echo "-P PREROUTING ACCEPT"; exit 0 ;; *" -S OUTPUT"*) echo "-P OUTPUT ACCEPT"; exit 0 ;; *" -D "*|*" -L ADGUARD_HOTSPOT_DNS"*) exit 1 ;; esac\nexit 0\n');
  chmodSync(mockIpt, 0o755);
  const mockIp6t = path.join(bin, 'ip6tables');
  writeFileSync(mockIp6t, '#!/bin/sh\ncase "$*" in *" -S PREROUTING"*) echo "-P PREROUTING ACCEPT"; exit 0 ;; *" -S OUTPUT"*) echo "-P OUTPUT ACCEPT"; exit 0 ;; *" -D "*|*" -L ADGUARD_TPROXY_DNS6"*) exit 1 ;; esac\nexit 0\n');
  chmodSync(mockIp6t, 0o755);
  const mockIp = path.join(bin, 'ip');
  writeFileSync(mockIp, '#!/bin/sh\nexit 0\n');
  chmodSync(mockIp, 0o755);

  const patched = rawScript
    .replace('. /data/adb/adblockpro/settings.conf', `. '${shellPath(settingsFile)}'`)
    .replace('. /data/adb/adblockpro/scripts/base.sh', `. '${shellPath(baseFile)}'`);
  const scriptPath = path.join(dir, 'iptables.sh');
  writeFileSync(scriptPath, patched);
  chmodSync(scriptPath, 0o755);

  const run = arg => spawnSync('sh', [shellPath(scriptPath), arg], {
    encoding: 'utf8',
    env: {
      ...process.env,
      PATH: `${bin}${path.delimiter}${process.env.PATH || ''}`,
      ABP_BOOTSTRAP_BIN: shellPath(mockBootstrap),
      ABP_STATE_DIR: shellPath(state),
      ABP_APP_EXCLUSIONS: shellPath(path.join(state, 'missing-exclusions.txt')),
    },
  });

  return { run, logFile };
}

test('iptables.sh batches DoT, HTTPDNS, and DoH via outer-sync and falls back per-chain on failure', t => {
  const f = setupFixture(t, {
    settings: 'enable_ipv6_dns=true\nblock_ipv6_dns=true\nblock_dot_853=on\nblock_httpdns=on\nblock_doh=on',
  });
  let r = f.run('enable');
  assert.equal(r.status, 0, r.stderr);
  const enableLog = readFileSync(f.logFile, 'utf8');
  assert.match(enableLog, /net-reconcile --mode redirect /);
  assert.match(enableLog, /net-reconcile --mode ipv6-redirect-off /);
  assert.match(enableLog, /net-reconcile --mode ipv6-block /);
  assert.match(enableLog, /net-reconcile --mode outer-sync --dot on --httpdns on --doh on .*--ipv6-filter/);

  r = f.run('disable');
  assert.equal(r.status, 0, r.stderr);
  const fullLog = readFileSync(f.logFile, 'utf8');
  assert.match(fullLog, /net-reconcile --mode off /);
  assert.match(fullLog, /net-reconcile --mode ipv6-block-off /);
  assert.match(fullLog, /net-reconcile --mode outer-sync --dot off --httpdns off --doh off .*--ipv6-filter/);

  const fb = setupFixture(t, {
    settings: 'enable_ipv6_dns=true\nblock_ipv6_dns=true\nblock_dot_853=on\nblock_httpdns=on\nblock_doh=on',
    failOuterSync: true,
  });
  r = fb.run('enable');
  assert.equal(r.status, 0, r.stderr);
  const fbEnableLog = readFileSync(fb.logFile, 'utf8');
  assert.match(fbEnableLog, /net-reconcile --mode dot-on .*--ipv6-filter/);
  assert.match(fbEnableLog, /net-reconcile --mode httpdns-on .*--target-ipv4 203\.107\.1\.1.*--ipv6-filter.*--target-ipv6 2400:3200::1/);
  assert.match(fbEnableLog, /net-reconcile --mode doh-on .*--target-ipv4 223\.5\.5\.5.*--ipv6-filter.*--target-ipv6 2606:4700:4700::1111/);

  r = fb.run('disable');
  assert.equal(r.status, 0, r.stderr);
  const fbFullLog = readFileSync(fb.logFile, 'utf8');
  assert.match(fbFullLog, /net-reconcile --mode dot-off .*--ipv6-filter/);
  assert.match(fbFullLog, /net-reconcile --mode httpdns-off .*--ipv6-filter/);
  assert.match(fbFullLog, /net-reconcile --mode doh-off .*--ipv6-filter/);
});
