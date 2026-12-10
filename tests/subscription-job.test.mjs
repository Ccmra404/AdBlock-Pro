import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const jobScript = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
const feed = 'https://filters.example/list.txt';
const localFilter = '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-deadbeef.txt';

function fixture(t, { bindhostsRc = 0, configRc = 0 } = {}) {
  const root = rootFixture(t);
  root.addBusybox('Magisk');
  const mod = path.join(root.dir, 'module');
  const state = path.join(root.dir, 'state');
  mkdirSync(path.join(mod, 'scripts'), { recursive: true });
  mkdirSync(state, { recursive: true });
  writeFileSync(path.join(mod, 'scripts', 'compat.sh'), readFileSync(root.compatFile, 'utf8'));
  writeFileSync(path.join(mod, 'bindhosts.sh'), [
    '#!/bin/sh',
    `if [ "$BINDHOSTS_RC" != 0 ]; then echo "[!] simulated AGH error" >&2; exit "$BINDHOSTS_RC"; fi`,
    'echo "[+] simulated AGH ok"',
  ].join('\n'));
  chmodSync(path.join(mod, 'bindhosts.sh'), 0o755);
  const configLog = path.join(state, 'config-calls.log');
  writeFileSync(path.join(mod, 'webui-config.sh'), [
    '#!/bin/sh',
    `printf '%s\n' "$*" >> "${shellPath(configLog)}"`,
    `if [ "$CONFIG_RC" != 0 ]; then echo "[!] simulated config error" >&2; exit "$CONFIG_RC"; fi`,
    'echo "[+] simulated config ok"',
  ].join('\n'));
  chmodSync(path.join(mod, 'webui-config.sh'), 0o755);
  const jobsDir = path.join(state, 'webui-jobs');
  mkdirSync(jobsDir, { recursive: true });
  const script = path.join(mod, 'webui-job.sh');
  writeFileSync(script, jobScript.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', 'DIR=' + shellPath(jobsDir)));
  chmodSync(script, 0o755);
  const env = { ...root.env('Magisk'), BINDHOSTS_RC: String(bindhostsRc), CONFIG_RC: String(configRc) };
  const run = (...args) => spawnSync('bash', [shellPath(script), ...args], { encoding: 'utf8', timeout: 12000, env });
  return { run, state, configLog };
}

test('webui-job.sh subscription-cleanup propagates non-zero exit code on AGH or config failure and exits 0 on success', t => {
  const aghFail = fixture(t, { bindhostsRc: 1, configRc: 0 }).run('config', 'subscription-cleanup', feed);
  assert.notEqual(aghFail.status, 0);

  const cfgFail = fixture(t, { bindhostsRc: 0, configRc: 1 }).run('config', 'subscription-cleanup', feed);
  assert.notEqual(cfgFail.status, 0);
  assert.match(cfgFail.stdout + cfgFail.stderr, /模块目录清理失败/);

  const ok = fixture(t, { bindhostsRc: 0, configRc: 0 }).run('config', 'subscription-cleanup', feed);
  assert.equal(ok.status, 0, ok.stderr + ok.stdout);
});

test('webui-job.sh subscription-remove propagates non-zero exit code on AGH or config failure and exits 0 on success', t => {
  const f1 = fixture(t, { bindhostsRc: 1, configRc: 0 });
  const aghFail = f1.run('config', 'subscription-remove', localFilter, 'block', feed);
  assert.notEqual(aghFail.status, 0);
  assert.equal(readFileSync(path.join(f1.state, 'sources-pending-remove.txt'), 'utf8'), `${feed}\n`);

  const f2 = fixture(t, { bindhostsRc: 0, configRc: 1 });
  const cfgFail = f2.run('config', 'subscription-remove', localFilter, 'block', feed);
  assert.notEqual(cfgFail.status, 0);
  assert.match(cfgFail.stdout + cfgFail.stderr, /模块目录清理失败/);
  assert.equal(readFileSync(path.join(f2.state, 'sources-pending-remove.txt'), 'utf8'), `${feed}\n`);

  const ok = fixture(t, { bindhostsRc: 0, configRc: 0 }).run('config', 'subscription-remove', localFilter, 'block', feed);
  assert.equal(ok.status, 0, ok.stderr + ok.stdout);
});

test('webui-job.sh subscription-set rename propagates non-zero exit code on AGH or config failure and exits 0 on success', t => {
  const aghFail = fixture(t, { bindhostsRc: 1, configRc: 0 }).run('config', 'subscription-set', localFilter, 'block', 'name', '新规则名', feed);
  assert.notEqual(aghFail.status, 0);

  const cfgFail = fixture(t, { bindhostsRc: 0, configRc: 1 }).run('config', 'subscription-set', localFilter, 'block', 'name', '新规则名', feed);
  assert.notEqual(cfgFail.status, 0);
  assert.match(cfgFail.stdout + cfgFail.stderr, /模块目录名称同步失败/);

  const ok = fixture(t, { bindhostsRc: 0, configRc: 0 }).run('config', 'subscription-set', localFilter, 'block', 'name', '新规则名', feed);
  assert.equal(ok.status, 0, ok.stderr + ok.stdout);
});

test('webui-job.sh subscription-set enabled syncs module set-source on/off and propagates failures', t => {
  const aghFail = fixture(t, { bindhostsRc: 1, configRc: 0 }).run('config', 'subscription-set', localFilter, 'block', 'enabled', 'true', feed);
  assert.notEqual(aghFail.status, 0);

  const cfgFail = fixture(t, { bindhostsRc: 0, configRc: 1 }).run('config', 'subscription-set', localFilter, 'block', 'enabled', 'true', feed);
  assert.notEqual(cfgFail.status, 0);
  assert.match(cfgFail.stdout + cfgFail.stderr, /模块目录状态同步失败/);

  const fOn = fixture(t, { bindhostsRc: 0, configRc: 0 });
  const enableOk = fOn.run('config', 'subscription-set', localFilter, 'block', 'enabled', 'true', feed);
  assert.equal(enableOk.status, 0, enableOk.stderr + enableOk.stdout);
  assert.equal(readFileSync(fOn.configLog, 'utf8').trim(), `set-source ${feed} on`);

  const fOff = fixture(t, { bindhostsRc: 0, configRc: 0 });
  const disableOk = fOff.run('config', 'subscription-set', localFilter, 'block', 'enabled', 'false', feed);
  assert.equal(disableOk.status, 0, disableOk.stderr + disableOk.stdout);
  assert.equal(readFileSync(fOff.configLog, 'utf8').trim(), `set-source ${feed} off`);
});
