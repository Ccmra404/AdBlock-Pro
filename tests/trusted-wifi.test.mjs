import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, mkdtempSync, rmSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';
import { fileURLToPath } from 'node:url';

const helper = new URL('../scripts/vpn-compat.sh', import.meta.url);
const compatSource = readFileSync(new URL('../scripts/compat.sh', import.meta.url), 'utf8');
const historyLogger = fileURLToPath(new URL('../scripts/history-log.sh', import.meta.url));
const service = readFileSync(new URL('../service.sh', import.meta.url), 'utf8');
const bindhostsSource = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');

const q = value => "'" + String(value).replaceAll("'", "'\\''") + "'";

const wifiStatus = ssid => ssid === null
  ? 'Wifi is enabled\nWifiInfo: SSID: <unknown ssid>, BSSID: aa:bb:cc:dd:ee:ff, Supplicant state: DISCONNECTED\n'
  : `Wifi is enabled\nWifiInfo: SSID: "${ssid}", BSSID: aa:bb:cc:dd:ee:ff, Supplicant state: COMPLETED\n`;

// Shared Root-side fixture. `trusted` is inserted verbatim after
// trusted_wifi_ssids= so tests can exercise quoting as stored in settings.conf.
function fixture(t, { trusted = '""', ssid = 'HomeNet', vpn = false, compat = 'on', takeover = 'on', redirect = true,
  core = true, interfaces = null, failDisable = false, firewallEnabled = 'true', wifiPause = '', wifiCount = '' } = {}) {
  const root = mkdtempSync(path.join(tmpdir(), 'abp-trusted-wifi-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const agh = path.join(root, 'agh');
  const state = path.join(root, 'state');
  const mod = path.join(root, 'module');
  const sys = path.join(root, 'net');
  const proc = path.join(root, 'proc');
  for (const dir of [path.join(agh, 'scripts'), path.join(agh, 'bin'), path.join(agh, 'run'), state, mod, sys, proc,
    path.join(proc, '777'), path.join(proc, 'net')]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(agh, 'scripts/compat.sh'), compatSource);
  if (compat !== null) writeFileSync(path.join(state, 'vpn-compat'), compat + '\n');
  writeFileSync(path.join(state, 'dns-takeover'), takeover + '\n');
  writeFileSync(path.join(state, 'vpn-compat-state'), '');
  writeFileSync(path.join(state, 'vpn-clear-count'), '0\n');
  writeFileSync(path.join(agh, 'settings.conf'), `redir_port=5591\nenable_iptables=${firewallEnabled}\ntrusted_wifi_ssids=${trusted}\n`);
  if (wifiPause) writeFileSync(path.join(agh, 'run/wifi-pause'), wifiPause + '\n');
  if (wifiCount) writeFileSync(path.join(agh, 'run/wifi-clear-count'), wifiCount + '\n');
  writeFileSync(path.join(agh, 'bin/agh.pid'), '777\n');
  if (core) writeFileSync(path.join(proc, '777/cmdline'), Buffer.from(shellPath(agh) + '/bin/abp-dns\0'));
  const netInterfaces = interfaces ?? (vpn ? [['tun0', '0x1001']] : []);
  for (const [name, flags] of netInterfaces) {
    const interfaceDir = path.join(sys, name);
    mkdirSync(interfaceDir, { recursive: true });
    if (flags !== null) writeFileSync(path.join(interfaceDir, 'flags'), flags + '\n');
  }
  writeFileSync(path.join(proc, 'net/udp'), 'sl local_address rem_address st\n 0: 0100007F:15D7 00000000:0000 07 00000000:00000000 00:00000000 00000000 1000 0 1 00000000\n');
  writeFileSync(path.join(proc, 'net/tcp'), 'sl local_address rem_address st\n 0: 0100007F:15D7 00000000:0000 0A 00000000:00000000 00:00000000 00000000 1000 0 1 00000000\n');
  writeFileSync(path.join(proc, 'net/udp6'), 'sl local_address remote_address st\n');
  writeFileSync(path.join(proc, 'net/tcp6'), 'sl local_address remote_address st\n');

  const statusFile = path.join(root, 'wifi-status');
  const cmdCalls = path.join(root, 'cmd-calls');
  const cmd = path.join(root, 'cmd-wifi');
  writeFileSync(statusFile, wifiStatus(ssid));
  writeFileSync(cmd, `#!/bin/sh\nprintf '%s\\n' "$*" >> ${q(cmdCalls)}\ncat ${q(statusFile)}\n`);
  chmodSync(cmd, 0o755);

  const fwState = path.join(root, 'redirect');
  const calls = path.join(root, 'firewall-calls');
  const description = path.join(root, 'description');
  writeFileSync(path.join(agh, 'scripts/base.sh'), `update_description() {
    [ "$FAIL_DESCRIPTION" != 1 ] || return 1
    printf '%s\n' "$2" > "$DESCRIPTION_FILE"
  }
`);
  writeFileSync(fwState, redirect ? '1\n' : '0\n');
  writeFileSync(path.join(agh, 'scripts/iptables.sh'), `#!/bin/sh
printf '%s\n' "$1" >> "$FIREWALL_CALLS"
case "$1" in
  status) [ "$(cat "$FIREWALL_STATE")" = 1 ] && { echo present; exit 0; }; echo absent; exit 1 ;;
  disable) [ "$FAIL_DISABLE" != 1 ] || exit 1; printf '0\n' > "$FIREWALL_STATE" ;;
  enable) printf '1\n' > "$FIREWALL_STATE" ;;
  *) exit 2 ;;
esac
`);
  chmodSync(path.join(agh, 'scripts/iptables.sh'), 0o755);
  const bb = path.join(root, 'busybox');
  writeFileSync(bb, '#!/bin/sh\ncase "$1" in\n  --list) printf "sh\\nawk\\nflock\\nnohup\\nsetuidgid\\ninotifyd\\n" ;;\n  sh) shift; exec bash "$@" ;;\n  flock) shift; [ "$1" != -n ] || shift; shift; exec "$@" ;;\n  *) exec "$@" ;;\nesac\n');
  chmodSync(bb, 0o755);

  function run(...args) {
    return spawnSync('bash', [shellPath(fileURLToPath(helper)), ...args], {
      encoding: 'utf8', timeout: 10000,
      env: { ...process.env, BB: shellPath(bb), ABP_HISTORY_LOG_SCRIPT: shellPath(historyLogger), ABP_DNS_TRANSITION_LOCKED: '1',
        ABP_AGH_DIR: shellPath(agh), ABP_STATE_DIR: shellPath(state), ABP_MODULE_DIR: shellPath(mod),
        ABP_SYS_CLASS_NET: shellPath(sys), ABP_PROC_ROOT: shellPath(proc), ABP_CMD_WIFI: shellPath(cmd),
        FIREWALL_STATE: shellPath(fwState), FIREWALL_CALLS: shellPath(calls), FAIL_DISABLE: failDisable ? '1' : '0',
        DESCRIPTION_FILE: shellPath(description), FAIL_DESCRIPTION: '0' },
    });
  }
  const readIfPresent = file => {
    try { return readFileSync(file, 'utf8'); } catch (error) {
      if (error.code === 'ENOENT') return '';
      throw error;
    }
  };
  return {
    root, agh, state,
    run,
    setStatus: text => writeFileSync(statusFile, text),
    setSsid: value => writeFileSync(statusFile, wifiStatus(value)),
    setInterfaces: list => {
      rmSync(sys, { recursive: true, force: true });
      mkdirSync(sys, { recursive: true });
      for (const [name, flags] of list) {
        mkdirSync(path.join(sys, name), { recursive: true });
        if (flags !== null) writeFileSync(path.join(sys, name, 'flags'), flags + '\n');
      }
    },
    setTakeover: value => writeFileSync(path.join(state, 'dns-takeover'), value + '\n'),
    wifiState: () => readIfPresent(path.join(agh, 'run/wifi-pause')).trim(),
    wifiCount: () => readIfPresent(path.join(agh, 'run/wifi-clear-count')).trim(),
    vpnState: () => readIfPresent(path.join(state, 'vpn-compat-state')).trim(),
    cmdCalls: () => readIfPresent(cmdCalls),
    firewall: () => readFileSync(fwState, 'utf8').trim(),
    calls: () => readIfPresent(calls),
    history: () => readIfPresent(path.join(agh, 'history.log')),
    description: () => readIfPresent(description),
    settings: () => readFileSync(path.join(agh, 'settings.conf'), 'utf8'),
  };
}

test('trusted_wifi_ssids empty disables SSID detection without touching Wi-Fi', t => {
  const f = fixture(t, { trusted: '""', ssid: 'HomeNet' });
  const guard = f.run('start-guard');
  assert.equal(guard.status, 0, guard.stderr);
  assert.equal(guard.stdout.trim(), 'ready');
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '1');
  assert.equal(f.wifiState(), '');
  assert.equal(f.cmdCalls(), '', 'an empty list must not run cmd wifi at all');
});

test('quotes-only trusted list is also disabled', t => {
  const f = fixture(t, { trusted: '""', ssid: 'HomeNet' });
  // Simulate an older settings file that stored a whitespace value.
  writeFileSync(path.join(f.agh, 'settings.conf'), 'redir_port=5591\nenable_iptables=true\ntrusted_wifi_ssids="  "\n');
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.cmdCalls(), '');
  assert.equal(f.firewall(), '1');
});

