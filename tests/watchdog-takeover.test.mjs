import test from 'node:test';
import assert from 'node:assert/strict';
import {
  readFileSync, writeFileSync, appendFileSync, mkdirSync, chmodSync, mkdtempSync,
  rmSync, existsSync, symlinkSync, statSync, openSync, closeSync, readdirSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';

const serviceSource = readFileSync(new URL('../service.sh', import.meta.url), 'utf8');
const BOOT_ID = '11111111-2222-3333-4444-555555555555';
const OLD_BOOT_ID = '99999999-8888-7777-6666-555555555555';
const q = value => "'" + String(value).replaceAll("'", "'\\''") + "'";
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

async function waitFor(predicate, { timeout = 6000, interval = 25, message = 'condition' } = {}) {
  const deadline = Date.now() + timeout;
  let last;
  while (Date.now() < deadline) {
    try {
      last = await predicate();
      if (last) return last;
    } catch (error) {
      last = error;
    }
    await sleep(interval);
  }
  throw new Error(`Timed out waiting for ${message}; last=${last instanceof Error ? last.message : JSON.stringify(last)}`);
}

function procStat(pid) {
  try {
    const raw = readFileSync(`/proc/${pid}/stat`, 'utf8');
    const idx = raw.lastIndexOf(')');
    if (idx < 0) return null;
    const fields = raw.slice(idx + 2).trim().split(/\s+/);
    return {
      state: fields[0],
      ppid: Number(fields[1]),
      starttime: fields[19],
    };
  } catch {
    return null;
  }
}

function pidAlive(pid) {
  const stat = procStat(pid);
  return Boolean(stat && stat.state !== 'Z' && stat.state !== 'X' && stat.state !== 'x');
}

function procCmdline(pid) {
  try {
    return readFileSync(`/proc/${pid}/cmdline`, 'utf8').split('\0').filter(Boolean);
  } catch {
    return [];
  }
}

function procFds(pid) {
  const dir = `/proc/${pid}/fd`;
  try {
    return readdirSync(dir).map(name => ({ name, target: path.join(dir, name) }));
  } catch {
    return [];
  }
}

function fdHoldsFile(pid, file) {
  for (const { target } of procFds(pid)) {
    try {
      if (statSync(target).ino === statSync(file).ino && statSync(target).dev === statSync(file).dev) {
        return true;
      }
    } catch {
      // The FD or target can disappear while scanning a live process.
    }
  }
  return false;
}

function lockIsFree(lock) {
  if (!existsSync(lock)) return true;
  const result = spawnSync('flock', ['-n', lock, 'true'], { encoding: 'utf8', timeout: 5000 });
  return result.status === 0;
}

function parseMetaText(text) {
  const fields = {};
  const keys = [];
  for (const line of text.split('\n')) {
    if (!line) continue;
    const idx = line.indexOf('=');
    if (idx < 1) return null;
    const key = line.slice(0, idx);
    if (Object.hasOwn(fields, key)) return null;
    keys.push(key);
    fields[key] = line.slice(idx + 1);
  }
  return { fields, keys };
}

function readMetaFile(file) {
  try {
    const text = readFileSync(file, 'utf8');
    return { text, ...parseMetaText(text) };
  } catch {
    return null;
  }
}

function makeFixture(t, {
  versionCode = '66',
  bootId = BOOT_ID,
  bootSettings = 'boot_start_delay=0\nboot_network_wait=0\n',
  autostart = 'off',
} = {}) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-takeover-'));
  const mod = path.join(dir, 'mod');
  const agh = path.join(dir, 'agh');
  const realState = path.join(dir, 'real_state');
  const state = path.join(dir, 'state');
  const bin = path.join(dir, 'bin');
  const calls = path.join(dir, 'calls.log');
  const groups = [];

  for (const folder of [
    mod, path.join(mod, 'scripts'), agh, path.join(agh, 'bin'), path.join(agh, 'scripts'),
    path.join(agh, 'run'), realState, bin,
  ]) mkdirSync(folder, { recursive: true });
  symlinkSync(realState, state, 'dir');
  writeFileSync(calls, '');
  writeFileSync(path.join(realState, 'autostart'), autostart + '\n');
  writeFileSync(path.join(agh, 'settings.conf'), bootSettings);
  writeFileSync(path.join(mod, 'module.prop'),
    `id=bindhosts_personal\nversion=v0.15.1\nversionCode=${versionCode}\n`);
  const bootFile = path.join(dir, 'boot_id');
  writeFileSync(bootFile, bootId + '\n');

  const lock = path.join(state, 'watchdog.lock');
  const takeoverLock = path.join(state, 'watchdog-takeover.lock');
  const meta = path.join(agh, 'run', 'watchdog.meta');

  const bb = path.join(bin, 'bb');
  writeFileSync(bb, `#!/bin/sh
case "$1" in
  sh) shift; exec bash "$@" ;;
  *) exec "$@" ;;
esac
`);
  chmodSync(bb, 0o755);
  writeFileSync(path.join(bin, 'inotifyd'), `#!/bin/sh
printf 'inotifyd %s\\n' "$*" >> ${q(calls)}
exit 0
`);
  chmodSync(path.join(bin, 'inotifyd'), 0o755);
  writeFileSync(path.join(bin, 'getprop'), `#!/bin/sh
case "$1" in
  sys.boot_completed) printf '%s\\n' "\${GETPROP_BOOT_COMPLETED:-1}" ;;
  init.svc.bootanim) printf '%s\\n' "\${GETPROP_BOOTANIM:-stopped}" ;;
esac
`);
  chmodSync(path.join(bin, 'getprop'), 0o755);

  writeFileSync(path.join(mod, 'bindhosts.sh'), `#!/usr/bin/env bash
printf 'bindhosts %s\\n' "$*" >> ${q(calls)}
exit 0
`);
  chmodSync(path.join(mod, 'bindhosts.sh'), 0o755);
  writeFileSync(path.join(agh, 'scripts/tool.sh'), `#!/usr/bin/env bash
printf 'tool %s\\n' "$*" >> ${q(calls)}
exit 0
`);
  chmodSync(path.join(agh, 'scripts/tool.sh'), 0o755);
  writeFileSync(path.join(agh, 'scripts/iptables.sh'), `#!/usr/bin/env bash
printf 'iptables %s\\n' "$*" >> ${q(calls)}
echo absent
exit 1
`);
  chmodSync(path.join(agh, 'scripts/iptables.sh'), 0o755);
  writeFileSync(path.join(agh, 'scripts/vpn-compat.sh'), `#!/usr/bin/env bash
printf 'vpn-compat %s\\n' "$*" >> ${q(calls)}
exit 0
`);
  chmodSync(path.join(agh, 'scripts/vpn-compat.sh'), 0o755);

  writeFileSync(path.join(mod, 'scripts/compat.sh'), `BB=${q(bb)}
abp_mkdir_p() { mkdir -p "$@"; }
abp_append_history() { :; }
`);

  const env = {
    ...process.env,
    PATH: bin + path.delimiter + process.env.PATH,
    ABP_BOOT_ID_FILE: bootFile,
  };

  function remap(source) {
    return source
      .replaceAll('/data/adb/adblockpro', agh)
      .replaceAll('/data/adb/bindhosts_personal', state);
  }

  function writeService(modifier) {
    let source = serviceSource;
    if (modifier) source = modifier(source);
    const file = path.join(mod, 'service.sh');
    writeFileSync(file, remap(source));
    chmodSync(file, 0o755);
    return file;
  }

  function launchScript(file, args = [], extraEnv = {}, { log = 'service.log' } = {}) {
    const logFile = path.join(dir, log);
    const logFd = openSync(logFile, 'a');
    const child = spawn('bash', [file, ...args], {
      cwd: dir,
      env: { ...env, ...extraEnv },
      detached: true,
      stdio: ['ignore', logFd, logFd],
    });
    closeSync(logFd);
    groups.push(child.pid);
    child.on('error', () => {});
    const done = new Promise(resolve => {
      child.on('exit', (code, signal) => resolve({ pid: child.pid, code, signal }));
    });
    return { child, pid: child.pid, done, logFile };
  }

  function launchService(args = ['--watchdog'], extraEnv = {}, options = {}) {
    return launchScript(path.join(mod, 'service.sh'), args, extraEnv, { log: options.log || 'service.log' });
  }

  function startAbpDns() {
    const script = path.join(agh, 'bin', 'abp-dns');
    writeFileSync(script, '#!/usr/bin/env bash\nwhile :; do sleep 1; done\n');
    chmodSync(script, 0o755);
    const logFd = openSync(path.join(dir, 'abp-dns.log'), 'a');
    const child = spawn('bash', [script], {
      cwd: dir,
      env,
      detached: true,
      stdio: ['ignore', logFd, logFd],
    });
    closeSync(logFd);
    groups.push(child.pid);
    child.on('error', () => {});
    return child;
  }

  function writeOldWatchdog({ termMode = 'normal' } = {}) {
    const trapLine = termMode === 'ignore'
      ? "trap '' TERM"
      : termMode === 'transform'
        ? "trap 'exec sleep 30' TERM"
        : "trap 'exit 0' TERM";
    const file = path.join(mod, 'service.sh');
    writeFileSync(file, `#!/usr/bin/env bash
STATE=${q(state)}
mkdir -p "$STATE"
exec 9>"$STATE/watchdog.lock"
flock -n 9 || exit 9
${trapLine}
sleep 5 &
child=$!
echo $$ > "$STATE/old.pid"
echo "$child" > "$STATE/old.sleep.pid"
while :; do
  wait "$child"
  sleep 5 &
  child=$!
  echo "$child" > "$STATE/old.sleep.pid"
done
`);
    chmodSync(file, 0o755);
    return file;
  }

  async function startOldWatchdog(options = {}) {
    writeOldWatchdog(options);
    const launched = launchScript(path.join(mod, 'service.sh'), ['--watchdog'], {}, { log: 'old.log' });
    await waitFor(() => existsSync(path.join(state, 'old.pid')) &&
      existsSync(path.join(state, 'old.sleep.pid')) && !lockIsFree(lock), { message: 'old watchdog' });
    const pid = Number(readFileSync(path.join(state, 'old.pid'), 'utf8').trim());
    const sleepPid = Number(readFileSync(path.join(state, 'old.sleep.pid'), 'utf8').trim());
    await sleep(30);
    return { ...launched, pid, sleepPid };
  }

  function writeMeta(content) {
    mkdirSync(path.dirname(meta), { recursive: true });
    writeFileSync(meta, content);
  }

  function metaContent({ engine = 'abp-dns', boot = BOOT_ID, version = versionCode, pid, starttime }) {
    return [
      `engine=${engine}`,
      `boot_id=${boot}`,
      `version_code=${version}`,
      `pid=${pid}`,
      `starttime=${starttime}`,
      '',
    ].join('\n');
  }

  const cleanup = async () => {
    for (const pgid of groups) {
      try { process.kill(-pgid, 'SIGKILL'); } catch { /* already exited */ }
      try { process.kill(pgid, 'SIGKILL'); } catch { /* already exited */ }
    }
    await sleep(30);
    try { rmSync(dir, { recursive: true, force: true }); } catch { /* Windows/race tolerance */ }
  };
  t.after(cleanup);

  return {
    dir, mod, agh, state, realState, bin, calls, env, bootFile,
    bb, lock, takeoverLock, meta, callsFile: calls,
    writeService, launchService, launchScript, startOldWatchdog, writeOldWatchdog,
    startAbpDns, writeMeta, metaContent, remap, cleanup,
    log(name = 'service.log') {
      try { return readFileSync(path.join(dir, name), 'utf8'); } catch { return ''; }
    },
  };
}

