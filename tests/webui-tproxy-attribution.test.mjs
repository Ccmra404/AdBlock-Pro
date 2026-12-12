import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, chmodSync, mkdtempSync, mkdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import vm from 'node:vm';
import { shellPath } from './shell-fixture.mjs';

// Per-app TPROXY toggle + exact client_uid attribution: the WebUI must expose
// one atomic settings transaction, disable the switch on an unsupported kernel,
// and turn a query-log client_uid into a compact App badge.

const appSource = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

function harness({ standalone = true } = {}) {
  const pending = [];
  const document = {
    documentElement: {}, body: {}, hidden: false,
    addEventListener() {},
    querySelector() { return null; },
    querySelectorAll() { return []; },
  };
  const context = vm.createContext({
    document,
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    window: standalone ? { ksu: { haptic() {} } } : {},
    exec(command) { return new Promise(resolve => pending.push({ command, resolve })); },
    requestAnimationFrame() { return 1; },
    cancelAnimationFrame() {},
    setTimeout() { return 1; },
    clearTimeout() {},
    setInterval() {},
  });
  vm.runInContext(appSource, context);
  const api = vm.runInContext('({ state, appFilterMarkup, parseObservationSnapshot, observationAppBadge, observationRows })', context);
  api.state.appFilterOpen = true;
  api.state.appFilterExcluded = [];
  api.state.appFilterLoaded = true;
  api.state.appFilterLoading = false;
  api.state.appFilterBusy = false;
  api.state.appFilterError = '';
  api.state.appFilterMessage = '';
  api.state.appFilterQuery = '';
  api.state.appFilterPage = 0;
  api.state.apps = [];
  api.state.busy = false;
  return { context, api, pending };
}

function tproxyInput(markup) {
  const match = markup.match(/<input type="checkbox" data-tproxy-toggle[^>]*>/);
  assert(match, 'tproxy switch input is missing');
  return match[0];
}

test('TPROXY card is enabled and checked when the kernel supports it', () => {
  const h = harness();
  h.api.state.status = { tproxy_supported: '1', per_app_tproxy: 'on' };
  const markup = h.api.appFilterMarkup();
  assert.match(markup, /分应用精准接管（TPROXY）/);
  assert.match(markup, /Android 12\+ 内核级按 App 隔离/);
  const input = tproxyInput(markup);
  assert.match(input, /\bchecked\b/, 'switch must reflect per_app_tproxy=on');
  assert.doesNotMatch(input, /\bdisabled\b/, 'supported kernel must keep the switch usable');
  assert.doesNotMatch(markup, /当前内核不支持/, 'no fallback hint on a supported kernel');
});

test('TPROXY card disables the switch and explains the fallback on old kernels', () => {
  const h = harness();
  h.api.state.status = { tproxy_supported: '0', per_app_tproxy: 'off' };
  const markup = h.api.appFilterMarkup();
  const input = tproxyInput(markup);
  assert.match(input, /\bdisabled\b/, 'unsupported kernel must disable the switch');
  assert.doesNotMatch(input, /\bchecked\b/);
  assert.match(markup, /当前内核不支持，已自动使用全局重定向/);
});

test('client_uid is aggregated per domain and rendered as an App badge', () => {
  const h = harness();
  const start = Date.now() - 120000;
  const at = offset => new Date(start + offset).toISOString();
  const pageOne = JSON.stringify({ data: [
    { time: at(1000), question: { name: 'ads.example' }, reason: 'NotFilteredNotFound', client_uid: 10123 },
    { time: at(2000), question: { name: 'ads.example' }, reason: 'FilteredBlackList', filterId: 42, client_uid: 10124 },
    { time: at(3000), question: { name: 'ok.example' }, reason: 'NotFilteredNotFound' },
  ] });
  const pageTwo = JSON.stringify({ data: [
    { time: at(4000), question: { name: 'ads.example' }, reason: 'NotFilteredNotFound', client_uid: 10123 },
  ] });
  const snapshot = h.api.parseObservationSnapshot(pageOne + '\n__ABP_PAGE__\n' + pageTwo, start);
  const ads = snapshot.domains.find(item => item.domain === 'ads.example');
  const ok = snapshot.domains.find(item => item.domain === 'ok.example');
  assert.deepEqual(Array.from(ads.uids), [10123, 10124]);
  assert.equal(ads.count, 3);
  assert.deepEqual(Array.from(ok.uids), []);

  vm.runInContext('uidPackageIndex = new Map([[10123, "com.coolapk.market"], [10124, "com.example.other"]])', h.context);
  h.api.state.apps = [{ packageName: 'com.coolapk.market', label: '酷安' }];
  const badge = h.api.observationAppBadge(ads);
  assert.match(badge, /app-badge/);
  assert.match(badge, /酷安/);
  assert.match(badge, /\/app-icon\/com\.coolapk\.market\.png/);

  h.api.state.observationDomains = snapshot.domains;
  h.api.state.observationSearch = '';
  h.api.state.observationFilter = 'all';
  h.api.state.observationPage = 0;
  h.api.state.selectedObservationDomains = [];
  h.api.state.lists = { whitelist: [], blacklist: [] };
  const rows = h.api.observationRows();
  assert.match(rows, /observe-domain-line/);
  assert.match(rows, /酷安/, 'observed domain row must show the resolved App label');
});

