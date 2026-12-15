import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, existsSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const BOOT_ID = '11111111-2222-3333-4444-555555555555';
const diagSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');

// Capability stub for status/diag tests: flock is controlled by a test-only
// environment flag so lock-held and lock-free cases run without Linux fcntl.
function overrideBusybox(root) {
  const file = root.paths.Magisk;
  writeFileSync(file, `#!/bin/sh
if [ "$1" = --list ]; then printf '%s\\n' sh awk flock nohup setuidgid inotifyd; exit 0; fi
case "$1" in
  flock)
    shift
    [ "$1" != -n ] || shift
    shift
    if [ "\${ABP_TEST_LOCK_HELD:-}" = 1 ]; then exit 1; fi
    exec "$@"
    ;;
  sh) shift; exec bash "$@" ;;
  *) exec "$@" ;;
esac
`);
  chmodSync(file, 0o755);
}

function statusFixture(t) {
  const root = rootFixture(t);
  root.addBusybox('Magisk');
  overrideBusybox(root);
  const runtime = path.join(root.dir, 'runtime');
  const state = path.join(root.dir, 'state');
  const proc = path.join(root.dir, 'proc');
  for (const dir of [
    path.join(runtime, 'bin'), path.join(runtime, 'scripts'), path.join(runtime, 'run'),
    state, path.join(proc, 'net'), path.join(proc, '1234'), path.join(proc, 'sys/kernel/random'),
  ]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(runtime, 'bin/agh.pid'), '1234\n');
  writeFileSync(path.join(proc, '1234/cmdline'), shellPath(runtime) + '/bin/abp-dns\0');
  writeFileSync(path.join(proc, '1234/stat'), '1234 (abp-dns) S ' + Array(18).fill('0').join(' ') + ' 12345\n');
  writeFileSync(path.join(proc, '1234/status'), 'VmRSS: 0 kB\n');
  writeFileSync(path.join(proc, '1234/smaps_rollup'), 'Rss: 32768 kB\nPss: 25484 kB\n');
  writeFileSync(path.join(proc, 'net/udp'), 'header\n0: 0100007F:15D7 00000000:0000 07\n');
  writeFileSync(path.join(proc, 'net/tcp'), 'header\n0: 0100007F:15D7 00000000:0000 0A\n');
  writeFileSync(path.join(proc, 'sys/kernel/random/boot_id'), BOOT_ID + '\n');
  writeFileSync(path.join(state, 'dns-takeover'), 'on\n');
  writeFileSync(path.join(state, 'vpn-compat'), 'off\n');
  writeFileSync(path.join(state, 'vpn-compat-state'), 'resume_wait\n');
  for (const file of ['memory.sh', 'footprint.sh']) {
    writeFileSync(path.join(runtime, 'scripts', file),
      readFileSync(new URL('../scripts/' + file, import.meta.url), 'utf8'));
  }
  writeFileSync(path.join(runtime, 'scripts/iptables.sh'),
    '#!/bin/sh\n[ "$1" = status-ipv4 ] || exit 2\nprintf "present\\n"\nexit 0\n');
  const curl = path.join(root.dir, 'curl');
  writeFileSync(curl, '#!/bin/sh\necho "{}"\n');
  chmodSync(curl, 0o755);
  const source = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8')
    .replaceAll('/data/adb/adblockpro', shellPath(runtime))
    .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
    .replaceAll('/proc/', shellPath(proc) + '/');
  const script = path.join(root.dir, 'bindhosts.sh');
  writeFileSync(script, 'kill() { return 0; }\niptables() { return 0; }\n' + source);
  const writeMeta = content => {
    if (content === null) return;
    writeFileSync(path.join(runtime, 'run/watchdog.meta'), content);
  };
  return {
    dir: root.dir,
    state,
    runtime,
    writeMeta,
    writeLock() { writeFileSync(path.join(state, 'watchdog.lock'), ''); },
    run({ lockHeld = false } = {}) {
      const result = spawnSync('bash', [shellPath(script), '--status'], {
        timeout: 15000, encoding: 'utf8',
        env: {
          ...root.env('Magisk'),
          PATH: root.dir + path.delimiter + process.env.PATH,
          CURL: shellPath(curl),
          ABP_AGH_DIR: shellPath(runtime),
          ABP_STATE_DIR: shellPath(state),
          ABP_PROC_DIR: shellPath(proc),
          ABP_TEST_LOCK_HELD: lockHeld ? '1' : '',
        },
      });
      assert.equal(result.status, 0, result.stderr);
      return result.stdout;
    },
  };
}

function watchdogField(stdout) {
  const match = /^watchdog_running=([01])$/m.exec(stdout);
  assert.ok(match, 'watchdog_running is emitted: ' + stdout);
  return match[1];
}

test('watchdog_running=0 when watchdog.lock is absent or not held', t => {
  const f = statusFixture(t);
  // Absent lock: status must stay read-only and not create the lock file.
  f.writeMeta('engine=abp-dns\nboot_id=' + BOOT_ID + '\n');
  assert.equal(watchdogField(f.run()), '0');
  assert.equal(existsSync(path.join(f.state, 'watchdog.lock')), false,
    'status must not create watchdog.lock while probing');
  // Existing but unlocked lock file also reports not running.
  f.writeLock();
  assert.equal(watchdogField(f.run({ lockHeld: false })), '0');
});