async function waitNewWatchdog(f, { timeout = 6000 } = {}) {
  return waitFor(() => {
    const meta = readMetaFile(f.meta);
    if (!meta || !meta.fields) return false;
    const { fields, keys } = meta;
    if (keys.length !== 5) return false;
    if (fields.engine !== 'abp-dns') return false;
    if (fields.boot_id !== BOOT_ID) return false;
    if (fields.version_code !== '66') return false;
    const pid = Number(fields.pid);
    const stat = procStat(pid);
    if (!stat || stat.state === 'Z' || stat.starttime !== fields.starttime) return false;
    const args = procCmdline(pid);
    if (!args.includes(path.join(f.mod, 'service.sh'))) return false;
    if (!fdHoldsFile(pid, f.lock)) return false;
    return fields;
  }, { timeout, message: 'new watchdog monitor metadata' });
}

// ---------------------------------------------------------------------------
// 1. Legacy watchdog without watchdog.meta (symlinked STATE_DIR + inherited FD 9)
// ---------------------------------------------------------------------------
test('takeover: legacy watchdog without meta is replaced safely and writes two-phase meta', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog();
  assert.equal(fdHoldsFile(old.sleepPid, f.lock), true, 'legacy sleep child inherits FD 9');
  const lockIno = statSync(f.lock).ino;

  // Replace the module script in place, like an upgrade does.
  f.writeService();
  const result = f.launchService();
  await result.done;

  const fields = await waitNewWatchdog(f);
  assert.equal(statSync(f.lock).ino, lockIno, 'takeover keeps the original lock inode');
  assert.equal(fields.pid !== String(old.pid), true);
  assert.equal(fields.version_code, '66');
  assert.equal(fields.boot_id, BOOT_ID);
  assert.equal(statSync(f.meta).mode & 0o777, 0o600);
  assert.equal(readdirSync(path.dirname(f.meta)).some(name => name.includes('.tmp.')), false,
    'no temporary meta file is left behind');
  await waitFor(() => !pidAlive(old.pid), { message: 'old watchdog exit' });
  await waitFor(() => !pidAlive(old.sleepPid), { message: 'old sleep child exit' });
  assert.equal(lockIsFree(f.takeoverLock), true, 'takeover lock is released');
  assert.equal(fdHoldsFile(Number(fields.pid), f.lock), true, 'new monitor holds watchdog.lock');
  assert.match(readFileSync(f.calls, 'utf8'),
    new RegExp('^inotifyd ' + path.join(f.agh, 'scripts/inotify.sh').replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + ' ', 'm'),
    'inotifyd is launched with the exact runtime inotify.sh path');
});

// ---------------------------------------------------------------------------
// 2. Expired meta: old version_code / old boot_id / old engine
// ---------------------------------------------------------------------------
for (const [name, variant] of [
  ['old version_code', { version: '65' }],
  ['old boot_id', { boot: OLD_BOOT_ID }],
  ['old engine', { engine: 'AdGuardHome' }],
]) {
  test(`takeover: expired watchdog.meta (${name}) is taken over`, async t => {
    const f = makeFixture(t);
    const old = await f.startOldWatchdog();
    const oldStat = procStat(old.pid);
    assert.ok(oldStat);
    f.writeMeta(f.metaContent({
      engine: variant.engine ?? 'abp-dns',
      boot: variant.boot ?? BOOT_ID,
      version: variant.version ?? '66',
      pid: old.pid,
      starttime: oldStat.starttime,
    }));
    const metaBefore = readFileSync(f.meta, 'utf8');

    f.writeService();
    const result = f.launchService();
    await result.done;

    const fields = await waitNewWatchdog(f);
    assert.notEqual(fields.pid, String(old.pid));
    assert.notEqual(readFileSync(f.meta, 'utf8'), metaBefore);
    await waitFor(() => !pidAlive(old.pid), { message: 'old watchdog exit' });
    await waitFor(() => !pidAlive(old.sleepPid), { message: 'old sleep child exit' });
    assert.equal(lockIsFree(f.takeoverLock), true);
  });
}

// ---------------------------------------------------------------------------
// 3. Current-version valid meta: no takeover, old watchdog stays untouched
// ---------------------------------------------------------------------------
test('takeover: current-version valid meta prevents takeover and keeps the running watchdog', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog();
  const oldStat = procStat(old.pid);
  f.writeMeta(f.metaContent({ pid: old.pid, starttime: oldStat.starttime }));
  const metaBefore = readFileSync(f.meta, 'utf8');

  f.writeService();
  const result = f.launchService();
  const exit = await result.done;

  assert.equal(exit.code, 0);
  assert.equal(pidAlive(old.pid), true, 'current-version watchdog must remain alive');
  assert.equal(pidAlive(old.sleepPid), true);
  assert.equal(fdHoldsFile(old.pid, f.lock), true, 'old watchdog still holds the lock');
  assert.equal(readFileSync(f.meta, 'utf8'), metaBefore, 'meta is unchanged');
  assert.equal(lockIsFree(f.takeoverLock), true);
  assert.equal(readdirSync(path.dirname(f.meta)).some(name => name.includes('.tmp.')), false);
});

// ---------------------------------------------------------------------------
// 4. Same-version protection with dead Phase-1 meta PID and live child holder
// ---------------------------------------------------------------------------
test('takeover: same-version meta with dead parent PID does not kill the live lock-holding child', async t => {
  const f = makeFixture(t);
  const script = path.join(f.mod, 'service.sh');
  writeFileSync(script, `#!/usr/bin/env bash
STATE=${q(f.state)}
META=${q(f.meta)}
exec 9>"$STATE/watchdog.lock"
flock -n 9 || exit 9
starttime=$(awk '{ buf = buf $0 "\\n" } END { sub(/^.*\\)[[:space:]]+/, "", buf); gsub(/[[:space:]]+$/, "", buf); split(buf, f, /[[:space:]]+/); print f[20] }' /proc/$$/stat)
printf 'engine=abp-dns\\nboot_id=%s\\nversion_code=66\\npid=%s\\nstarttime=%s\\n' ${q(BOOT_ID)} "$$" "$starttime" > "$META.tmp.$$"
chmod 600 "$META.tmp.$$"
mv -f "$META.tmp.$$" "$META"
(
  while :; do sleep 5; done
) >/dev/null 2>&1 &
echo $! > "$STATE/holder.pid"
exit 0
`);
  chmodSync(script, 0o755);
  const phase1 = f.launchScript(script, [], {}, { log: 'phase1.log' });
  const phase1Exit = await phase1.done;
  assert.equal(phase1Exit.code, 0);
  await waitFor(() => existsSync(path.join(f.state, 'holder.pid')) && existsSync(f.meta));
  const holderPid = Number(readFileSync(path.join(f.state, 'holder.pid'), 'utf8').trim());
  const meta = readMetaFile(f.meta);
  const deadPid = Number(meta.fields.pid);
  assert.equal(meta.fields.engine, 'abp-dns');
  assert.equal(meta.fields.boot_id, BOOT_ID);
  assert.equal(meta.fields.version_code, '66');
  assert.equal(deadPid, phase1.pid, 'Phase 1 meta points at the exited parent');
  assert.equal(pidAlive(deadPid), false);
  assert.equal(pidAlive(holderPid), true);
  assert.equal(fdHoldsFile(holderPid, f.lock), true, 'background child holds watchdog.lock');

  f.writeService();
  const result = f.launchService();
  const exit = await result.done;

  assert.equal(exit.code, 0);
  assert.equal(pidAlive(holderPid), true, 'live current-version child must not be killed');
  assert.equal(fdHoldsFile(holderPid, f.lock), true);
  assert.equal(readFileSync(f.meta, 'utf8'), meta.text, 'same-version meta is not overwritten');
  assert.equal(lockIsFree(f.takeoverLock), true);
});