for (const [name, raw, expected] of [
  ['plain quoted SSID', 'Wifi is enabled\nWifiInfo: SSID: "HomeNet", BSSID: aa:bb:cc\n', 'HomeNet'],
  ['SSID with spaces', 'Wifi is enabled\nWifiInfo: SSID: "Cafe Del Mar", BSSID: aa:bb:cc\n', 'Cafe Del Mar'],
  ['Chinese UTF-8 SSID', 'Wifi is enabled\nWifiInfo: SSID: "咖啡店 Wi-Fi", BSSID: aa:bb:cc\n', '咖啡店 Wi-Fi'],
  ['escaped quote inside SSID', 'WifiInfo: SSID: "Cafe \\"Luna\\"", BSSID: aa:bb\n', 'Cafe "Luna"'],
  ['unquoted SSID', 'WifiInfo: SSID: BareNet, BSSID: aa:bb\n', 'BareNet'],
  ['CRLF status output', 'Wifi is enabled\r\nWifiInfo: SSID: "CRLF Net", BSSID: aa:bb\r\n', 'CRLF Net'],
]) {
  test(`cmd wifi status parsing: ${name}`, t => {
    const f = fixture(t);
    f.setStatus(raw);
    const result = f.run('current-wifi-ssid');
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout.trim(), expected);
  });
}