test('watchdog_running=0 when the lock is held without a current abp-dns identity', t => {
  const f = statusFixture(t);
  f.writeLock();
  // No marker at all.
  assert.equal(watchdogField(f.run({ lockHeld: true })), '0');
  // Legacy AdGuardHome watchdog held the lock.
  f.writeMeta('engine=AdGuardHome\nboot_id=' + BOOT_ID + '\n');
  assert.equal(watchdogField(f.run({ lockHeld: true })), '0');
  // Marker exists but belongs to a previous boot.
  f.writeMeta('engine=abp-dns\nboot_id=99999999-8888-7777-6666-555555555555\n');
  assert.equal(watchdogField(f.run({ lockHeld: true })), '0');
});

test('watchdog_running=1 when the lock is held and the abp-dns boot marker matches', t => {
  const f = statusFixture(t);
  f.writeLock();
  f.writeMeta('engine=abp-dns\nboot_id=' + BOOT_ID + '\n');
  const stdout = f.run({ lockHeld: true });
  assert.equal(watchdogField(stdout), '1');
});

function diagFixture(t) {
  const root = rootFixture(t);
  root.addBusybox('Magisk');
  overrideBusybox(root);
  const dir = root.dir;
  const scripts = path.join(dir, 'scripts');
  const tmp = path.join(dir, 'tmp');
  const out = path.join(dir, 'out');
  const proc = path.join(dir, 'proc');
  const state = path.join(dir, 'state');
  for (const p of [scripts, tmp, out, proc, state, path.join(proc, 'sys/kernel/random'), path.join(proc, 'net')]) {
    mkdirSync(p, { recursive: true });
  }
  writeFileSync(path.join(scripts, 'diag-export.sh'), diagSource);
  writeFileSync(path.join(dir, 'settings.conf'), 'enable_iptables=true\n');
  writeFileSync(path.join(dir, 'module.prop'), 'id=bindhosts_personal\nversion=v0.15.1\nversionCode=66\n');
  writeFileSync(path.join(proc, 'uptime'), '12345.67 99999.0\n');
  const bootFile = path.join(proc, 'sys/kernel/random/boot_id');
  writeFileSync(bootFile, BOOT_ID + '\n');
  writeFileSync(path.join(proc, 'net/tcp'), '  sl  local_address rem_address   st\n');
  const writeMeta = content => {
    if (content === null) return;
    mkdirSync(path.join(dir, 'run'), { recursive: true });
    writeFileSync(path.join(dir, 'run/watchdog.meta'), content);
  };
  function run({ lockHeld = false } = {}) {
    return spawnSync('bash', [shellPath(path.join(scripts, 'diag-export.sh')), '--summary'], {
      encoding: 'utf8', timeout: 120000,
      env: {
        ...root.env('Magisk'),
        ABP_AGH_DIR: shellPath(dir),
        ABP_DIAG_TMP_DIR: shellPath(tmp),
        ABP_DIAG_OUT_DIR: shellPath(out),
        ABP_DIAG_ARCHIVER: 'tar',
        ABP_DIAG_NOW: '20261215-120000',
        ABP_PROC_ROOT: shellPath(proc),
        ABP_SETTINGS_FILE: shellPath(path.join(dir, 'settings.conf')),
        ABP_STATE_DIR: shellPath(state),
        ABP_MODULE_PROP: shellPath(path.join(dir, 'module.prop')),
        ABP_BOOT_ID_FILE: shellPath(bootFile),
        ABP_TEST_LOCK_HELD: lockHeld ? '1' : '',
      },
    });
  }
  return {
    state,
    writeMeta,
    writeLock() { writeFileSync(path.join(state, 'watchdog.lock'), ''); },
    run,
  };
}

test('diag-export --summary emits watchdog_running accurately', t => {
  const f = diagFixture(t);
  f.writeLock();
  f.writeMeta('engine=abp-dns\nboot_id=' + BOOT_ID + '\n');
  const running = f.run({ lockHeld: true });
  assert.equal(running.status, 0, running.stderr);
  assert.match(running.stdout, /^watchdog_running=1$/m);

  // Matching engine but a stale boot_id -> not running.
  f.writeMeta('engine=abp-dns\nboot_id=99999999-8888-7777-6666-555555555555\n');
  const stale = f.run({ lockHeld: true });
  assert.equal(stale.status, 0, stale.stderr);
  assert.match(stale.stdout, /^watchdog_running=0$/m);

  // Lock held with a legacy AdGuardHome marker on the same boot -> not running.
  f.writeMeta('engine=AdGuardHome\nboot_id=' + BOOT_ID + '\n');
  const legacy = f.run({ lockHeld: true });
  assert.equal(legacy.status, 0, legacy.stderr);
  assert.match(legacy.stdout, /^watchdog_running=0$/m);

  // Lock no longer held -> not running even with a matching abp-dns marker.
  f.writeMeta('engine=abp-dns\nboot_id=' + BOOT_ID + '\n');
  const stopped = f.run({ lockHeld: false });
  assert.equal(stopped.status, 0, stopped.stderr);
  assert.match(stopped.stdout, /^watchdog_running=0$/m);
});