// ---------------------------------------------------------------------------
// 5. PID reuse: meta PID belongs to an unrelated process (mismatched starttime)
// ---------------------------------------------------------------------------
test('takeover: reused meta PID is never killed even when another old watchdog holds the lock', async t => {
  const f = makeFixture(t);
  const unrelatedScript = path.join(f.dir, 'unrelated.sh');
  writeFileSync(unrelatedScript, '#!/usr/bin/env bash\nwhile :; do sleep 1; done\n');
  chmodSync(unrelatedScript, 0o755);
  const logFd = openSync(path.join(f.dir, 'unrelated.log'), 'a');
  const unrelated = spawn('bash', [unrelatedScript], {
    cwd: f.dir, env: f.env, detached: true, stdio: ['ignore', logFd, logFd],
  });
  closeSync(logFd);
  unrelated.on('error', () => {});
  // Track the unrelated process for cleanup through the fixture's cleanup hook by
  // killing it from t.after registered earlier? Register our own extra cleanup.
  t.after(() => { try { process.kill(-unrelated.pid, 'SIGKILL'); } catch {} });
  await waitFor(() => pidAlive(unrelated.pid));

  const old = await f.startOldWatchdog();
  const unreachableStart = procStat(unrelated.pid).starttime;
  const fakeOldStart = String(Number(unreachableStart) + 100000);
  f.writeMeta(f.metaContent({
    version: '65',
    pid: unrelated.pid,
    starttime: fakeOldStart,
  }));

  f.writeService();
  const result = f.launchService();
  await result.done;

  await waitFor(() => !pidAlive(old.pid), { message: 'old watchdog replaced' });
  await waitNewWatchdog(f);
  assert.equal(pidAlive(unrelated.pid), true, 'reused PID process must survive');
  assert.equal(procStat(unrelated.pid).starttime, unreachableStart);
  assert.equal(lockIsFree(f.takeoverLock), true);
});

// ---------------------------------------------------------------------------
// 6. Corrupt watchdog.meta: strict parsing and independent verification
// ---------------------------------------------------------------------------
const corruptMetas = {
  truncated: 'engine=abp-dns\nboot_id=' + BOOT_ID + '\n',
  garbage: '\x00\x01not a meta file\n%%%\n',
  'duplicate key': [
    'engine=abp-dns', 'engine=abp-dns', 'boot_id=' + BOOT_ID,
    'version_code=66', 'pid=1', 'starttime=1', '',
  ].join('\n'),
};

for (const [name, content] of Object.entries(corruptMetas)) {
  test(`takeover: corrupt meta (${name}) with a real old watchdog is replaced via independent checks`, async t => {
    const f = makeFixture(t);
    const old = await f.startOldWatchdog();
    f.writeMeta(content);

    f.writeService();
    const result = f.launchService();
    await result.done;

    const fields = await waitNewWatchdog(f);
    assert.equal(fields.engine, 'abp-dns');
    assert.notEqual(fields.pid, String(old.pid));
    await waitFor(() => !pidAlive(old.pid));
    assert.equal(lockIsFree(f.takeoverLock), true);
  });
}

test('takeover: corrupt meta with an unrelated lock holder degrades safely without killing or deleting', async t => {
  const f = makeFixture(t);
  const holderScript = path.join(f.dir, 'unknown-holder.sh');
  writeFileSync(holderScript, `#!/usr/bin/env bash
STATE=${q(f.state)}
exec 9>"$STATE/watchdog.lock"
flock -n 9 || exit 9
echo $$ > "$STATE/unknown.pid"
exec sleep 30
`);
  chmodSync(holderScript, 0o755);
  f.writeMeta(corruptMetas['duplicate key']);
  const metaBefore = readFileSync(f.meta, 'utf8');
  const holder = f.launchScript(holderScript, [], {}, { log: 'unknown.log' });
  await waitFor(() => existsSync(path.join(f.state, 'unknown.pid')) && !lockIsFree(f.lock));
  const holderPid = Number(readFileSync(path.join(f.state, 'unknown.pid'), 'utf8').trim());
  const lockIno = statSync(f.lock).ino;

  f.writeService();
  const result = f.launchService();
  await result.done;

  assert.equal(holderPid && pidAlive(holderPid), true, 'unknown holder stays alive');
  assert.equal(statSync(f.lock).ino, lockIno, 'watchdog.lock is never deleted or replaced');
  assert.equal(fdHoldsFile(holderPid, f.lock), true);
  assert.equal(readFileSync(f.meta, 'utf8'), metaBefore, 'meta is not overwritten');
  assert.equal(lockIsFree(f.takeoverLock), true);
});

// ---------------------------------------------------------------------------
// 7. Concurrent new takeover attempts serialize on watchdog-takeover.lock
// ---------------------------------------------------------------------------
test('takeover: two concurrent new services serialize and produce a single watchdog', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog({ termMode: 'ignore' });
  f.writeMeta(f.metaContent({
    version: '65', pid: old.pid, starttime: procStat(old.pid).starttime,
  }));

  f.writeService();
  const first = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '4', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '10',
  });
  await waitFor(() => !lockIsFree(f.takeoverLock), { message: 'first takeover holds takeover.lock' });
  const second = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '4', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '10',
  });
  await second.done;
  await first.done;

  const fields = await waitNewWatchdog(f);
  await waitFor(() => !pidAlive(old.pid), { message: 'old watchdog killed' });
  assert.equal(lockIsFree(f.takeoverLock), true, 'takeover lock released');

  // Only the single new monitor with the meta PID may hold the lock.
  const holders = [];
  for (const entry of readdirSync('/proc')) {
    if (!/^[0-9]+$/.test(entry)) continue;
    const pid = Number(entry);
    if (!pidAlive(pid)) continue;
    if (procCmdline(pid).includes(path.join(f.mod, 'service.sh')) && fdHoldsFile(pid, f.lock)) {
      holders.push(pid);
    }
  }
  assert.deepEqual(holders, [Number(fields.pid)], 'exactly one new watchdog holds the lock');
});

// ---------------------------------------------------------------------------
// 8. Old watchdog exits on TERM; new service keeps the original lock inode
// ---------------------------------------------------------------------------
test('takeover: old watchdog dies on TERM and the lock file inode is preserved', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog({ termMode: 'normal' });
  const lockIno = statSync(f.lock).ino;
  const oldIno = statSync(old.sleepPid ? `/proc/${old.sleepPid}` : f.lock).ino;

  f.writeService();
  const result = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '10', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '10',
  });
  await result.done;

  const fields = await waitNewWatchdog(f);
  await waitFor(() => !pidAlive(old.pid));
  assert.equal(statSync(f.lock).ino, lockIno, 'watchdog.lock inode is unchanged');
  assert.equal(Number(fields.pid) !== old.pid, true);
  assert.ok(oldIno > 0);
});

// ---------------------------------------------------------------------------
// 9. TERM-ignoring watchdog: conditional KILL after re-verification; refuse KILL when identity changes
// ---------------------------------------------------------------------------
test('takeover: TERM-ignoring watchdog is re-verified before KILL and replaced', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog({ termMode: 'ignore' });
  const oldStart = procStat(old.pid).starttime;

  f.writeService();
  const result = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '2', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '15',
  });
  await result.done;

  const fields = await waitNewWatchdog(f);
  await waitFor(() => !pidAlive(old.pid), { message: 'TERM-ignoring watchdog killed' });
  await waitFor(() => !pidAlive(old.sleepPid), { message: 'TERM-ignoring sleep child killed' });
  assert.notEqual(fields.pid, String(old.pid));
  assert.equal(fdHoldsFile(Number(fields.pid), f.lock), true);
  assert.equal(procStat(old.pid), null, 'or dead');
  assert.ok(oldStart);
});

test('takeover: no KILL when the target identity changes during the TERM timeout', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog({ termMode: 'transform' });
  const oldPid = old.pid;
  const lockIno = statSync(f.lock).ino;

  f.writeService();
  const result = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '3', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '3',
  });
  await result.done;

  // The target exec'd `sleep 30` after TERM: its cmdline no longer matches
  // service.sh, so the timeout re-verification must refuse to SIGKILL it.
  await waitFor(() => {
    const args = procCmdline(oldPid);
    return args.length > 0 && !args.includes(path.join(f.mod, 'service.sh'));
  }, { message: 'target identity changed' });
  assert.equal(pidAlive(oldPid), true, 'changed-identity target was not KILLed');
  assert.equal(lockIsFree(f.lock), false, 'watchdog.lock is still held; never deleted');
  assert.equal(statSync(f.lock).ino, lockIno);
  assert.equal(existsSync(f.meta), false, 'failed takeover does not write meta');
  assert.equal(lockIsFree(f.takeoverLock), true, 'takeover lock released on failure');
});

