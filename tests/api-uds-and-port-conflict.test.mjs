import test from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const bindhostsSource = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const apiBlock = bindhostsSource.slice(
  bindhostsSource.indexOf('api() {'),
  bindhostsSource.indexOf('\njson_top_bool() {'),
);
const toolSource = readFileSync(new URL('../scripts/tool.sh', import.meta.url), 'utf8');

function extractToolSection(startMarker, endMarker) {
  const start = toolSource.indexOf(startMarker);
  assert.ok(start >= 0, `missing ${startMarker}`);
  const end = toolSource.indexOf(endMarker, start);
  assert.ok(end > start, `missing ${endMarker}`);
  return toolSource.slice(start, end);
}

test('bindhosts api/native_api prefer UDS socket without sending Basic Auth credentials', async t => {
  const f = rootFixture(t);
  const sockPath = path.join(f.dir, 'abp-dns.sock');
  const srv = net.createServer();
  await new Promise((resolve, reject) => {
    srv.once('error', reject);
    srv.listen(sockPath, resolve);
  });
  t.after(() => srv.close());

  const callsFile = path.join(f.dir, 'curl.calls');
  writeFileSync(callsFile, '');
  const script = path.join(f.dir, 'uds.sh');
  writeFileSync(script, [
    'CONTROL_SOCK=' + shellPath(sockPath),
    'AUTH_FILE=' + shellPath(path.join(f.dir, 'nonexistent.auth')),
    'API=http://127.0.0.1:3000/control',
    'CURL=fake_curl',
    `fake_curl() { printf '%s\\n' "$*" >> '${shellPath(callsFile)}'; printf '{"ok":true}\\n'; }`,
    apiBlock,
    'api GET /status 4 >/dev/null',
    `api POST /filtering/refresh '{"whitelist":false}' 15 >/dev/null`,
    'native_api /status 4 >/dev/null',
    `native_api_post /sni-observe '{"enabled":false}' 5 >/dev/null`,
  ].join('\n'));

  const r = spawnSync('bash', [shellPath(script)], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  const calls = readFileSync(callsFile, 'utf8').trim().split('\n');
  assert.equal(calls.length, 4);
  for (const line of calls) {
    assert.match(line, /--unix-socket/);
    assert.doesNotMatch(line, /--basic/);
    assert.doesNotMatch(line, /--user/);
    assert.doesNotMatch(line, /127\.0\.0\.1:3000/);
  }
  assert.match(calls[0], /http:\/\/localhost\/control\/status/);
  assert.match(calls[1], /http:\/\/localhost\/control\/filtering\/refresh/);
  assert.match(calls[2], /http:\/\/localhost\/api\/v1\/status/);
  assert.match(calls[3], /http:\/\/localhost\/api\/v1\/sni-observe/);
});

test('bindhosts api refuses HTTP 127.0.0.1:3000 Basic Auth when abp-dns is dead and surfaces port conflict', t => {
  const f = rootFixture(t);
  const agh = path.join(f.dir, 'agh');
  mkdirSync(path.join(agh, 'bin'), { recursive: true });
  const fakeCore = path.join(agh, 'bin', 'abp-dns');
  writeFileSync(fakeCore, '#!/bin/sh\nexit 0\n');
  chmodSync(fakeCore, 0o755);
  const auth = path.join(agh, 'admin.auth');
  writeFileSync(auth, 'admin:super-secret\n');
  writeFileSync(
    path.join(agh, 'bin.log'),
    '2026/12/16 15:29:52 abp-dns: server: listen udp 127.0.0.1:5591: bind: address already in use\n',
  );
  const callsFile = path.join(f.dir, 'curl.calls');
  writeFileSync(callsFile, '');

  const script = path.join(f.dir, 'dead.sh');
  writeFileSync(script, [
    'AGH=' + shellPath(agh),
    'CONTROL_SOCK=' + shellPath(path.join(agh, 'run', 'abp-dns.sock')),
    'AUTH_FILE=' + shellPath(auth),
    'API=http://127.0.0.1:3000/control',
    'CURL=fake_curl',
    'is_our_process() { return 1; }',
    `fake_curl() { printf '%s\\n' "$*" >> '${shellPath(callsFile)}'; }`,
    apiBlock,
    'api GET /status 4',
  ].join('\n'));

  const r = spawnSync('bash', [shellPath(script)], { encoding: 'utf8' });
  assert.notEqual(r.status, 0);
  assert.equal(readFileSync(callsFile, 'utf8'), '', 'must not send admin.auth to an unknown port-3000 listener');
  assert.match(r.stderr, /端口已被其他进程占用/);
});

test('bindhosts api still falls back to HTTP Basic Auth when UDS is absent but abp-dns process is live', t => {
  const f = rootFixture(t);
  const agh = path.join(f.dir, 'agh');
  mkdirSync(path.join(agh, 'bin'), { recursive: true });
  const fakeCore = path.join(agh, 'bin', 'abp-dns');
  writeFileSync(fakeCore, '#!/bin/sh\nexit 0\n');
  chmodSync(fakeCore, 0o755);
  const auth = path.join(agh, 'admin.auth');
  writeFileSync(auth, 'admin:fixture\n');
  writeFileSync(path.join(agh, 'bin', 'agh.pid'), '4242\n');
  const callsFile = path.join(f.dir, 'curl.calls');
  writeFileSync(callsFile, '');

  const script = path.join(f.dir, 'fallback.sh');
  writeFileSync(script, [
    'AGH=' + shellPath(agh),
    'CONTROL_SOCK=' + shellPath(path.join(agh, 'run', 'abp-dns.sock')),
    'AUTH_FILE=' + shellPath(auth),
    'API=http://127.0.0.1:3000/control',
    'CURL=fake_curl',
    'is_our_process() { [ "$1" = 4242 ]; }',
    `fake_curl() { printf '%s\\n' "$*" >> '${shellPath(callsFile)}'; }`,
    apiBlock,
    'api GET /status 4',
  ].join('\n'));

  const r = spawnSync('bash', [shellPath(script)], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  const calls = readFileSync(callsFile, 'utf8').trim();
  assert.match(calls, /--basic/);
  assert.match(calls, /http:\/\/127\.0\.0\.1:3000\/control\/status/);
});

test('tool.sh report_start_failure identifies external AdGuardHome port conflict vs generic port conflict', t => {
  const f = rootFixture(t);
  const agh = path.join(f.dir, 'agh');
  const proc = path.join(f.dir, 'proc');
  mkdirSync(path.join(agh, 'bin'), { recursive: true });
  mkdirSync(path.join(proc, '10010'), { recursive: true });
  writeFileSync(path.join(proc, '10010', 'cmdline'), '/data/adb/AdGuardHome/bin/AdGuardHome\0-c\0config.yaml\0');
  writeFileSync(
    path.join(agh, 'bin.log'),
    '2026/12/16 15:29:52 abp-dns: server: listen udp 127.0.0.1:5591: bind: address already in use\n',
  );

  const bb = path.join(f.dir, 'bb');
  writeFileSync(bb, '#!/bin/sh\nexec "$@"\n');
  chmodSync(bb, 0o755);

  const helpers = [
    extractToolSection('core_argv0() {', '\ncore_exe_target() {'),
    extractToolSection('has_external_adguardhome() {', '\nensure_service_watchdog() {'),
  ].join('\n').replaceAll('/proc/', `${shellPath(proc)}/`);

  const logsFile = path.join(f.dir, 'tool.log');
  writeFileSync(logsFile, '');
  const script = path.join(f.dir, 'report.sh');
  writeFileSync(script, [
    '#!/usr/bin/env bash',
    'BB=' + shellPath(bb),
    'AGH_DIR=' + shellPath(agh),
    'BIN_DIR=' + shellPath(path.join(agh, 'bin')),
    'redir_port=5591',
    `log() { printf 'log:%s\\n' "$2" >> '${shellPath(logsFile)}'; }`,
    `update_description() { printf 'desc:%s\\n' "$2" >> '${shellPath(logsFile)}'; }`,
    helpers,
    'report_start_failure',
  ].join('\n'));

  const r1 = spawnSync('bash', [shellPath(script)], { encoding: 'utf8' });
  assert.equal(r1.status, 0, r1.stderr);
  assert.match(r1.stderr, /其他 AdGuardHome 进程占用了端口/);
  const log1 = readFileSync(logsFile, 'utf8');
  assert.match(log1, /desc:🔴 DNS 端口冲突（存在其他 AdGuardHome）/);

  // Without external AdGuardHome, still diagnoses generic port conflict.
  writeFileSync(path.join(proc, '10010', 'cmdline'), '/system/bin/other-dns\0');
  writeFileSync(logsFile, '');
  const r2 = spawnSync('bash', [shellPath(script)], { encoding: 'utf8' });
  assert.equal(r2.status, 0, r2.stderr);
  assert.match(r2.stderr, /监听端口（5591\/3000）已被其他进程占用/);
  const log2 = readFileSync(logsFile, 'utf8');
  assert.match(log2, /desc:🔴 DNS 监听端口被占用/);
});
