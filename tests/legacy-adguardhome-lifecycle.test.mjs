import test from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

// A soft reboot (framework/Zygote restart) keeps the Linux kernel alive, so a
// detached legacy AdGuardHome daemon from a v0.15.0 install survives with its
// PID in agh.pid and keeps holding ports 5591/3000. The lifecycle helpers must
// recognise and stop it before abp-dns can bind.
//
// This fixture runs the real start_adguardhome()/stop_adguardhome() bodies from
// scripts/tool.sh against a fake /proc tree and a `kill` shim, so the tests are
// portable (no Linux flock, no root privileges, no real daemon needed).

const source = readFileSync(new URL('../scripts/tool.sh', import.meta.url), 'utf8');
const detachSource = readFileSync(new URL('../scripts/detach.sh', import.meta.url), 'utf8');

function fixture(t) {
  const f = rootFixture(t);
  // compat.sh runs abp_find_busybox() at source time; give it a complete
  // BusyBox shim so the fixture reaches the lifecycle functions under test.
  f.addBusybox('Magisk');
  const dir = f.dir;
  const agh = path.join(dir, 'agh');
  const state = path.join(dir, 'state');
  const mod = path.join(dir, 'module');
  const bin = path.join(agh, 'bin');
  const scripts = path.join(agh, 'scripts');
  const proc = path.join(dir, 'proc');
  for (const d of [bin, scripts, state, mod, proc]) mkdirSync(d, { recursive: true });

  const calls = path.join(dir, 'calls.log');
  const killCalls = path.join(dir, 'kill.log');
  const iptablesCalls = path.join(dir, 'iptables.log');
  for (const file of [calls, killCalls, iptablesCalls]) writeFileSync(file, '');

  const bb = path.join(dir, 'busybox');
  writeFileSync(bb, `#!/bin/sh
if [ "$1" = --list ]; then printf '%s\\n' sh awk flock nohup setuidgid inotifyd; exit 0; fi
case "$1" in
  flock) shift; [ "$1" != -n ] || shift; shift; exec "$@" ;;
  sh) shift; exec bash "$@" ;;
  setuidgid) shift; shift; exec bash "$@" ;;
  *) exec "$@" ;;
esac
`);
  chmodSync(bb, 0o755);

  // Stand-in for the resolver binary. Registering its own cmdline in the fake
  // /proc tree is what makes wait_for_adguardhome() see a live abp-dns.
  const engine = path.join(bin, 'abp-dns');
  writeFileSync(engine, `#!/usr/bin/env bash
case "$1" in -probe-netlink-rule) exit 1 ;; esac
[ -n "\${FAKE_PROC:-}" ] || exit 1
mkdir -p "$FAKE_PROC/$$"
printf '%s\\0' "$0" "$@" > "$FAKE_PROC/$$/cmdline"
while [ -f "$FAKE_PROC/$$/cmdline" ]; do sleep 0.05; done
`);
  chmodSync(engine, 0o755);

  writeFileSync(path.join(scripts, 'detach.sh'), detachSource.replace(/^#![^\n]*\n/, '#!/usr/bin/env bash\n'));
  writeFileSync(path.join(scripts, 'iptables.sh'), `#!/usr/bin/env bash
printf 'iptables %s\\n' "$*" >> "\${IPT_CALLS:-/dev/null}"
case "$1" in disable) exit "\${IPT_DISABLE_FAIL:-0}" ;; status) printf '%s\\n' "\${FIREWALL_STATE:-absent}" ;; esac
`);
  writeFileSync(path.join(scripts, 'vpn-compat.sh'), `#!/usr/bin/env bash
printf 'vpn-compat %s\\n' "$*" >> "\${IPT_CALLS:-/dev/null}"
exit 0
`);
  // stop_adguardhome() executes iptables.sh directly, so POSIX hosts need the
  // executable bit (MSYS on Windows does not enforce it).
  chmodSync(path.join(scripts, 'iptables.sh'), 0o755);
  chmodSync(path.join(scripts, 'vpn-compat.sh'), 0o755);
  chmodSync(path.join(scripts, 'detach.sh'), 0o755);
  writeFileSync(path.join(agh, 'settings.conf'), 'redir_port=5591\ntimezone="Asia/Shanghai"\n');

  const prefix = `#!/usr/bin/env bash
. '${shellPath(f.compatFile)}' || exit 1
BB='${shellPath(bb)}'
AGH_DIR='${shellPath(agh)}'
BIN_DIR="$AGH_DIR/bin"
SCRIPT_DIR="$AGH_DIR/scripts"
PID_FILE="$BIN_DIR/agh.pid"
MOD_PATH='${shellPath(mod)}'
enable_iptables=true
startup_timeout=2
adg_user=root
adg_group=net_raw
redir_port=5591
per_app_dns_mode=redirect
timezone="Asia/Shanghai"
FAKE_PROC='${shellPath(proc)}'
KILL_CALLS='${shellPath(killCalls)}'
log() { printf '%s\\n' "$2" >> '${shellPath(calls)}'; }
update_description() { printf 'desc:%s\\n' "$2" >> '${shellPath(calls)}'; }
sleep() { command sleep 0.05; }
kill() {
  printf 'kill %s\\n' "$*" >> "$KILL_CALLS"
  case "$1" in
    -0) command kill -0 "$2" 2>/dev/null ;;
    -9) rm -f "$FAKE_PROC/$2/cmdline"; return 0 ;;
    *) [ "\${STUBBORN:-0}" = 1 ] || rm -f "$FAKE_PROC/$1/cmdline"; return 0 ;;
  esac
}
`;

  // The start gate and lock chain are transport-only concerns; the fixture
  // keeps the lifecycle function bodies and the real command dispatch.
  const code = source
    .replace(/^#![^\n]*\n/, '')
    .replace(/^\. \/data\/adb\/adblockpro\/(?:settings.conf|scripts\/base.sh)\r?$/gm, '')
    .replace(/^move_to_system_cgroup\r?$/m, '')
    .replace(/case "\$\{1:-\}" in\n  __start_gate_locked\)[\s\S]*?\nesac\n/, '')
    .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
    .replaceAll('/proc/', shellPath(proc) + '/');
  const index = code.indexOf('\ncase "$1" in\n');
  assert(index > 0, 'main dispatch not found');

  const overrides = `
wait_for_dns_ready() { return 0; }
ensure_service_watchdog() { :; }
`;
  const tool = path.join(scripts, 'tool.sh');
  writeFileSync(tool, prefix + code.slice(0, index) + overrides + code.slice(index));

  const env = extra => ({
    ...f.env('Magisk'), ...process.env,
    FAKE_PROC: shellPath(proc),
    KILL_CALLS: shellPath(killCalls),
    IPT_CALLS: shellPath(iptablesCalls),
    ...extra,
  });
  const run = (args, extra = {}) => spawnSync('bash', [shellPath(tool), ...args], {
    encoding: 'utf8', timeout: 15000, env: env(extra),
  });
  const read = file => (existsSync(file) ? readFileSync(file, 'utf8') : '');
  const pidFile = path.join(bin, 'agh.pid');
  const procFile = pid => path.join(proc, String(pid), 'cmdline');
  const spawnOrphan = (pid, command) => {
    mkdirSync(path.dirname(procFile(pid)), { recursive: true });
    writeFileSync(procFile(pid), command.join('\0') + '\0');
    return pid;
  };
  const setPid = pid => writeFileSync(pidFile, String(pid) + '\n');
  const spawnProc = (pid, command) => {
    spawnOrphan(pid, command);
    setPid(pid);
    return pid;
  };
  const cleanup = () => {
    for (const pid of ['38870', '48888', '661', '662']) {
      if (existsSync(procFile(pid))) writeFileSync(procFile(pid), '');
    }
  };

  return {
    run, read, calls: () => read(calls), kills: () => read(killCalls),
    iptables: () => read(iptablesCalls), pidFile, procFile, spawnProc,
    spawnOrphan, setPid, bin, agh, proc, cleanup,
  };
}

test('tool.sh stop terminates a live legacy AdGuardHome and removes its PID file', t => {
  const f = fixture(t);
  f.spawnProc(38870, [`${shellPath(f.bin)}/AdGuardHome`, '-c', 'AdGuardHome.yaml']);

  const res = f.run(['stop']);
  assert.equal(res.status, 0, res.stderr);
  assert.equal(existsSync(f.pidFile), false, 'PID file must be removed');
  assert.equal(existsSync(f.procFile(38870)), false, 'legacy cmdline must be gone');
  assert.match(f.kills(), /^kill 38870$/m, 'a graceful SIGTERM was sent');
  assert.doesNotMatch(f.kills(), /kill -9/, 'no forced kill needed');
  assert.match(f.calls(), /abp-dns 已停止 \[PID: 38870\]/);
  assert.match(f.calls(), /desc:🔴 已停止/);
  assert.match(f.iptables(), /iptables disable/);
  f.cleanup();
});

test('tool.sh start stops legacy AdGuardHome before the new core and starts abp-dns', t => {
  const f = fixture(t);
  f.spawnProc(38870, [`${shellPath(f.bin)}/AdGuardHome`, '-c', 'AdGuardHome.yaml']);

  const res = f.run(['start']);
  assert.equal(res.status, 0, [
    res.stderr, f.calls(), 'KILLS:', f.kills(),
    'PIDFILE:', existsSync(f.pidFile) ? readFileSync(f.pidFile, 'utf8') : '(none)',
    'PROC:', readdirSync(f.proc).join(' '),
    'BINLOG:', f.read(path.join(f.agh, 'bin.log')),
  ].join('\n'));
  assert.match(f.calls(), /启动前停止旧版 AdGuardHome \[PID: 38870\]/);
  assert.equal(existsSync(f.procFile(38870)), false, 'legacy process exited before start');
  assert.match(f.kills(), /^kill 38870$/m);
  assert.doesNotMatch(f.kills(), /kill -9/, 'graceful stop was enough');

  const newPid = readFileSync(f.pidFile, 'utf8').trim();
  assert.match(newPid, /^\d+$/);
  assert.notEqual(newPid, '38870', 'PID file now points at the new core');
  assert.match(f.read(f.procFile(newPid)), /abp-dns/, 'new core is live in /proc');
  assert.match(f.calls(), /🟢 DNS 防护运行中 \[PID: \d+\]/);
  f.cleanup();
});

test('start escalates to kill -9 when the legacy daemon ignores SIGTERM', t => {
  const f = fixture(t);
  f.spawnProc(38870, [`${shellPath(f.bin)}/AdGuardHome`, '-c', 'AdGuardHome.yaml']);

  const res = f.run(['start'], { STUBBORN: '1' });
  assert.equal(res.status, 0, res.stderr + '\n' + f.calls());
  assert.match(f.kills(), /^kill -9 38870$/m, 'forced kill after the wait loop');
  assert.equal(existsSync(f.procFile(38870)), false);
  assert.match(f.calls(), /🟢 DNS 防护运行中/);
  f.cleanup();
});

test('stop never kills an unrelated process named in a stale PID file', t => {
  const f = fixture(t);
  f.spawnProc(48888, ['/system/bin/something-else', '--unrelated']);

  const res = f.run(['stop']);
  assert.equal(res.status, 0, res.stderr);
  assert.equal(f.kills(), '', 'no signal was sent to an unrelated PID');
  assert.match(f.calls(), /PID 文件失效，未终止其他进程/);
  assert.equal(existsSync(f.pidFile), false, 'stale PID file is cleaned');
  f.cleanup();
});

test('stop keeps the original behaviour for a live abp-dns core', t => {
  const f = fixture(t);
  f.spawnProc(38870, [`${shellPath(f.bin)}/abp-dns`, '-config', 'abp-dns.json']);

  const res = f.run(['stop']);
  assert.equal(res.status, 0, res.stderr);
  assert.match(f.kills(), /^kill 38870$/m);
  assert.doesNotMatch(f.kills(), /kill -9/);
  assert.equal(existsSync(f.pidFile), false);
  assert.match(f.calls(), /abp-dns 已停止 \[PID: 38870\]/);
  f.cleanup();
});

// An upgraded install can write a fresh agh.pid while the legacy daemon from
// before the soft reboot survives as an orphan holding 5591/3000. The PID file
// then points at a dead PID, so the lifecycle must scan /proc instead.
test('start cleans an orphan legacy core when agh.pid points at a dead PID', t => {
  const f = fixture(t);
  f.spawnOrphan(661, [`${shellPath(f.bin)}/AdGuardHome`, '-c', 'AdGuardHome.yaml']);
  f.setPid(5798);

  const res = f.run(['start']);
  assert.equal(res.status, 0, [
    res.stderr, f.calls(), 'KILLS:', f.kills(),
    'PROC:', readdirSync(f.proc).join(' '),
    'BINLOG:', f.read(path.join(f.agh, 'bin.log')),
  ].join('\n'));
  assert.match(f.calls(), /核心切换前清理游离旧版 AdGuardHome \[PID: 661\]/);
  assert.match(f.kills(), /^kill 661$/m);
  assert.equal(existsSync(f.procFile(661)), false, 'orphan exited before abp-dns started');
  assert.doesNotMatch(f.kills(), /kill 5798/, 'dead PID is never signalled');
  const newPid = readFileSync(f.pidFile, 'utf8').trim();
  assert.match(newPid, /^\d+$/);
  assert.match(f.read(f.procFile(newPid)), /abp-dns/, 'new core bound successfully');
  assert.match(f.calls(), /🟢 DNS 防护运行中 \[PID: \d+\]/);
  f.cleanup();
});

test('start cleans an orphan legacy core when agh.pid is missing', t => {
  const f = fixture(t);
  f.spawnOrphan(661, [`${shellPath(f.bin)}/AdGuardHome`, '-c', 'AdGuardHome.yaml']);

  const res = f.run(['start']);
  assert.equal(res.status, 0, res.stderr + '\n' + f.calls());
  assert.match(f.kills(), /^kill 661$/m);
  assert.equal(existsSync(f.procFile(661)), false);
  assert.match(f.calls(), /🟢 DNS 防护运行中/);
  f.cleanup();
});

test('stop cleans an orphan legacy core while ignoring a stale PID file', t => {
  const f = fixture(t);
  f.spawnOrphan(661, [`${shellPath(f.bin)}/AdGuardHome`, '-c', 'AdGuardHome.yaml']);
  f.setPid(5798);

  const res = f.run(['stop']);
  assert.equal(res.status, 0, res.stderr);
  assert.match(f.kills(), /^kill 661$/m);
  assert.equal(existsSync(f.procFile(661)), false);
  assert.match(f.calls(), /PID 文件失效，未终止其他进程/);
  assert.equal(existsSync(f.pidFile), false, 'stale PID file is cleaned');
  assert.match(f.calls(), /desc:🔴 已停止/);
  f.cleanup();
});

test('orphan scan never kills another module AdGuardHome by basename alone', t => {
  const f = fixture(t);
  f.spawnOrphan(661, ['/data/adb/other_module/bin/AdGuardHome', '-c', 'other.yaml']);
  f.spawnOrphan(662, [`${shellPath(f.bin)}/AdGuardHome`, '-c', 'AdGuardHome.yaml']);
  f.setPid(5798);

  const res = f.run(['start']);
  assert.equal(res.status, 0, res.stderr + '\n' + f.calls());
  assert.match(f.kills(), /^kill 662$/m, 'our orphan was stopped');
  assert.doesNotMatch(f.kills(), /kill 661/, 'unrelated module daemon untouched');
  assert.match(f.read(f.procFile(661)), /other_module/, 'other module still alive');
  assert.equal(existsSync(f.procFile(662)), false);
  assert.match(f.calls(), /🟢 DNS 防护运行中/);
  f.cleanup();
});

// A future v0.15.1 -> v0.15.2 upgrade leaves an older abp-dns in memory after
// a soft reboot. If agh.pid drifted, it holds 5591 exactly like the legacy
// AdGuardHome did, so the scan must cover both core families.
test('start reaps an orphan abp-dns when agh.pid drifted, then starts a fresh core', t => {
  const f = fixture(t);
  f.spawnOrphan(661, [`${shellPath(f.bin)}/abp-dns`, '-config', 'abp-dns.json']);
  f.setPid(5798);

  const res = f.run(['start']);
  assert.equal(res.status, 0, [
    res.stderr, f.calls(), 'KILLS:', f.kills(),
    'PROC:', readdirSync(f.proc).join(' '),
  ].join('\n'));
  assert.match(f.calls(), /核心切换前清理游离旧版 abp-dns \[PID: 661\]/);
  assert.match(f.kills(), /^kill 661$/m);
  assert.equal(existsSync(f.procFile(661)), false, 'orphan abp-dns exited before the new core');
  const newPid = readFileSync(f.pidFile, 'utf8').trim();
  assert.match(newPid, /^\d+$/);
  assert.match(f.read(f.procFile(newPid)), /abp-dns/, 'fresh core is live');
  assert.match(f.calls(), /🟢 DNS 防护运行中/);
  f.cleanup();
});

test('orphan scan never signals the confirmed running abp-dns in agh.pid', t => {
  const f = fixture(t);
  f.spawnProc(38870, [`${shellPath(f.bin)}/abp-dns`, '-config', 'abp-dns.json']);
  f.spawnOrphan(661, [`${shellPath(f.bin)}/AdGuardHome`, '-c', 'AdGuardHome.yaml']);

  const res = f.run(['start']);
  assert.equal(res.status, 0, res.stderr + '\n' + f.calls());
  assert.doesNotMatch(f.kills(), /kill 38870/, 'confirmed current instance untouched');
  assert.match(f.kills(), /^kill 661$/m, 'a second orphan is still reaped');
  assert.match(f.calls(), /abp-dns 已运行；检查 DNS 接管/);
  assert.equal(readFileSync(f.pidFile, 'utf8').trim(), '38870');
  assert.equal(existsSync(f.procFile(661)), false);
  f.cleanup();
});