// ---------------------------------------------------------------------------
// 10. Restricted /proc information: fail closed, no kill, no lock deletion, no meta rewrite
// ---------------------------------------------------------------------------
for (const mode of ['nonexistent-root', 'missing-cmdline', 'missing-fd', 'complete-fake-root']) {
  test(`takeover: restricted procfs (${mode}) aborts safely without touching lock or meta`, async t => {
    const f = makeFixture(t);
    const old = await f.startOldWatchdog();
    const oldStat = procStat(old.pid);
    f.writeMeta(f.metaContent({
      version: '65', pid: old.pid, starttime: oldStat.starttime,
    }));
    const metaBefore = readFileSync(f.meta, 'utf8');
    const lockIno = statSync(f.lock).ino;

    let fakeRoot = path.join(f.dir, 'no-such-proc');
    if (mode !== 'nonexistent-root') {
      fakeRoot = path.join(f.dir, 'fake-proc');
      mkdirSync(fakeRoot, { recursive: true });
      const wrapper = path.join(f.dir, 'proc-wrapper.sh');
      writeFileSync(wrapper, `#!/usr/bin/env bash
fake=${q(fakeRoot)}
self="$fake/$$"
mkdir -p "$self/fd"
cp /proc/$$/stat "$self/stat" 2>/dev/null || true
cp /proc/$$/cmdline "$self/cmdline" 2>/dev/null || true
case ${q(mode)} in
  missing-cmdline) rm -f "$self/cmdline" ;;
  missing-fd) chmod 000 "$self/fd" ;;
esac
exec bash ${q(path.join(f.mod, 'service.sh'))} --watchdog
`);
      chmodSync(wrapper, 0o755);
      f.writeService();
      const logFd = openSync(path.join(f.dir, 'service.log'), 'a');
      const child = spawn('bash', [wrapper], {
        cwd: f.dir,
        env: { ...f.env, ABP_PROC_ROOT: fakeRoot },
        detached: true,
        stdio: ['ignore', logFd, logFd],
      });
      closeSync(logFd);
      child.on('error', () => {});
      await new Promise(resolve => child.on('exit', resolve));
      // Register for cleanup after test even if wrapper/group is already gone.
      t.after(() => { try { process.kill(-child.pid, 'SIGKILL'); } catch {} });
    } else {
      f.writeService();
      const result = f.launchService(['--watchdog'], { ABP_PROC_ROOT: fakeRoot });
      await result.done;
    }

    assert.equal(pidAlive(old.pid), true, 'old watchdog must not be killed');
    await waitFor(() => pidAlive(old.pid));
    assert.equal(fdHoldsFile(old.pid, f.lock), true);
    assert.equal(statSync(f.lock).ino, lockIno, 'lock file is not deleted/replaced');
    assert.equal(readFileSync(f.meta, 'utf8'), metaBefore, 'meta is not overwritten');
    assert.equal(lockIsFree(f.takeoverLock), true);
  });
}

// ---------------------------------------------------------------------------
// 11. Unknown lock holder: never delete watchdog.lock, never overwrite meta
// ---------------------------------------------------------------------------
test('takeover: unknown process holding watchdog.lock is left alone and lock is not removed', async t => {
  const f = makeFixture(t);
  const script = path.join(f.dir, 'unknown-holder.sh');
  writeFileSync(script, `#!/usr/bin/env bash
STATE=${q(f.state)}
exec 9>"$STATE/watchdog.lock"
flock -n 9 || exit 9
echo $$ > "$STATE/unknown.pid"
exec sleep 30
`);
  chmodSync(script, 0o755);
  const launched = f.launchScript(script, [], {}, { log: 'unknown.log' });
  await waitFor(() => existsSync(path.join(f.state, 'unknown.pid')) && !lockIsFree(f.lock));
  const holderPid = Number(readFileSync(path.join(f.state, 'unknown.pid'), 'utf8').trim());
  f.writeMeta(f.metaContent({ version: '65', pid: holderPid, starttime: '1' }));
  const metaBefore = readFileSync(f.meta, 'utf8');
  const lockIno = statSync(f.lock).ino;

  f.writeService();
  const result = f.launchService();
  await result.done;

  assert.equal(pidAlive(holderPid), true);
  assert.equal(existsSync(f.lock), true, 'watchdog.lock still exists');
  assert.equal(statSync(f.lock).ino, lockIno);
  assert.equal(lockIsFree(f.lock), false, 'watchdog.lock remains locked');
  assert.equal(readFileSync(f.meta, 'utf8'), metaBefore);
  assert.equal(lockIsFree(f.takeoverLock), true);
  assert.ok(launched.pid);
});

test('takeover: anomalous lock path (directory) is never deleted and meta stays untouched', async t => {
  const f = makeFixture(t);
  mkdirSync(f.lock);
  f.writeMeta(f.metaContent({ version: '65', pid: 999999, starttime: '1' }));
  const metaBefore = readFileSync(f.meta, 'utf8');

  f.writeService();
  const result = f.launchService();
  await result.done;

  assert.equal(existsSync(f.lock), true);
  assert.equal(statSync(f.lock).isDirectory(), true, 'anomalous lock path is left untouched');
  assert.equal(readFileSync(f.meta, 'utf8'), metaBefore);
  assert.equal(lockIsFree(f.takeoverLock), true);
});

// ---------------------------------------------------------------------------
// 12. New service crashes during takeover: takeover.lock released, no double watchdog
// ---------------------------------------------------------------------------
test('takeover: crashed updater releases takeover.lock and a later update still succeeds once', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog({ termMode: 'ignore' });
  f.writeMeta(f.metaContent({
    version: '65', pid: old.pid, starttime: procStat(old.pid).starttime,
  }));

  f.writeService();
  const crashing = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '50', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '10',
  });
  await waitFor(() => !lockIsFree(f.takeoverLock), { message: 'crashing updater holds takeover.lock' });
  try { process.kill(-crashing.pid, 'SIGKILL'); } catch { /* group */ }
  try { process.kill(crashing.pid, 'SIGKILL'); } catch { /* process */ }
  await crashing.done;
  await waitFor(() => lockIsFree(f.takeoverLock), { message: 'takeover.lock released after crash' });
  await sleep(80);
  assert.equal(pidAlive(old.pid), true, 'old watchdog survived the crashed updater');

  const result = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '2', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '15',
  });
  await result.done;
  const fields = await waitNewWatchdog(f);
  await waitFor(() => !pidAlive(old.pid));
  const holders = [];
  for (const entry of readdirSync('/proc')) {
    if (!/^[0-9]+$/.test(entry)) continue;
    const pid = Number(entry);
    if (!pidAlive(pid)) continue;
    if (procCmdline(pid).includes(path.join(f.mod, 'service.sh')) && fdHoldsFile(pid, f.lock)) {
      holders.push(pid);
    }
  }
  assert.deepEqual(holders, [Number(fields.pid)], 'no duplicate watchdog after recovery');
  assert.equal(lockIsFree(f.takeoverLock), true);
});

// ---------------------------------------------------------------------------
// 13. abp-dns core process survives takeover untouched
// ---------------------------------------------------------------------------
test('takeover: running abp-dns process keeps its PID and stays alive across takeover', async t => {
  const f = makeFixture(t);
  const core = f.startAbpDns();
  await waitFor(() => pidAlive(core.pid));
  writeFileSync(path.join(f.agh, 'bin', 'agh.pid'), core.pid + '\n');
  const coreStart = procStat(core.pid).starttime;
  const old = await f.startOldWatchdog();

  f.writeService();
  const result = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '3', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '10',
  });
  await result.done;

  await waitNewWatchdog(f);
  await waitFor(() => !pidAlive(old.pid));
  assert.equal(pidAlive(core.pid), true, 'abp-dns process is still alive');
  assert.equal(procStat(core.pid).starttime, coreStart, 'abp-dns process is the same instance');
});

// ---------------------------------------------------------------------------
// 14. Two-phase metadata interruption scenarios and Phase 2 write failure
// ---------------------------------------------------------------------------
test('takeover: Phase 1 meta survives parent exit before monitor start; next start acquires normally', async t => {
  const f = makeFixture(t, {
    autostart: 'on',
    bootSettings: 'boot_start_delay=30\nboot_network_wait=0\n',
  });
  f.writeService();
  const first = f.launchService([]);
  await waitFor(() => {
    if (!existsSync(f.meta)) return false;
    const meta = readMetaFile(f.meta);
    return meta && meta.fields && meta.fields.pid === String(first.pid);
  }, { message: 'Phase 1 meta with parent PID' });
  const phase1Text = readFileSync(f.meta, 'utf8');
  const phase1 = parseMetaText(phase1Text);
  assert.equal(phase1.fields.engine, 'abp-dns');
  assert.equal(phase1.fields.boot_id, BOOT_ID);
  assert.equal(phase1.fields.version_code, '66');
  assert.equal(phase1.fields.pid, String(first.pid));
  assert.equal(phase1.fields.starttime, procStat(first.pid).starttime);
  assert.equal(fdHoldsFile(first.pid, f.lock), true);

  process.kill(first.pid, 'SIGKILL');
  await first.done;
  // The boot-wait sleep child must not inherit FD 9, so killing the parent releases the lock.
  await waitFor(() => lockIsFree(f.lock), { message: 'lock released after parent exit' });
  assert.equal(readFileSync(f.meta, 'utf8'), phase1Text);

  const next = f.launchService();
  await next.done;
  const fields = await waitNewWatchdog(f);
  assert.notEqual(fields.pid, String(first.pid));
  assert.equal(fdHoldsFile(Number(fields.pid), f.lock), true);
});