for (const [name, raw] of [
  ['disconnected unknown SSID', 'Wifi is enabled\nWifiInfo: SSID: <unknown ssid>, BSSID: aa:bb\n'],
  ['empty quoted SSID', 'Wifi is enabled\nWifiInfo: SSID: "", BSSID: aa:bb\n'],
  ['wifi disabled without SSID field', 'Wifi is disabled\n'],
]) {
  test(`cmd wifi status has no usable SSID: ${name}`, t => {
    const f = fixture(t);
    f.setStatus(raw);
    const result = f.run('current-wifi-ssid');
    assert.notEqual(result.status, 0);
    assert.equal(result.stdout.trim(), '');
  });
}

test('joining trusted Wi-Fi pauses takeover once and leaving resumes after stability', t => {
  const f = fixture(t, { trusted: '"Home Net,咖啡店"', ssid: 'Home Net', redirect: true });
  const guard = f.run('start-guard');
  assert.equal(guard.status, 0, guard.stderr);
  assert.equal(guard.stdout.trim(), 'paused-wifi');
  assert.equal(f.firewall(), '0');
  assert.equal(f.wifiState(), 'wifi');
  assert.equal(f.vpnState(), '');
  assert.equal(f.wifiCount(), '');
  assert.match(f.history(), /已进入可信 Wi-Fi/);
  assert.match(f.description(), /可信 Wi-Fi 暂停/);

  // Repeated checks on the same trusted network must not rebuild the chains.
  f.run('start-guard');
  f.run('watch');
  assert.equal((f.calls().match(/^disable$/gm) || []).length, 1);

  // A Chinese trusted SSID also matches (multi-entry list).
  f.setSsid('咖啡店');
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.wifiState(), 'wifi');
  assert.equal(f.firewall(), '0');

  // Moving to an untrusted 5G network clears the pause after three checks.
  f.setSsid('CMCC-5G');
  for (let i = 0; i < 2; i += 1) {
    assert.equal(f.run('watch').status, 0);
    assert.equal(f.firewall(), '0');
    assert.equal(f.wifiState(), 'resume_wait');
  }
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '1');
  assert.equal(f.wifiState(), '');
  assert.equal(f.vpnState(), '');
  assert.match(f.history(), /已离开可信 Wi-Fi/);
  assert.doesNotMatch(f.description(), /可信 Wi-Fi 暂停/);
});

