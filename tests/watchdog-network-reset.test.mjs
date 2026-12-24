import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';

const service = readFileSync(new URL('../service.sh', import.meta.url), 'utf8');
const monitorStart = service.indexOf('# Fail open if the resolver crashes');
const monitorEnd = service.indexOf('# Register the bundled shared filter on upgrades too');
assert(monitorStart >= 0 && monitorEnd > monitorStart);

function runMonitorTicks(t, routeSeq) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-net-reset-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const mod = path.join(dir, 'module');
  const agh = path.join(dir, 'agh');
  const state = path.join(dir, 'state');
  const proc = path.join(dir, 'proc');
  const bin = path.join(dir, 'bin');
  for (const folder of [mod, path.join(agh, 'bin'), path.join(agh, 'scripts'), state, path.join(proc, '777'), bin]) {
    mkdirSync(folder, { recursive: true });
  }
  writeFileSync(path.join(agh, 'bin/agh.pid'), '777\n');
  writeFileSync(path.join(state, 'dns-takeover'), 'on');
  writeFileSync(path.join(proc, '777/cmdline'), shellPath(agh) + '/bin/abp-dns\0');
  const ticksFile = path.join(dir, 'ticks');
  const killsFile = path.join(dir, 'kills');
  const routesFile = path.join(dir, 'routes');
  writeFileSync(ticksFile, '0\n');
  writeFileSync(killsFile, '');
  writeFileSync(routesFile, routeSeq.join('\n') + '\n');

  const bb = path.join(bin, 'bb');
  writeFileSync(bb, '#!/bin/sh\nexec "$@"\n');
  chmodSync(bb, 0o755);

  const ipMock = path.join(bin, 'ip');
  writeFileSync(ipMock, `#!/bin/sh
tick=$(cat "${shellPath(ticksFile)}")
line=$(awk -v n="$tick" 'NR==n { print; exit }' "${shellPath(routesFile)}")
if [ -z "$line" ] || [ "$line" = "OFFLINE" ]; then
  exit 2
fi
if [ "$1" = "-6" ]; then
  case "$line" in
    V6:*) printf '%s\\n' "\${line#V6:}"; exit 0 ;;
    *) exit 2 ;;
  esac
fi
case "$line" in
  V6:*) exit 2 ;;
  *) printf '%s\\n' "$line"; exit 0 ;;
esac
`);
  chmodSync(ipMock, 0o755);

  const slice = service.slice(monitorStart, monitorEnd)
    .replaceAll('/data/adb/adblockpro', shellPath(agh))
    .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
    .replaceAll('/proc/$pid/cmdline', shellPath(proc) + '/$pid/cmdline')
    .replace(/\) >\/dev\/null 2>&1 &\s*$/, ')');

  const script = [
    `PATH="${shellPath(bin)}:$PATH"`,
    `MODDIR="${shellPath(mod)}"`,
    `BB="${shellPath(bb)}"`,
    `ABP_WATCHDOG_FUSE="${shellPath(path.join(state, 'fuse'))}"`,
    'history_log() { :; }',
    `sleep() {
      t=$(cat "${shellPath(ticksFile)}")
      t=$((t + 1))
      printf '%s\\n' "$t" > "${shellPath(ticksFile)}"
      if [ "$t" -gt ${routeSeq.length} ]; then
        rm -rf "$MODDIR"
      fi
    }`,
    `kill() { printf '%s %s\\n' "$(cat "${shellPath(ticksFile)}")" "$*" >> "${shellPath(killsFile)}"; }`,
    slice,
  ].join('\n');

  const runner = path.join(dir, 'run.sh');
  writeFileSync(runner, script);
  const res = spawnSync('sh', [runner], { encoding: 'utf8', timeout: 10_000 });
  assert.equal(res.status, 0, res.stderr);
  return readFileSync(killsFile, 'utf8').trim().split('\n').filter(Boolean);
}

test('watchdog sends SIGUSR1 on Wi-Fi/cellular/IP switches and offline recovery, not on steady route', (t) => {
  const kills = runMonitorTicks(t, [
    '1.1.1.1 via 10.0.0.1 dev wlan0 table wlan0 src 10.0.0.2 uid 0',
    '1.1.1.1 via 10.0.0.1 dev wlan0 table wlan0 src 10.0.0.2 uid 0',
    '1.1.1.1 via 100.64.0.1 dev rmnet_data0 table rmnet_data0 src 100.64.0.9 uid 0',
    'OFFLINE',
    '1.1.1.1 via 100.64.0.1 dev rmnet_data0 table rmnet_data0 src 100.64.0.9 uid 0',
    'V6:2606:4700:4700::1111 via fe80::1 dev rmnet_data1 src 2408::2 metric 1024',
  ]);
  assert.deepEqual(kills, [
    '3 -USR1 777',
    '5 -USR1 777',
    '6 -USR1 777',
  ]);
});