test('takeover: parent dies after fork before Phase 2; same-version meta protects live monitor', async t => {
  const f = makeFixture(t);
  const pauseBase = path.join(f.dir, 'pause-phase2');
  const pauseSnippet = `watchdog_pid=$!
if [ -n "\${ABP_TEST_PAUSE_PHASE2:-}" ]; then
  printf '%s\\n' "$$" > "\${ABP_TEST_PAUSE_PHASE2}.parent"
  printf '%s\\n' "$watchdog_pid" > "\${ABP_TEST_PAUSE_PHASE2}.monitor"
  : > "\${ABP_TEST_PAUSE_PHASE2}.ready"
  while [ ! -f "\${ABP_TEST_PAUSE_PHASE2}" ]; do sleep 0.05 9>&- 8>&- 2>/dev/null || true; done
fi
`;
  const pauseTransform = source => source.replace('watchdog_pid=$!\n', () => pauseSnippet);
  f.writeService(pauseTransform);
  const launched = f.launchService(['--watchdog'], { ABP_TEST_PAUSE_PHASE2: pauseBase });
  await waitFor(() => existsSync(path.join(f.mod, 'service.sh')) && existsSync(pauseBase + '.ready'),
    { message: 'Phase 2 pause reached' });
  const parentPid = Number(readFileSync(pauseBase + '.parent', 'utf8').trim());
  const monitorPid = Number(readFileSync(pauseBase + '.monitor', 'utf8').trim());
  assert.equal(parentPid, launched.pid);
  assert.equal(pidAlive(monitorPid), true);
  assert.equal(fdHoldsFile(monitorPid, f.lock), true);
  const phase1 = readMetaFile(f.meta);
  assert.equal(phase1.fields.pid, String(parentPid), 'meta still has Phase 1 parent PID');
  const metaBefore = readFileSync(f.meta, 'utf8');

  process.kill(parentPid, 'SIGKILL');
  await launched.done;
  await waitFor(() => !pidAlive(parentPid));
  assert.equal(pidAlive(monitorPid), true, 'monitor child survives crashed parent');
  assert.equal(fdHoldsFile(monitorPid, f.lock), true);

  // Next new service must honor same-version metadata even though meta.pid is dead
  // and must not kill the actual lock-holding monitor child.
  const next = f.launchService();
  await next.done;
  assert.equal(pidAlive(monitorPid), true, 'current-version monitor is not killed');
  assert.equal(fdHoldsFile(monitorPid, f.lock), true);
  assert.equal(readFileSync(f.meta, 'utf8'), metaBefore);
  assert.equal(lockIsFree(f.takeoverLock), true);
});

test('takeover: Phase 2 atomic write failure keeps the existing meta and leaves no temp file', async t => {
  const f = makeFixture(t);
  const pauseBase = path.join(f.dir, 'pause-write');
  const pauseSnippet = `watchdog_pid=$!
if [ -n "\${ABP_TEST_PAUSE_PHASE2:-}" ]; then
  printf '%s\\n' "$$" > "\${ABP_TEST_PAUSE_PHASE2}.parent"
  printf '%s\\n' "$watchdog_pid" > "\${ABP_TEST_PAUSE_PHASE2}.monitor"
  : > "\${ABP_TEST_PAUSE_PHASE2}.ready"
  while [ ! -f "\${ABP_TEST_PAUSE_PHASE2}" ]; do sleep 0.05 9>&- 8>&- 2>/dev/null || true; done
fi
`;
  const pauseTransform = source => source.replace('watchdog_pid=$!\n', () => pauseSnippet);
  f.writeService(pauseTransform);
  const launched = f.launchService(['--watchdog'], { ABP_TEST_PAUSE_PHASE2: pauseBase });
  await waitFor(() => existsSync(pauseBase + '.ready'), { message: 'pause reached' });
  const metaBefore = readFileSync(f.meta, 'utf8');
  const parentPid = Number(readFileSync(pauseBase + '.parent', 'utf8').trim());
  const monitorPid = Number(readFileSync(pauseBase + '.monitor', 'utf8').trim());
  assert.equal(parseMetaText(metaBefore).fields.pid, String(parentPid));

  const metaDir = path.dirname(f.meta);
  chmodSync(metaDir, 0o500);
  writeFileSync(pauseBase, 'go\n');
  const exit = await launched.done;
  chmodSync(metaDir, 0o755);

  assert.equal(exit.code, 0);
  assert.equal(readFileSync(f.meta, 'utf8'), metaBefore, 'existing valid meta is not corrupted');
  assert.equal(readdirSync(metaDir).some(name => name.includes('.tmp.')), false,
    'failed Phase 2 cleans its temporary file');
  assert.equal(pidAlive(monitorPid), true, 'monitor remains alive after parent write failure');
  assert.equal(fdHoldsFile(monitorPid, f.lock), true);
});

test('takeover: monitor exiting immediately after fork leaves no lock and next startup succeeds', async t => {
  const f = makeFixture(t);
  const exitTransform = source => source.replace(
    '  exec 8>&- 2>/dev/null || true\n  AGH=/data/adb/adblockpro',
    '  exec 8>&- 2>/dev/null || true\n  [ -z "${ABP_TEST_MONITOR_EXIT:-}" ] || exit 0\n  AGH=/data/adb/adblockpro',
  );
  f.writeService(exitTransform);
  const first = f.launchService(['--watchdog'], { ABP_TEST_MONITOR_EXIT: '1' });
  await first.done;

  // Phase 2 must not overwrite meta with the instantly-dead monitor PID.
  const metaAfterFirst = readMetaFile(f.meta);
  assert.ok(metaAfterFirst && metaAfterFirst.fields);
  assert.equal(metaAfterFirst.fields.pid, String(first.pid),
    'meta retains the Phase 1 PID instead of the dead monitor PID');
  await waitFor(() => lockIsFree(f.lock), { message: 'no residual lock after instant monitor exit' });
  assert.equal(readdirSync(path.dirname(f.meta)).some(name => name.includes('.tmp.')), false);

  // Next normal startup acquires the lock directly and launches a real monitor.
  f.writeService();
  const second = f.launchService(['--watchdog']);
  await second.done;
  const fields = await waitNewWatchdog(f);
  assert.notEqual(fields.pid, String(first.pid));
  assert.equal(fdHoldsFile(Number(fields.pid), f.lock), true);
});

// ---------------------------------------------------------------------------
// 15. /proc/<pid>/stat parsing with spaces and multiple parentheses in comm
// ---------------------------------------------------------------------------
function extractHelpers() {
  const start = serviceSource.indexOf('ABP_PROC_ROOT="${ABP_PROC_ROOT:-/proc}"');
  const end = serviceSource.indexOf('abp_mkdir_p "$STATE_DIR" >/dev/null 2>&1 || true', start);
  assert.ok(start >= 0 && end > start, 'watchdog helper block exists');
  return serviceSource.slice(start, end);
}

function runHelper(fakeRoot, command) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-takeover-helper-'));
  try {
    const script = path.join(dir, 'run.sh');
    writeFileSync(script, `#!/usr/bin/env bash
BB=${q(path.join(dir, 'bb'))}
MODDIR=${q(path.join(dir, 'mod'))}
STATE_DIR=${q(path.join(dir, 'state'))}
ABP_PROC_ROOT=${q(fakeRoot)}
${extractHelpers()}
${command}
`);
    writeFileSync(path.join(dir, 'bb'), '#!/bin/sh\nexec "$@"\n');
    chmodSync(path.join(dir, 'bb'), 0o755);
    mkdirSync(path.join(dir, 'mod'), { recursive: true });
    mkdirSync(path.join(dir, 'state'), { recursive: true });
    return spawnSync('bash', [script], { encoding: 'utf8', timeout: 10000 });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

test('proc stat parser: greedy paren handling extracts PPID field 4 and starttime field 22', () => {
  const fake = mkdtempSync(path.join(tmpdir(), 'abp-takeover-proc-'));
  try {
    const pidDir = path.join(fake, '1234');
    mkdirSync(pidDir, { recursive: true });
    const after = [
      'S', '4321',
      ...Array.from({ length: 17 }, (_, i) => String(i + 2)),
      '98765', '21', '22', '23', '24',
    ];
    // Sanity: array[0]=state -> f[1], array[1]=ppid -> f[2], array[19]=starttime -> f[20].
    assert.equal(after.length, 24);
    assert.equal(after[19], '98765');
    writeFileSync(path.join(pidDir, 'stat'),
      `1234 (my (weird) proc) ${after.join(' ')}\n`);
    let result = runHelper(fake, 'abp_watchdog_proc_stat 1234');
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout.trim(), '4321 98765');

    // Newline inside comm must still be handled by the greedy last-' ) ' parser.
    writeFileSync(path.join(pidDir, 'stat'),
      `1234 (my\n(weird) proc) ${after.join(' ')}\n`);
    result = runHelper(fake, 'abp_watchdog_proc_stat 1234');
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout.trim(), '4321 98765');

    const starttimeResult = runHelper(fake, 'abp_watchdog_proc_starttime 1234');
    assert.equal(starttimeResult.status, 0, starttimeResult.stderr);
    assert.equal(starttimeResult.stdout.trim(), '98765');

    // Malformed records fail closed.
    writeFileSync(path.join(pidDir, 'stat'), '1234 broken stat line\n');
    result = runHelper(fake, 'abp_watchdog_proc_stat 1234');
    assert.notEqual(result.status, 0);

    writeFileSync(path.join(pidDir, 'stat'),
      `1234 (ok) ${after.map((v, i) => i === 19 ? 'not-a-number' : v).join(' ')}\n`);
    result = runHelper(fake, 'abp_watchdog_proc_stat 1234');
    assert.notEqual(result.status, 0);
  } finally {
    rmSync(fake, { recursive: true, force: true });
  }
});