test('unquoted trusted entries and per-entry quotes both match', t => {
  const unquoted = fixture(t, { trusted: '"HomeNet, Cafe Del Mar"', ssid: 'Cafe Del Mar' });
  assert.equal(unquoted.run('start-guard').stdout.trim(), 'paused-wifi');
  assert.equal(unquoted.wifiState(), 'wifi');

  const quoted = fixture(t, { trusted: `"\\'HomeNet\\', '咖啡店'"`, ssid: '咖啡店' });
  assert.equal(quoted.run('start-guard').stdout.trim(), 'paused-wifi');
  assert.equal(quoted.wifiState(), 'wifi');
});

test('leaving trusted Wi-Fi while VPN is still active never resumes takeover', t => {
  const f = fixture(t, { trusted: '"Home"', ssid: '5G', interfaces: [['tun0', '0x1001']], redirect: false });
  assert.equal(f.run('start-guard').stdout.trim(), 'paused-vpn');
  assert.equal(f.vpnState(), 'vpn');
  assert.equal(f.firewall(), '0');

  f.setSsid('Home');
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.wifiState(), 'wifi');
  assert.equal(f.vpnState(), 'vpn', 'the VPN reason must survive the Wi-Fi transition');

  // Only the VPN now exits: Wi-Fi alone still keeps takeover paused.
  f.setInterfaces([]);
  for (let i = 0; i < 4; i += 1) {
    assert.equal(f.run('watch').status, 0);
    assert.equal(f.firewall(), '0');
    assert.equal(f.vpnState(), 'vpn', 'VPN state must not be overwritten by Wi-Fi pause');
  }
  assert.equal(f.wifiState(), 'wifi');

  // Only Wi-Fi exits: the VPN reason still holds takeover down.
  f.setInterfaces([['tun0', '0x1001']]);
  f.setSsid('5G');
  for (let i = 0; i < 3; i += 1) {
    assert.equal(f.run('watch').status, 0);
    assert.equal(f.firewall(), '0');
  }
  assert.equal(f.wifiState(), '');
  assert.equal(f.vpnState(), 'vpn');

  // Both reasons clear: takeover resumes after the VPN stability window.
  f.setInterfaces([]);
  for (let i = 0; i < 2; i += 1) {
    assert.equal(f.run('watch').status, 0);
    assert.equal(f.firewall(), '0');
  }
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '1');
  assert.equal(f.wifiState(), '');
  assert.equal(f.vpnState(), '');
});

test('exiting only VPN while trusted Wi-Fi is active never resumes takeover', t => {
  const f = fixture(t, { trusted: '"Home"', ssid: 'Home', interfaces: [['tun0', '0x1001']] });
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.wifiState(), 'wifi');
  assert.equal(f.firewall(), '0');

  f.setInterfaces([]);
  for (let i = 0; i < 4; i += 1) {
    assert.equal(f.run('watch').status, 0);
    assert.equal(f.firewall(), '0');
  }
  assert.equal(f.wifiState(), 'wifi');
  assert.equal(f.vpnState(), '');

  // Joining an untrusted network finally clears the only pause reason.
  f.setSsid('5G');
  for (let i = 0; i < 3; i += 1) assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '1');
  assert.equal(f.wifiState(), '');
});

test('trusted Wi-Fi pauses takeover even when VPN compatibility is disabled', t => {
  const f = fixture(t, { compat: 'off', trusted: '"Home"', ssid: 'Home', redirect: true });
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '0');
  assert.equal(f.wifiState(), 'wifi');
  f.setSsid('5G');
  for (let i = 0; i < 3; i += 1) assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '1');
});

test('takeover off clears the trusted Wi-Fi pause state', t => {
  const f = fixture(t, { trusted: '"Home"', ssid: 'Home', redirect: true });
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.wifiState(), 'wifi');
  f.setTakeover('off');
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '0');
  assert.equal(f.wifiState(), '');
  assert.match(f.description(), /接管关闭/);
});

test('emptying the trusted list clears a stale pause and resumes takeover', t => {
  const f = fixture(t, { trusted: '""', ssid: '5G', wifiPause: 'wifi', wifiCount: '1', redirect: false });
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.wifiState(), '');
  assert.equal(f.firewall(), '1');
  assert.equal(f.cmdCalls(), '', 'a disabled list never queries Wi-Fi');
});

test('disabling VPN compatibility keeps an independent trusted Wi-Fi pause', t => {
  const f = fixture(t, { trusted: '"Home"', ssid: 'Home', redirect: true });
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.wifiState(), 'wifi');
  const result = f.run('set-mode', 'off');
  assert.equal(result.status, 0, result.stderr);
  assert.equal(f.firewall(), '0');
  assert.equal(f.wifiState(), 'wifi');
  assert.equal(f.vpnState(), '');
});

