import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, chmodSync, mkdtempSync, mkdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';

const settingsConf = readFileSync(new URL('../settings.conf', import.meta.url), 'utf8');
const bindhostsSource = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const webuiConfigSource = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8');
const webuiJobSource = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');

function bindhostsFixture(t, { settingsText = settingsConf, redirected = false } = {}) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-ipv6-bh-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const modDir = path.join(dir, 'mod');
  const aghDir = path.join(dir, 'agh');
  const stateDir = path.join(dir, 'state');
  mkdirSync(path.join(modDir, 'scripts'), { recursive: true });
  mkdirSync(path.join(aghDir, 'scripts'), { recursive: true });
  mkdirSync(path.join(aghDir, 'bin'), { recursive: true });
  mkdirSync(stateDir, { recursive: true });

  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\ncase "$1" in sh) shift; exec bash "$@" ;; *) exec "$@" ;; esac\n');
  chmodSync(busybox, 0o755);
  writeFileSync(path.join(modDir, 'scripts/compat.sh'), `BB="${shellPath(busybox)}"\n`);
  writeFileSync(path.join(modDir, 'module.prop'), 'version=v3-test\nversionCode=1\n');
  writeFileSync(path.join(aghDir, 'settings.conf'), settingsText);
  writeFileSync(path.join(aghDir, 'scripts/memory.sh'), '#!/bin/sh\nexit 0\n');
  chmodSync(path.join(aghDir, 'scripts/memory.sh'), 0o755);

  const iptLog = path.join(dir, 'iptables-calls.log');
  writeFileSync(path.join(aghDir, 'scripts/iptables.sh'), [
    '#!/bin/sh',
    `printf '%s\\n' "$*" >> "${shellPath(iptLog)}"`,
    'if [ "$1" = status-ipv4 ]; then',
    redirected ? '  echo present; exit 0' : '  echo absent; exit 1',
    'fi',
    'if [ "$1" = sni-capable ]; then exit 1; fi',
    'exit 0',
  ].join('\n') + '\n');
  chmodSync(path.join(aghDir, 'scripts/iptables.sh'), 0o755);

  const patched = bindhostsSource
    .replace('AGH=/data/adb/adblockpro', `AGH=${shellPath(aghDir)}`)
    .replace('STATE=/data/adb/bindhosts_personal', `STATE=${shellPath(stateDir)}`);
  const bhPath = path.join(modDir, 'bindhosts.sh');
  writeFileSync(bhPath, patched);
  chmodSync(bhPath, 0o755);

  return {
    run: (...args) => spawnSync('bash', [shellPath(bhPath), ...args], {
      encoding: 'utf8',
      env: { ...process.env, ABP_ASH_REEXEC: '1' },
    }),
    readSettings: () => readFileSync(path.join(aghDir, 'settings.conf'), 'utf8'),
    iptCalls: () => {
      try { return readFileSync(iptLog, 'utf8').trim().split('\n').filter(Boolean); }
      catch { return []; }
    },
  };
}

test('bindhosts.sh --set-ipv6-dns validates input, persists atomically, and reapplies when redirected', t => {
  const inactive = bindhostsFixture(t, { redirected: false });
  const bad = inactive.run('--set-ipv6-dns', 'invalid');
  assert.notEqual(bad.status, 0);
  assert.match(inactive.readSettings(), /^enable_ipv6_dns=false$/m);
  assert.match(inactive.readSettings(), /^block_ipv6_dns=false$/m);

  const redir = inactive.run('--set-ipv6-dns', 'redirect');
  assert.equal(redir.status, 0, redir.stderr);
  assert.match(inactive.readSettings(), /^enable_ipv6_dns=true$/m);
  assert.match(inactive.readSettings(), /^block_ipv6_dns=false$/m);
  assert.equal(inactive.readSettings().match(/^enable_ipv6_dns=/gm)?.length, 1);
  assert.equal(inactive.readSettings().match(/^block_ipv6_dns=/gm)?.length, 1);
  assert.deepEqual(inactive.iptCalls(), ['status-ipv4']);

  const active = bindhostsFixture(t, { redirected: true });
  const blk = active.run('--set-ipv6-dns', 'block');
  assert.equal(blk.status, 0, blk.stderr);
  assert.match(active.readSettings(), /^enable_ipv6_dns=true$/m);
  assert.match(active.readSettings(), /^block_ipv6_dns=true$/m);
  assert.deepEqual(active.iptCalls(), ['status-ipv4', 'enable']);

  const off = active.run('--set-ipv6-dns', 'off');
  assert.equal(off.status, 0, off.stderr);
  assert.match(active.readSettings(), /^enable_ipv6_dns=false$/m);
  assert.match(active.readSettings(), /^block_ipv6_dns=false$/m);
  assert.deepEqual(active.iptCalls(), ['status-ipv4', 'enable', 'status-ipv4', 'enable']);
});

test('bindhosts.sh --status emits ipv6_dns_mode for off, redirect, and block', t => {
  const f = bindhostsFixture(t);
  assert.match(f.run('--status').stdout, /^ipv6_dns_mode=off$/m);
  assert.equal(f.run('--set-ipv6-dns', 'redirect').status, 0);
  assert.match(f.run('--status').stdout, /^ipv6_dns_mode=redirect$/m);
  assert.equal(f.run('--set-ipv6-dns', 'block').status, 0);
  assert.match(f.run('--status').stdout, /^ipv6_dns_mode=block$/m);
});

test('webui-config.sh and webui-job.sh whitelist ipv6-dns / --set-ipv6-dns for off|redirect|block only', () => {
  assert.match(webuiConfigSource, /ipv6-dns\)[\s\S]*?off\|redirect\|block[\s\S]*?--set-ipv6-dns/);
  assert.match(webuiJobSource, /ipv6-dns\) case "\$3" in off\|redirect\|block\)/);
  assert.equal(webuiJobSource.match(/--set-ipv6-dns/g)?.length >= 6, true);
});