// ---------------------------------------------------------------------------
// 16. Exact NUL-separated cmdline matching boundaries
// ---------------------------------------------------------------------------
test('cmdline matcher: exact service.sh argv forms and rejection boundaries', () => {
  const fake = mkdtempSync(path.join(tmpdir(), 'abp-takeover-cmdline-'));
  try {
    const mod = path.join(fake, 'mod');
    mkdirSync(mod, { recursive: true });
    const target = path.join(mod, 'service.sh');
    const pidDir = path.join(fake, 'proc', '555');
    mkdirSync(pidDir, { recursive: true });
    const cmdFile = path.join(pidDir, 'cmdline');

    const accepted = [
      ['target directly', [target]],
      ['sh target', ['sh', target]],
      ['system sh target --watchdog', ['/system/bin/sh', target, '--watchdog']],
      ['bash -x target --watchdog', ['bash', '-x', target, '--watchdog']],
      ['mksh target', ['mksh', target]],
      ['busybox sh target', ['busybox', 'sh', target]],
      ['system busybox sh -e target --watchdog', ['/system/bin/busybox', 'sh', '-e', target, '--watchdog']],
    ];
    for (const [name, args] of accepted) {
      // runHelper creates its own temp dir and MODDIR, so use the real service match test
      // by pointing MODDIR to this fake mod through a dedicated helper invocation.
      const script = path.join(fake, `helper-${Math.random().toString(16).slice(2)}.sh`);
      writeFileSync(script, `#!/usr/bin/env bash
BB=${q(path.join(fake, 'bb'))}
MODDIR=${q(mod)}
STATE_DIR=${q(path.join(fake, 'state'))}
ABP_PROC_ROOT=${q(path.join(fake, 'proc'))}
${extractHelpers()}
abp_watchdog_cmdline_is_service 555
`);
      writeFileSync(path.join(fake, 'bb'), '#!/bin/sh\nexec "$@"\n');
      chmodSync(path.join(fake, 'bb'), 0o755);
      mkdirSync(path.join(fake, 'state'), { recursive: true });
      writeFileSync(cmdFile, Buffer.concat(args.flatMap(arg => [Buffer.from(arg), Buffer.from([0])])));
      const result = spawnSync('bash', [script], { encoding: 'utf8', timeout: 10000 });
      assert.equal(result.status, 0, `expected accepted: ${name}; stderr=${result.stderr}`);
    }

    const rejected = [
      ['sh -c', ['sh', '-c', `exec ${target}`]],
      ['sh -c target', ['sh', '-c', target]],
      ['sh -s target', ['sh', '-s', target]],
      ['grep service.sh', ['grep', 'service.sh']],
      ['grep target', ['grep', '-F', target]],
      ['pseudo path', ['sh', '/tmp/evil/service.sh']],
      ['extra arg', ['sh', target, 'extra']],
      ['duplicate watchdog', ['sh', target, '--watchdog', '--watchdog']],
      ['abp-dns arg', ['sh', target, '--watchdog', 'abp-dns']],
      ['AdGuardHome arg', ['sh', target, '--watchdog', 'AdGuardHome']],
      ['embedded newline arg', ['sh', `${target}\n--watchdog`]],
      ['non single-letter option', ['sh', '-xc', target]],
      ['empty argument', ['sh', '', target]],
      ['env wrapper', ['/usr/bin/env', 'sh', target]],
      ['empty argv', []],
    ];
    for (const [name, args] of rejected) {
      const script = path.join(fake, `helper-${Math.random().toString(16).slice(2)}.sh`);
      writeFileSync(script, `#!/usr/bin/env bash
BB=${q(path.join(fake, 'bb'))}
MODDIR=${q(mod)}
STATE_DIR=${q(path.join(fake, 'state'))}
ABP_PROC_ROOT=${q(path.join(fake, 'proc'))}
${extractHelpers()}
abp_watchdog_cmdline_is_service 555
`);
      writeFileSync(path.join(fake, 'bb'), '#!/bin/sh\nexec "$@"\n');
      chmodSync(path.join(fake, 'bb'), 0o755);
      mkdirSync(path.join(fake, 'state'), { recursive: true });
      writeFileSync(cmdFile, Buffer.concat(args.flatMap(arg => [Buffer.from(arg), Buffer.from([0])])));
      const result = spawnSync('bash', [script], { encoding: 'utf8', timeout: 10000 });
      assert.notEqual(result.status, 0, `expected rejected: ${name}`);
    }
    // Unreadable cmdline fails closed.
    writeFileSync(path.join(fake, 'bb'), '#!/bin/sh\nexec "$@"\n');
    const missingScript = path.join(fake, 'helper-missing.sh');
    writeFileSync(missingScript, `#!/usr/bin/env bash
BB=${q(path.join(fake, 'bb'))}
MODDIR=${q(mod)}
STATE_DIR=${q(path.join(fake, 'state'))}
ABP_PROC_ROOT=${q(path.join(fake, 'proc'))}
${extractHelpers()}
abp_watchdog_cmdline_is_service 999
`);
    const missing = spawnSync('bash', [missingScript], { encoding: 'utf8', timeout: 10000 });
    assert.notEqual(missing.status, 0);
  } finally {
    rmSync(fake, { recursive: true, force: true });
  }
});

test('cmdline matcher: strict sleep child forms', () => {
  const fake = mkdtempSync(path.join(tmpdir(), 'abp-takeover-sleep-'));
  try {
    const mod = path.join(fake, 'mod');
    mkdirSync(mod, { recursive: true });
    const proc = path.join(fake, 'proc');
    const pidDir = path.join(proc, '777');
    mkdirSync(pidDir, { recursive: true });
    writeFileSync(path.join(fake, 'bb'), '#!/bin/sh\nexec "$@"\n');
    chmodSync(path.join(fake, 'bb'), 0o755);
    mkdirSync(path.join(fake, 'state'), { recursive: true });
    const script = path.join(fake, 'helper.sh');
    writeFileSync(script, `#!/usr/bin/env bash
BB=${q(path.join(fake, 'bb'))}
MODDIR=${q(mod)}
STATE_DIR=${q(path.join(fake, 'state'))}
ABP_PROC_ROOT=${q(proc)}
${extractHelpers()}
abp_watchdog_cmdline_is_sleep 777
`);
    const check = args => {
      writeFileSync(path.join(pidDir, 'cmdline'),
        Buffer.concat(args.flatMap(arg => [Buffer.from(arg), Buffer.from([0])])));
      return spawnSync('bash', [script], { encoding: 'utf8', timeout: 10000 }).status === 0;
    };
    for (const args of [
      ['sleep', '5'],
      ['/system/bin/sleep', '5'],
      ['busybox', 'sleep', '5'],
      ['/data/adb/ksu/bin/busybox', 'sleep', '5'],
    ]) assert.equal(check(args), true, `accept ${JSON.stringify(args)}`);
    for (const args of [
      ['sleep'],
      ['sleep', 'abc'],
      ['sleep', '5', '6'],
      ['sleep', '-f', '5'],
      ['sh', '-c', 'sleep 5'],
      ['sleep', '5\n6'],
      ['/tmp/sleep', '5\n'],
      ['abp-dns'],
    ]) assert.equal(check(args), false, `reject ${JSON.stringify(args)}`);
  } finally {
    rmSync(fake, { recursive: true, force: true });
  }
});

test('inotify dedup: an existing matching inotifyd prevents launching another', async t => {
  const f = makeFixture(t);
  const fakeInotify = path.join(f.dir, 'inotifyd-runner.sh');
  writeFileSync(fakeInotify, '#!/usr/bin/env bash\nwhile :; do sleep 1; done\n');
  chmodSync(fakeInotify, 0o755);
  const scriptArg = path.join(f.agh, 'scripts', 'inotify.sh');
  const watchArg = path.join(f.mod) + ':d,n';
  const logFd = openSync(path.join(f.dir, 'inotify.log'), 'a');
  const existing = spawn('bash', [fakeInotify, 'inotifyd', scriptArg, watchArg], {
    cwd: f.dir, env: f.env, detached: true, stdio: ['ignore', logFd, logFd],
  });
  closeSync(logFd);
  existing.on('error', () => {});
  t.after(() => { try { process.kill(-existing.pid, 'SIGKILL'); } catch {} });
  await waitFor(() => pidAlive(existing.pid) && procCmdline(existing.pid).includes('inotifyd'));

  f.writeService();
  const result = f.launchService();
  await result.done;
  await waitNewWatchdog(f);
  const calls = readFileSync(f.calls, 'utf8');
  assert.doesNotMatch(calls, /^inotifyd /m, 'existing inotifyd suppresses duplicate launch');
  assert.equal(pidAlive(existing.pid), true);
});

test('inotify dedup: BusyBox inotifyd split argv (MODDIR + NUL + d,n) prevents launching another', async t => {
  const f = makeFixture(t);
  const fakeInotify = path.join(f.dir, 'inotifyd-bb.sh');
  writeFileSync(fakeInotify, '#!/usr/bin/env bash\nwhile :; do sleep 1; done\n');
  chmodSync(fakeInotify, 0o755);
  const scriptArg = path.join(f.agh, 'scripts', 'inotify.sh');
  const logFd = openSync(path.join(f.dir, 'inotify-bb.log'), 'a');
  const existing = spawn('bash', [fakeInotify, 'inotifyd', scriptArg, path.join(f.mod), 'd,n'], {
    cwd: f.dir, env: f.env, detached: true, stdio: ['ignore', logFd, logFd],
  });
  closeSync(logFd);
  existing.on('error', () => {});
  t.after(() => { try { process.kill(-existing.pid, 'SIGKILL'); } catch {} });
  await waitFor(() => pidAlive(existing.pid) && procCmdline(existing.pid).includes('d,n'));

  f.writeService();
  const result = f.launchService();
  await result.done;
  await waitNewWatchdog(f);
  const calls = readFileSync(f.calls, 'utf8');
  assert.doesNotMatch(calls, /^inotifyd /m, 'BusyBox split-argv inotifyd suppresses duplicate launch');
  assert.equal(pidAlive(existing.pid), true);
});