test('manual takeover on during trusted Wi-Fi saves intent without enabling redirects', t => {
  const f = fixture(t, { trusted: '"Home"', ssid: 'Home', takeover: 'off', redirect: false });
  const result = f.run('set-takeover', 'on');
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /preference saved/);
  assert.equal(readFileSync(path.join(f.state, 'dns-takeover'), 'utf8').trim(), 'on');
  assert.equal(f.firewall(), '0');
  assert.equal(f.wifiState(), 'wifi');
  assert.doesNotMatch(f.calls(), /enable/);
});

test('scope refresh while on trusted Wi-Fi never installs redirects', t => {
  const f = fixture(t, { trusted: '"Home"', ssid: 'Home', redirect: true });
  assert.equal(f.run('watch').status, 0);
  const callsBefore = f.calls();
  const result = f.run('refresh');
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /可信 Wi-Fi 暂停期间暂不接管 DNS/);
  assert.equal(f.firewall(), '0');
  assert.doesNotMatch(f.calls().slice(callsBefore.length), /enable/, 'refresh must not rebuild the redirect chain');
});

test('a transient SSID read failure does not keep a stale pause forever', t => {
  // cmd returns no SSID at all: the pause clears after the stability window.
  const f = fixture(t, { trusted: '"Home"', ssid: 'Home', redirect: false });
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.wifiState(), 'wifi');
  f.setStatus('Wifi is disabled\n');
  for (let i = 0; i < 3; i += 1) assert.equal(f.run('watch').status, 0);
  assert.equal(f.wifiState(), '');
  assert.equal(f.firewall(), '1');
});

// --- bindhosts.sh CLI helpers -------------------------------------------------

