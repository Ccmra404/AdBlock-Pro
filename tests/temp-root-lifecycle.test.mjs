import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, chmodSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';

const serviceSrc = readFileSync(new URL('../service.sh', import.meta.url), 'utf8');
const toolSrc = readFileSync(new URL('../scripts/tool.sh', import.meta.url), 'utf8');
const detachSrc = readFileSync(new URL('../scripts/detach.sh', import.meta.url), 'utf8');

function setupEnv(t) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-temp-root-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const mod = path.join(dir, 'mod');
  const agh = path.join(dir, 'agh');
  const state = path.join(dir, 'state');
  const bin = path.join(agh, 'bin');
  const scripts = path.join(agh, 'scripts');
  const modScripts = path.join(mod, 'scripts');
  for (const d of [mod, modScripts, bin, scripts, state]) mkdirSync(d, { recursive: true });

  const calls = path.join(dir, 'calls.log');
  writeFileSync(calls, '');
  writeFileSync(path.join(state, 'autostart'), 'on\n');
  writeFileSync(path.join(state, 'runtime-request'), 'run:100:1\n');
  writeFileSync(path.join(agh, 'settings.conf'), 'boot_start_delay=60\nboot_network_wait=60\n');
  writeFileSync(path.join(modScripts, 'compat.sh'), [
    'BB="' + shellPath(path.join(dir, 'bb')) + '"',
    'abp_mkdir_p() { mkdir -p "$@"; }',
    'abp_append_history() { :; }',
  ].join('\n'));
  writeFileSync(path.join(dir, 'bb'), [
    '#!/usr/bin/env bash',
    'case "$1" in',
    '  inotifyd) shift; printf "inotifyd %s\\n" "$*" >> "' + shellPath(calls) + '"; sleep 0.5; exit 0 ;;',
    '  flock) shift; exec flock "$@" ;;',
    '  sh) shift; exec bash "$@" ;;',
    '  *) exec "$@" ;;',
    'esac',
  ].join('\n'));
  chmodSync(path.join(dir, 'bb'), 0o755);

  writeFileSync(path.join(mod, 'bindhosts.sh'), '#!/usr/bin/env bash\nprintf "bindhosts %s\\n" "$*" >> "' + shellPath(calls) + '"\n');
  writeFileSync(path.join(scripts, 'tool.sh'), '#!/usr/bin/env bash\nprintf "tool %s\\n" "$*" >> "' + shellPath(calls) + '"\n');
  writeFileSync(path.join(scripts, 'iptables.sh'), '#!/usr/bin/env bash\necho absent\nexit 1\n');
  writeFileSync(path.join(scripts, 'detach.sh'), detachSrc.replace(/^#![^\n]*\n/, '#!/usr/bin/env bash\n'));
  chmodSync(path.join(scripts, 'detach.sh'), 0o755);

  const remappedService = serviceSrc
    .replace(/^#![^\n]*\n/, '#!/usr/bin/env bash\n')
    .replaceAll('/data/adb/adblockpro', shellPath(agh))
    .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
    .replace('sleep 5', 'rmdir "' + shellPath(mod) + '" 2>/dev/null || true; sleep 0.4');
  const serviceFile = path.join(mod, 'service.sh');
  writeFileSync(serviceFile, remappedService);
  chmodSync(serviceFile, 0o755);

  return { dir, mod, agh, state, calls, serviceFile };
}

test('service.sh --watchdog preserves runtime-request, skips boot waits, and prevents duplicate watchdogs', t => {
  const f = setupEnv(t);
  const res1 = spawnSync('bash', [shellPath(f.serviceFile), '--watchdog'], { encoding: 'utf8', timeout: 5000 });
  assert.equal(res1.status, 0, res1.stderr);
  assert.equal(readFileSync(path.join(f.state, 'runtime-request'), 'utf8'), 'run:100:1\n');

  // Second --watchdog invocation while the first watchdog holds watchdog.lock must exit immediately without spawning another inotifyd.
  const res2 = spawnSync('bash', [shellPath(f.serviceFile), '--watchdog'], { encoding: 'utf8', timeout: 5000 });
  assert.equal(res2.status, 0, res2.stderr);

  const log = readFileSync(f.calls, 'utf8');
  const inotifyCount = log.split('\n').filter(l => l.startsWith('inotifyd ')).length;
  assert.equal(inotifyCount, 1, 'expected exactly one inotifyd launch, got: ' + log);
  assert.match(log, /bindhosts --recover-observation/);
  assert.doesNotMatch(log, /tool start/);
});

test('tool.sh start_adguardhome ensures service watchdog is launched for temporary root', () => {
  assert.match(toolSrc, /ensure_service_watchdog\(\)/);
  assert.match(toolSrc, /grep -Fq -- '--watchdog'/);
  assert.match(toolSrc, /service\.sh" --watchdog/);
  const fnIndex = toolSrc.indexOf('start_adguardhome()');
  const callIndex = toolSrc.indexOf('ensure_service_watchdog', fnIndex + 1);
  const takeoverIndex = toolSrc.indexOf('takeover=', fnIndex);
  assert(callIndex > fnIndex && callIndex < takeoverIndex, 'ensure_service_watchdog must run before DNS takeover');
});

test('the detached watchdog starts without inherited DNS transaction credentials', t => {
  const f = setupEnv(t);
  const shim = path.join(f.dir, 'shell.sh');
  const fn = toolSrc.slice(toolSrc.indexOf('ensure_service_watchdog()'), toolSrc.indexOf('start_adguardhome()'));
  const detach = path.join(f.agh, 'scripts', 'detach.sh');
  writeFileSync(detach, '#!/bin/sh\nprintf "%s\\n" "$ABP_DNS_TRANSITION_LOCKED|$ABP_CONFIG_RESTORE_TOKEN|$ABP_DNS_START_GATE_TOKEN|$ABP_DNS_REQUEST_TOKEN|$ABP_DNS_EXPECT_RUNTIME_REQUEST" > "$TRACE"\n');
  writeFileSync(shim, fn + '\nensure_service_watchdog\nwait\n');
  const result = spawnSync('bash', [shellPath(shim)], { encoding: 'utf8', timeout: 5000, env: {
    ...process.env, BB: shellPath(path.join(f.dir, 'bb')), MOD_PATH: shellPath(f.mod),
    SCRIPT_DIR: shellPath(path.dirname(detach)), TRACE: shellPath(f.calls),
    ABP_DNS_TRANSITION_LOCKED: '1', ABP_CONFIG_RESTORE_TOKEN: 'restore',
    ABP_DNS_START_GATE_TOKEN: 'start', ABP_DNS_REQUEST_TOKEN: 'run:fixture',
    ABP_DNS_EXPECT_RUNTIME_REQUEST: 'stop:fixture',
  } });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(readFileSync(f.calls, 'utf8').trim(), '0||||');
});


test('debug startup records migration failure without leaking migration output', t => {
  const f = setupEnv(t);
  writeFileSync(path.join(f.mod, 'debug-build'), 'debug\n');
  writeFileSync(path.join(f.state, 'autostart'), 'off\n');
  const bootstrap = path.join(f.agh, 'bin', 'adblock-bootstrap');
  writeFileSync(bootstrap, '#!/usr/bin/env bash\necho SECRET-MIGRATION >&2\nexit 1\n');
  chmodSync(bootstrap, 0o755);
  const res = spawnSync('bash', [shellPath(f.serviceFile)], { encoding: 'utf8', timeout: 5000 });
  assert.equal(res.status, 0, res.stderr);
  const log = readFileSync(path.join(f.state, 'debug', 'lifecycle-service'), 'utf8');
  assert.match(log, /migration=failed/);
  assert.doesNotMatch(log, /SECRET-MIGRATION/);
});