// ---------------------------------------------------------------------------
// 17. FD 9 leak audit: only the monitor itself holds watchdog.lock
// ---------------------------------------------------------------------------
test('fd audit: monitor holds watchdog.lock, its sleep child does not inherit FD 9', async t => {
  const f = makeFixture(t);
  f.writeService();
  const launched = f.launchService();
  await launched.done;
  const fields = await waitNewWatchdog(f);
  const monitorPid = Number(fields.pid);
  assert.equal(fdHoldsFile(monitorPid, f.lock), true, 'monitor process holds the lock FD');

  let sleepPid = 0;
  await waitFor(() => {
    for (const entry of readdirSync('/proc')) {
      if (!/^[0-9]+$/.test(entry)) continue;
      const pid = Number(entry);
      const stat = procStat(pid);
      if (!stat || stat.ppid !== monitorPid) continue;
      const args = procCmdline(pid);
      if (args.length > 0 && /(^|\/)sleep$/.test(args[0]) && args[1] && /^[0-9]+$/.test(args[1])) {
        sleepPid = pid;
        return true;
      }
    }
    return false;
  }, { message: 'monitor sleep child' });
  assert.equal(fdHoldsFile(sleepPid, f.lock), false, 'sleep child must not hold watchdog.lock');
});

test('fd audit: monitor subcommands and auto-update background job do not inherit FD 9', async t => {
  const f = makeFixture(t);
  // Speed up the monitor loop for this audit while preserving all redirections.
  const fast = source => source.replaceAll('sleep 5 9>&-', 'sleep 0.1 9>&-');
  const core = f.startAbpDns();
  await waitFor(() => pidAlive(core.pid));
  writeFileSync(path.join(f.agh, 'bin', 'agh.pid'), core.pid + '\n');
  writeFileSync(path.join(f.state, 'vpn-compat'), 'on\n');

  const leakLog = path.join(f.dir, 'leaks.log');
  writeFileSync(leakLog, '');
  const leakCheck = () => `
lock=${q(f.lock)}
for fd in /proc/$$/fd/*; do
  if [ -e "$fd" ] && [ -e "$lock" ] && [ "$fd" -ef "$lock" ]; then
    printf 'leak %s %s\\n' "$0" "$*" >> ${q(leakLog)}
  fi
done
`;
  writeFileSync(path.join(f.agh, 'scripts/vpn-compat.sh'), `#!/usr/bin/env bash
${leakCheck()}
printf 'vpn-compat %s\\n' "$*" >> ${q(f.calls)}
exit 0
`);
  chmodSync(path.join(f.agh, 'scripts/vpn-compat.sh'), 0o755);
  writeFileSync(path.join(f.mod, 'bindhosts.sh'), `#!/usr/bin/env bash
${leakCheck()}
printf 'bindhosts %s\\n' "$*" >> ${q(f.calls)}
exit 0
`);
  chmodSync(path.join(f.mod, 'bindhosts.sh'), 0o755);

  f.writeService(fast);
  const launched = f.launchService(['--watchdog'], { ABP_WATCHDOG_TERM_WAIT_ROUNDS: '2' });
  await launched.done;
  const fields = await waitNewWatchdog(f);

  await waitFor(() => {
    const calls = readFileSync(f.calls, 'utf8');
    return calls.includes('vpn-compat') && calls.includes('bindhosts') &&
      /bindhosts --auto-update/.test(calls);
  }, { timeout: 8000, message: 'monitor subcommands executed' });

  assert.equal(readFileSync(leakLog, 'utf8'), '',
    'vpn-compat and bindhosts subcommands must not have watchdog.lock FD');
  assert.equal(fdHoldsFile(Number(fields.pid), f.lock), true);
});

// ---------------------------------------------------------------------------
// 18. Strict /proc/<pid>/fdinfo/<fd> FLOCK WRITE verification (fail-closed)
// ---------------------------------------------------------------------------
test('fdinfo verifier: requires FLOCK ADVISORY WRITE with exact dev:ino and fails closed', () => {
  const fake = mkdtempSync(path.join(tmpdir(), 'abp-takeover-fdinfo-'));
  try {
    const mod = path.join(fake, 'mod');
    const state = path.join(fake, 'state');
    const proc = path.join(fake, 'proc');
    const fdDir = path.join(proc, '888', 'fd');
    const fdinfoDir = path.join(proc, '888', 'fdinfo');
    mkdirSync(mod, { recursive: true });
    mkdirSync(state, { recursive: true });
    mkdirSync(fdDir, { recursive: true });
    mkdirSync(fdinfoDir, { recursive: true });

    const lockFile = path.join(state, 'watchdog.lock');
    writeFileSync(lockFile, '');
    symlinkSync(lockFile, path.join(fdDir, '9'));

    const st = statSync(lockFile);
    const d = Number(st.dev);
    const maj = Math.floor(d / 256) % 4096;
    const min = (d % 256) + Math.floor(d / 1048576) * 256;
    const majHex = maj.toString(16).padStart(2, '0');
    const minHex = min.toString(16).padStart(2, '0');
    const ino = String(st.ino);
    const devIno = `${majHex}:${minHex}:${ino}`;

    const bb = path.join(fake, 'bb');
    writeFileSync(bb, '#!/bin/sh\nexec "$@"\n');
    chmodSync(bb, 0o755);

    const script = path.join(fake, 'check.sh');
    writeFileSync(script, `#!/usr/bin/env bash
BB=${q(bb)}
MODDIR=${q(mod)}
STATE_DIR=${q(state)}
ABP_PROC_ROOT=${q(proc)}
${extractHelpers()}
abp_watchdog_pid_holds_lock 888
`);
    const runCheck = fdinfoContent => {
      const infoPath = path.join(fdinfoDir, '9');
      if (fdinfoContent === null) {
        rmSync(infoPath, { force: true });
      } else {
        writeFileSync(infoPath, fdinfoContent);
        chmodSync(infoPath, 0o644);
      }
      return spawnSync('bash', [script], { encoding: 'utf8', timeout: 10000 }).status === 0;
    };

    // Valid FLOCK ADVISORY WRITE with dead/different creator PID (inherited subshell / sleep)
    assert.equal(runCheck(`pos:\t0\nflags:\t0400001\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  WRITE 3404 ${devIno} 0 EOF\n`), true);
    assert.equal(runCheck(`pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  WRITE 0 ${maj.toString(16)}:${min.toString(16)}:${ino} 0 EOF\n`), true);

    // Non-locking opener (no lock: line), wrong lock classes/modes, wrong dev/ino, contradictory or unreadable
    const rejected = [
      ['no lock line (opener only)', `pos:\t0\nflags:\t0400001\nino:\t${ino}\n`],
      ['FLOCK READ', `pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  READ 3404 ${devIno} 0 EOF\n`],
      ['OFDLCK WRITE', `pos:\t0\nino:\t${ino}\nlock:\t1: OFDLCK  ADVISORY  WRITE 3404 ${devIno} 0 EOF\n`],
      ['POSIX WRITE', `pos:\t0\nino:\t${ino}\nlock:\t1: POSIX  ADVISORY  WRITE 3404 ${devIno} 0 EOF\n`],
      ['wrong dev major', `pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  WRITE 3404 ${(maj + 1).toString(16).padStart(2, '0')}:${minHex}:${ino} 0 EOF\n`],
      ['wrong dev minor', `pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  WRITE 3404 ${majHex}:${(min + 1).toString(16).padStart(2, '0')}:${ino} 0 EOF\n`],
      ['wrong lock inode', `pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  WRITE 3404 ${majHex}:${minHex}:${Number(ino) + 1} 0 EOF\n`],
      ['wrong ino header', `pos:\t0\nino:\t${Number(ino) + 1}\nlock:\t1: FLOCK  ADVISORY  WRITE 3404 ${devIno} 0 EOF\n`],
      ['non-EOF range', `pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  WRITE 3404 ${devIno} 0 100\n`],
      ['contradictory lock records', `pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  WRITE 3404 ${devIno} 0 EOF\nlock:\t2: FLOCK  ADVISORY  READ 3404 ${devIno} 0 EOF\n`],
      ['malformed lock line', `pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK WRITE\n`],
      ['missing fdinfo file', null],
    ];
    for (const [label, content] of rejected) {
      assert.equal(runCheck(content), false, `expected rejected: ${label}`);
    }

    // Unreadable fdinfo file fails closed (never falls back to -ef alone)
    const infoPath = path.join(fdinfoDir, '9');
    writeFileSync(infoPath, `pos:\t0\nino:\t${ino}\nlock:\t1: FLOCK  ADVISORY  WRITE 3404 ${devIno} 0 EOF\n`);
    chmodSync(infoPath, 0o000);
    const unreadable = spawnSync('bash', [script], { encoding: 'utf8', timeout: 10000 });
    chmodSync(infoPath, 0o644);
    if (process.getuid && process.getuid() !== 0) {
      assert.notEqual(unreadable.status, 0, 'unreadable fdinfo fails closed');
    }
  } finally {
    rmSync(fake, { recursive: true, force: true });
  }
});