test('unknown UID falls back to a numeric badge instead of hiding the row', () => {
  const h = harness();
  vm.runInContext('uidPackageIndex = null', h.context);
  const badge = h.api.observationAppBadge({ domain: 'ads.example', uids: [10123] });
  assert.match(badge, /app-badge-uid/);
  assert.match(badge, /UID 10123/);
  assert.doesNotMatch(badge, /app-icon/);
});

test('KSU WebUI keeps the App label when the icon host is absent', () => {
  const h = harness({ standalone: false });
  vm.runInContext('uidPackageIndex = new Map([[10123, "com.coolapk.market"]])', h.context);
  h.api.state.apps = [{ packageName: 'com.coolapk.market', label: '酷安' }];
  const badge = h.api.observationAppBadge({ domain: 'ads.example', uids: [10123] });
  assert.match(badge, /酷安/);
  assert.doesNotMatch(badge, /app-icon/, 'plain KSU WebUI has no /app-icon host');
});

const bindSource = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');

test('bindhosts.sh exposes the TPROXY keys and a restarting setter', () => {
  assert.match(bindSource, /per_app_tproxy=%s\\nper_app_dns_mode=%s\\ntproxy_supported=%s/);
  assert.match(bindSource, /-probe-netlink-rule/);
  const handler = bindSource.slice(bindSource.indexOf('  --set-per-app-tproxy)'));
  assert.match(handler, /set_per_app_tproxy "\$2"/);
  assert.match(handler, /tool\.sh" stop/);
  assert.match(handler, /tool\.sh" start/);
  const job = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
  assert.match(job, /--takeover\|--set-per-app-tproxy\|--restart/, 'the toggle must run as a monitored background job');
});

function runSetter(t, { mode, probe }) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-tproxy-set-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  mkdirSync(path.join(dir, 'bin'));
  const settings = path.join(dir, 'settings.conf');
  writeFileSync(settings, 'redir_port=5591\nper_app_tproxy=off\nper_app_dns_mode=redirect\nnotice_enabled=on\n');
  const engine = path.join(dir, 'bin/abp-dns');
  writeFileSync(engine, '#!/bin/sh\n[ "$1" = -probe-netlink-rule ] || exit 2\nexit ' + probe + '\n');
  chmodSync(engine, 0o755);
  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\nexec "$@"\n');
  chmodSync(busybox, 0o755);
  const tun = path.join(dir, 'tun');
  writeFileSync(tun, '');
  const start = bindSource.indexOf('set_per_app_tproxy() {');
  const end = bindSource.indexOf('\n}\n', start) + 3;
  assert(start >= 0 && end > start, 'set_per_app_tproxy moved');
  const script = path.join(dir, 'run.sh');
  writeFileSync(script, [
    '#!/usr/bin/env bash',
    `AGH='${shellPath(dir)}'`,
    `BB='${shellPath(busybox)}'`,
    `ABP_DEV_TUN='${shellPath(tun)}'`,
    bindSource.slice(start, end),
    'set_per_app_tproxy "$1"',
  ].join('\n'));
  const result = spawnSync('bash', [shellPath(script), mode], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);
  const saved = readFileSync(settings, 'utf8');
  const values = key => saved.split(/\r?\n/).filter(line => line.startsWith(key + '='));
  return { result, saved, values };
}

test('setting on rewrites both keys atomically and preserves other settings', t => {
  const { saved, values } = runSetter(t, { mode: 'on', probe: 0 });
  assert.deepEqual(values('per_app_tproxy'), ['per_app_tproxy=on']);
  assert.deepEqual(values('per_app_dns_mode'), ['per_app_dns_mode=tproxy']);
  assert.match(saved, /^redir_port=5591$/m);
  assert.match(saved, /^notice_enabled=on$/m);
  assert.doesNotMatch(saved, /settings\.conf\.tmp/);
});

test('setting off restores the global redirect pair', t => {
  const { values } = runSetter(t, { mode: 'off', probe: 0 });
  assert.deepEqual(values('per_app_tproxy'), ['per_app_tproxy=off']);
  assert.deepEqual(values('per_app_dns_mode'), ['per_app_dns_mode=redirect']);
});

test('an unsupported kernel refuses to persist TPROXY and says so', t => {
  const { result, values } = runSetter(t, { mode: 'on', probe: 1 });
  assert.deepEqual(values('per_app_tproxy'), ['per_app_tproxy=off']);
  assert.deepEqual(values('per_app_dns_mode'), ['per_app_dns_mode=redirect']);
  assert.match(result.stderr, /当前内核不支持/);
});

test('webui-config.sh and config-backup.sh accept the new TPROXY setting', () => {
  const config = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8');
  assert.match(config, /per-app-tproxy\)/);
  assert.match(config, /bindhosts\.sh" --set-per-app-tproxy/);
  const job = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
  assert.match(job, /per-app-tproxy\|auto-update\|autostart\|vpn-compat\|notice\) case "\$3" in on\|off/);
  assert.match(job, /\|per-app-tproxy\|set-mode\|/);
  const backup = readFileSync(new URL('../scripts/config-backup.sh', import.meta.url), 'utf8');
  assert.match(backup, /\^per_app_tproxy=\(on\|off\)\$/);
  assert.match(backup, /\^per_app_dns_mode=\(tproxy\|redirect\)\$/);
});