function cliFixture(t, { settings = 'redir_port=5591\ntrusted_wifi_ssids=""\n', status = wifiStatus('HomeNet') } = {}) {
  const root = mkdtempSync(path.join(tmpdir(), 'abp-trusted-wifi-cli-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const agh = path.join(root, 'agh');
  const state = path.join(root, 'state');
  for (const dir of [path.join(agh, 'scripts'), agh, path.join(root, 'scripts'), state]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(root, 'scripts/compat.sh'), compatSource);
  writeFileSync(path.join(agh, 'scripts/vpn-compat.sh'), readFileSync(new URL('../scripts/vpn-compat.sh', import.meta.url), 'utf8'));
  writeFileSync(path.join(agh, 'settings.conf'), settings);
  const statusFile = path.join(root, 'wifi-status');
  const cmd = path.join(root, 'cmd-wifi');
  writeFileSync(statusFile, status);
  writeFileSync(cmd, `#!/bin/sh\ncat ${q(statusFile)}\n`);
  chmodSync(cmd, 0o755);
  const script = path.join(root, 'bindhosts.sh');
  writeFileSync(script, bindhostsSource
    .replaceAll('/data/adb/adblockpro', shellPath(agh))
    .replaceAll('/data/adb/bindhosts_personal', shellPath(state)));
  const bb = path.join(root, 'busybox');
  writeFileSync(bb, '#!/bin/sh\ncase "$1" in\n  --list) printf "sh\\nawk\\nflock\\nnohup\\nsetuidgid\\ninotifyd\\n" ;;\n  sh) shift; exec bash "$@" ;;\n  flock) shift; [ "$1" != -n ] || shift; shift; exec "$@" ;;\n  *) exec "$@" ;;\nesac\n');
  chmodSync(bb, 0o755);
  const run = (...args) => spawnSync('bash', [shellPath(script), ...args], {
    encoding: 'utf8', timeout: 20000,
    env: { ...process.env, BB: shellPath(bb), ABP_CMD_WIFI: shellPath(cmd) },
  });
  return { root, agh, run, settings: () => readFileSync(path.join(agh, 'settings.conf'), 'utf8'), setStatus: value => writeFileSync(statusFile, value) };
}

test('CLI reads, normalizes and persists trusted SSIDs without losing other settings', t => {
  const f = cliFixture(t);
  assert.equal(f.run('--get-trusted-wifi').stdout.trim(), '');

  let result = f.run('--set-trusted-wifi', ' Home Net , 咖啡店 , ');
  assert.equal(result.status, 0, result.stderr);
  const saved = f.settings();
  assert.match(saved, /^trusted_wifi_ssids="Home Net,咖啡店"$/m);
  assert.match(saved, /^redir_port=5591$/m);
  assert.equal(f.run('--get-trusted-wifi').stdout.trim(), 'Home Net,咖啡店');

  result = f.run('--set-trusted-wifi', 'A"B $HOME `id`');
  assert.equal(result.status, 0, result.stderr);
  const escaped = f.settings();
  assert.match(escaped, /^trusted_wifi_ssids="A\\"B \\\$HOME \\`id\\`"$/m);
  assert.equal(f.run('--get-trusted-wifi').stdout.trim(), 'A"B $HOME `id`');

  result = f.run('--set-trusted-wifi', '');
  assert.equal(result.status, 0, result.stderr);
  assert.match(f.settings(), /^trusted_wifi_ssids=""$/m);
  assert.equal(f.run('--get-trusted-wifi').stdout.trim(), '');
});

test('CLI requires an argument before replacing the trusted list', t => {
  const f = cliFixture(t, { settings: 'redir_port=5591\ntrusted_wifi_ssids="KeepMe"\n' });
  const result = f.run('--set-trusted-wifi');
  assert.notEqual(result.status, 0);
  assert.equal(f.run('--get-trusted-wifi').stdout.trim(), 'KeepMe');
});

test('CLI reports the current SSID and rejects a disconnected network', t => {
  const f = cliFixture(t, { status: wifiStatus('咖啡店 Wi-Fi') });
  const connected = f.run('--current-wifi-ssid');
  assert.equal(connected.status, 0, connected.stderr);
  assert.equal(connected.stdout.trim(), '咖啡店 Wi-Fi');
  f.setStatus(wifiStatus(null));
  const disconnected = f.run('--current-wifi-ssid');
  assert.notEqual(disconnected.status, 0);
  assert.equal(disconnected.stdout.trim(), '');
});

// --- service.sh watchdog integration -----------------------------------------

function watchdogRun(t, { trusted }) {
  const root = mkdtempSync(path.join(tmpdir(), 'abp-trusted-wifi-watchdog-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const mod = path.join(root, 'module');
  const agh = path.join(root, 'agh');
  const state = path.join(root, 'state');
  const proc = path.join(root, 'proc');
  for (const dir of [mod, path.join(agh, 'bin'), path.join(agh, 'scripts'), state, path.join(proc, '777')]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(agh, 'bin/agh.pid'), '777\n');
  writeFileSync(path.join(proc, '777/cmdline'), shellPath(agh) + '/bin/abp-dns\0');
  writeFileSync(path.join(state, 'dns-takeover'), 'on');
  writeFileSync(path.join(state, 'vpn-compat'), 'off');
  writeFileSync(path.join(agh, 'settings.conf'), `trusted_wifi_ssids="${trusted}"\n`);
  const calls = path.join(root, 'calls');
  writeFileSync(path.join(agh, 'scripts/vpn-compat.sh'), '#!/bin/sh\necho "vpn-compat $*" >> "$CALLS"\n');
  const bb = path.join(root, 'bb');
  writeFileSync(bb, '#!/bin/sh\nexec "$@"\n');
  chmodSync(bb, 0o755);
  const start = service.indexOf('# Fail open if the resolver crashes');
  const end = service.indexOf('# Register the bundled shared filter', start);
  assert(start >= 0 && end > start);
  const body = [
    'MODDIR=' + q(shellPath(mod)),
    'BB=' + q(shellPath(bb)),
    'history_log() { :; }',
    'ticks=0',
    'sleep() { ticks=$((ticks + 1)); [ "$ticks" -le 1 ] || rm -rf "$MODDIR"; }',
    service.slice(start, end)
      .replaceAll('/data/adb/adblockpro', shellPath(agh))
      .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
      .replaceAll('/proc/', shellPath(proc) + '/')
      .replace(/\) >\/dev\/null 2>&1 &\s*$/, ')'),
  ].join('\n');
  const result = spawnSync('bash', ['-c', body], {
    encoding: 'utf8', timeout: 15000,
    env: { ...process.env, CALLS: shellPath(calls) },
  });
  assert.equal(result.status, 0, result.stderr);
  return existsSync(calls) ? readFileSync(calls, 'utf8') : '';
}

test('the DNS watchdog runs the pause check when a trusted list is configured', t => {
  assert.match(watchdogRun(t, { trusted: 'Home Net' }), /vpn-compat watch/);
});

test('the DNS watchdog stays idle when the trusted list is empty', t => {
  const calls = watchdogRun(t, { trusted: '' });
  assert.doesNotMatch(calls, /vpn-compat watch/);
});