// ---------------------------------------------------------------------------
// 19. Non-locking rival service.sh C opening FD 9 must NEVER be killed by B
// ---------------------------------------------------------------------------
test('takeover: new service B only takes over real flock holder A and never kills non-locking rival C', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog({ termMode: 'normal' });
  const lockIno = statSync(f.lock).ino;

  // Rival C shares the exact module service.sh cmdline and opens FD 9 to
  // watchdog.lock WITHOUT acquiring flock (identical inode, no lock: in fdinfo).
  const rivalScript = path.join(f.mod, 'service.sh');
  writeFileSync(rivalScript, `#!/usr/bin/env bash
STATE=${q(f.state)}
exec 9>"$STATE/watchdog.lock"
echo $$ > "$STATE/rival.pid"
while :; do sleep 5; done
`);
  chmodSync(rivalScript, 0o755);
  const rival = f.launchScript(rivalScript, ['--watchdog'], {}, { log: 'rival.log' });
  await waitFor(() => existsSync(path.join(f.state, 'rival.pid')), { message: 'rival C started' });
  const rivalPid = Number(readFileSync(path.join(f.state, 'rival.pid'), 'utf8').trim());
  await waitFor(() => fdHoldsFile(rivalPid, f.lock), { message: 'rival C holds open non-locking FD 9' });
  const rivalStart = procStat(rivalPid).starttime;

  // Now deploy new service.sh and launch B + C2 concurrently against legacy A.
  f.writeService();
  const b = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '10', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '10',
  }, { log: 'b.log' });
  const c2 = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '10', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '10',
  }, { log: 'c2.log' });
  const [bExit, c2Exit] = await Promise.all([b.done, c2.done]);
  assert.equal(bExit.code, 0);
  assert.equal(c2Exit.code, 0);

  const fields = await waitNewWatchdog(f);
  await waitFor(() => !pidAlive(old.pid), { message: 'legacy holder A replaced' });
  assert.equal(statSync(f.lock).ino, lockIno, 'original lock inode preserved');
  assert.equal(pidAlive(rivalPid), true, 'non-locking rival C must never be killed');
  assert.equal(procStat(rivalPid).starttime, rivalStart, 'rival C is untouched');
  assert.equal(lockIsFree(f.takeoverLock), true);
  assert.ok(rival.pid);
  assert.notEqual(fields.pid, String(old.pid));
  assert.notEqual(fields.pid, String(rivalPid));
});

// ---------------------------------------------------------------------------
// 20. Fresh-start concurrency: A + B/C competing with open FD 9 (Constraint C)
// ---------------------------------------------------------------------------
test('fresh start: A holds lock while concurrent B and C open FD 9; no peer is killed and one watchdog survives', async t => {
  const f = makeFixture(t);
  f.writeService();

  // Launch 3 new services simultaneously on a cold state directory (no lock, no meta).
  const a = f.launchService(['--watchdog'], {}, { log: 'cold-a.log' });
  const b = f.launchService(['--watchdog'], {}, { log: 'cold-b.log' });
  const c = f.launchService(['--watchdog'], {}, { log: 'cold-c.log' });
  const [aExit, bExit, cExit] = await Promise.all([a.done, b.done, c.done]);
  assert.equal(aExit.code, 0);
  assert.equal(bExit.code, 0);
  assert.equal(cExit.code, 0);

  const fields = await waitNewWatchdog(f);
  const monitorPid = Number(fields.pid);
  const monitorStart = fields.starttime;
  assert.equal(lockIsFree(f.takeoverLock), true);

  // Now run B2 and C2 concurrently while both explicitly open FD 9 without holding flock
  // and compete against the live fresh-start watchdog A.
  const b2 = f.launchService(['--watchdog'], {}, { log: 'b2.log' });
  const c2 = f.launchService(['--watchdog'], {}, { log: 'c2.log' });
  const [b2Exit, c2Exit] = await Promise.all([b2.done, c2.done]);
  assert.equal(b2Exit.code, 0);
  assert.equal(c2Exit.code, 0);

  assert.equal(pidAlive(monitorPid), true, 'original fresh-start monitor survives');
  assert.equal(procStat(monitorPid).starttime, monitorStart);
  assert.equal(fdHoldsFile(monitorPid, f.lock), true);
  assert.equal(lockIsFree(f.takeoverLock), true);
});

// ---------------------------------------------------------------------------
// 21. Phase 1 mandatory gate failures (fresh start & takeover start)
// ---------------------------------------------------------------------------
test('phase 1 gate: unwritable meta dir on fresh start releases locks, starts no watchdog, but keeps boot DNS start', async t => {
  const f = makeFixture(t, { autostart: 'on' });
  f.writeService();
  const metaDir = path.dirname(f.meta);
  chmodSync(metaDir, 0o500);
  const launched = f.launchService([], {}, { log: 'p1-fresh-fail.log' });
  const exit = await launched.done;
  chmodSync(metaDir, 0o755);

  assert.equal(exit.code, 0);
  assert.equal(lockIsFree(f.lock), true, 'watchdog.lock must be released when Phase 1 fails');
  assert.equal(lockIsFree(f.takeoverLock), true, 'takeover.lock must be released');
  assert.equal(existsSync(f.meta), false, 'no meta written');
  assert.equal(readdirSync(metaDir).some(name => name.includes('.tmp.')), false);
  const calls = readFileSync(f.calls, 'utf8');
  assert.doesNotMatch(calls, /^inotifyd /m, 'must not spawn inotifyd when Phase 1 fails');
  assert.match(calls, /^tool start$/m, 'boot DNS startup must still proceed');
});

test('phase 1 gate: atomic replace failure (meta path is directory) on fresh start aborts cleanly', async t => {
  const f = makeFixture(t);
  mkdirSync(f.meta);
  f.writeService();
  const launched = f.launchService(['--watchdog'], {}, { log: 'p1-atomic-fail.log' });
  const exit = await launched.done;

  assert.equal(exit.code, 0);
  assert.equal(lockIsFree(f.lock), true, 'watchdog.lock released');
  assert.equal(lockIsFree(f.takeoverLock), true, 'takeover.lock released');
  assert.equal(statSync(f.meta).isDirectory(), true, 'existing meta path untouched');
  assert.equal(readdirSync(path.dirname(f.meta)).some(name => name.includes('.tmp.')), false);
});

test('phase 1 gate: unreadable starttime on fresh start releases locks and starts no watchdog', async t => {
  const f = makeFixture(t);
  f.writeService();
  const launched = f.launchService(['--watchdog'], {
    ABP_PROC_ROOT: path.join(f.dir, 'no-proc'),
  }, { log: 'p1-stat-fail.log' });
  const exit = await launched.done;

  assert.equal(exit.code, 0);
  assert.equal(lockIsFree(f.lock), true, 'watchdog.lock released when starttime cannot be read');
  assert.equal(lockIsFree(f.takeoverLock), true, 'takeover.lock released');
  assert.equal(existsSync(f.meta), false);
});

test('phase 1 gate: unwritable meta dir during takeover releases locks and never leaves unprotected watchdog', async t => {
  const f = makeFixture(t);
  const old = await f.startOldWatchdog();
  f.writeMeta(f.metaContent({
    version: '65', pid: old.pid, starttime: procStat(old.pid).starttime,
  }));
  const metaBefore = readFileSync(f.meta, 'utf8');
  const metaDir = path.dirname(f.meta);

  f.writeService();
  chmodSync(metaDir, 0o500);
  const launched = f.launchService(['--watchdog'], {
    ABP_WATCHDOG_TERM_WAIT_ROUNDS: '10', ABP_WATCHDOG_KILL_WAIT_ROUNDS: '10',
  }, { log: 'p1-takeover-fail.log' });
  const exit = await launched.done;
  chmodSync(metaDir, 0o755);

  assert.equal(exit.code, 0);
  assert.equal(lockIsFree(f.lock), true, 'watchdog.lock released after Phase 1 failure on takeover');
  assert.equal(lockIsFree(f.takeoverLock), true, 'takeover.lock released');
  assert.equal(readFileSync(f.meta, 'utf8'), metaBefore, 'existing meta is not corrupted');
  assert.equal(readdirSync(metaDir).some(name => name.includes('.tmp.')), false);
  const calls = readFileSync(f.calls, 'utf8');
  assert.doesNotMatch(calls, /^inotifyd /m, 'inotifyd is not started when Phase 1 fails');
});

// ---------------------------------------------------------------------------
// 22. Phase 2 strict double-conjunction verification (alive AND real flock)
// ---------------------------------------------------------------------------
test('phase 2 monitor verification: alive monitor that does not hold flock cannot overwrite Phase 1 meta', async t => {
  const f = makeFixture(t);
  // Make the monitor immediately close FD 9 while staying alive: Phase 2 must
  // reject it because abp_watchdog_record_monitor requires alive AND real flock.
  const dropLock = source => source.replace(
    '  exec 8>&- 2>/dev/null || true\n  AGH=/data/adb/adblockpro',
    '  exec 8>&- 9>&- 2>/dev/null || true\n  AGH=/data/adb/adblockpro',
  );
  f.writeService(dropLock);
  const launched = f.launchService(['--watchdog'], {}, { log: 'p2-no-flock.log' });
  const exit = await launched.done;
  assert.equal(exit.code, 0);

  const meta = readMetaFile(f.meta);
  assert.ok(meta && meta.fields);
  assert.equal(meta.fields.pid, String(launched.pid),
    'Phase 2 must refuse to overwrite Phase 1 PID when monitor does not hold flock');
});
