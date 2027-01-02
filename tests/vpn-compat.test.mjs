import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';
import { fileURLToPath } from 'node:url';

const helper = new URL('../scripts/vpn-compat.sh', import.meta.url);
const compatSource = readFileSync(new URL('../scripts/compat.sh', import.meta.url), 'utf8');
const historyLogger = fileURLToPath(new URL('../scripts/history-log.sh', import.meta.url));

function fixture(t, { vpn = false, paused = vpn, compat = 'on', takeover = 'on', redirect = true, core = true, netReadable = true, failDisable = false, failEnable = false, failDescription = false, interfaces = null, firewallEnabled = 'true', disabled = false, netproxy = null, ip = null } = {}) {
  const root = mkdtempSync(path.join(tmpdir(), 'abp-vpn-compat-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const agh = path.join(root, 'agh');
  const state = path.join(root, 'state');
  const mod = path.join(root, 'module');
  const sys = path.join(root, 'net');
  const proc = path.join(root, 'proc');
  const netproxyDir = path.join(root, 'netproxy');
  const netproxyStatus = path.join(root, 'netproxy-status');
  for (const dir of [path.join(agh, 'scripts'), path.join(agh, 'bin'), state, mod, sys, proc, path.join(proc, '777'), path.join(proc, 'net')]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(agh, 'scripts/compat.sh'), compatSource);
  if (compat !== null) writeFileSync(path.join(state, 'vpn-compat'), compat + '\n');
  writeFileSync(path.join(state, 'dns-takeover'), takeover + '\n');
  writeFileSync(path.join(state, 'vpn-compat-state'), typeof paused === 'string' ? `${paused}\n` : paused ? 'vpn\n' : '');
  writeFileSync(path.join(state, 'vpn-clear-count'), '0\n');
  writeFileSync(path.join(agh, 'settings.conf'), 'redir_port=5591\nenable_iptables=' + firewallEnabled + '\nreadonly VPN_TEST_SETTING=fixed\n');
  if (disabled) writeFileSync(path.join(mod, 'disable'), '');
  writeFileSync(path.join(agh, 'bin/agh.pid'), '777\n');
  if (core) writeFileSync(path.join(proc, '777/cmdline'), Buffer.from(shellPath(agh) + '/bin/abp-dns\0'));
  const netInterfaces = interfaces ?? (vpn ? [['tun0', '0x1001']] : []);
  for (const [name, flags, tunFlags] of netInterfaces) {
    const interfaceDir = path.join(sys, name);
    mkdirSync(interfaceDir, { recursive: true });
    if (flags !== null) writeFileSync(path.join(interfaceDir, 'flags'), flags + '\n');
    if (tunFlags !== undefined && tunFlags !== null) writeFileSync(path.join(interfaceDir, 'tun_flags'), tunFlags + '\n');
  }
  if (!netReadable) rmSync(sys, { recursive: true, force: true });
  writeFileSync(path.join(proc, 'net/udp'), 'sl local_address rem_address st\n 0: 0100007F:15D7 00000000:0000 07 00000000:00000000 00:00000000 00000000 1000 0 1 00000000\n');
  writeFileSync(path.join(proc, 'net/tcp'), 'sl local_address rem_address st\n 0: 0100007F:15D7 00000000:0000 0A 00000000:00000000 00:00000000 00000000 1000 0 1 00000000\n');
  // Android exposes both IPv4 and IPv6 proc tables; keep the fixture aligned
  // so listener checks can prove readiness from either family.
  writeFileSync(path.join(proc, 'net/udp6'), 'sl local_address remote_address st\n');
  writeFileSync(path.join(proc, 'net/tcp6'), 'sl local_address remote_address st\n');
  const fwState = path.join(root, 'redirect');
  const calls = path.join(root, 'firewall-calls');
  const description = path.join(root, 'description');
  const descriptionCalls = path.join(root, 'description-calls');
  writeFileSync(path.join(agh, 'scripts/base.sh'), `update_description() {
    [ "$FAIL_DESCRIPTION" != 1 ] || return 1
    printf '%s\n' "$2" > "$DESCRIPTION_FILE"
    printf '%s\n' "$2" >> "$DESCRIPTION_CALLS"
  }
`);
  writeFileSync(fwState, redirect ? '1\n' : '0\n');
  writeFileSync(path.join(agh, 'scripts/iptables.sh'), `#!/bin/sh
printf '%s\n' "$1" >> "$FIREWALL_CALLS"
 case "$1" in
 status) [ "$(cat "$FIREWALL_STATE")" = 1 ] && { echo present; exit 0; }; echo absent; exit 1 ;;
 disable) [ "$FAIL_DISABLE" != 1 ] || exit 1; printf '0\n' > "$FIREWALL_STATE" ;;
 enable) [ "$FAIL_ENABLE" != 1 ] || exit 1; printf '1\n' > "$FIREWALL_STATE" ;;
 *) exit 2 ;;
esac
`);
  chmodSync(path.join(agh, 'scripts/iptables.sh'), 0o755);
  const bb = path.join(root, 'busybox');
  writeFileSync(bb, '#!/bin/sh\ncase "$1" in\n  --list) printf "sh\\nawk\\nflock\\nnohup\\nsetuidgid\\ninotifyd\\n" ;;\n  sh) shift; exec bash "$@" ;;\n  flock) shift; [ "$1" != -n ] || shift; shift; exec "$@" ;;\n  *) exec "$@" ;;\nesac\n');
  chmodSync(bb, 0o755);
  const bootstrap = path.join(agh, 'bin/adblock-bootstrap');
  writeFileSync(bootstrap, '#!/bin/sh\n[ "$1" = netproxy-status ] && exec "$2" service status\n');
  chmodSync(bootstrap, 0o755);
  if (netproxy !== null) {
    mkdirSync(netproxyDir);
    const ctl = path.join(netproxyDir, 'netproxyctl');
    writeFileSync(ctl, '#!/bin/sh\n[ "$*" = "service status" ] || exit 1\ncat "$NETPROXY_STATUS"\n');
    chmodSync(ctl, 0o755);
    writeFileSync(netproxyStatus, netproxy + '\n');
  }
  let mockIpPath = null;
  if (ip !== null) {
    const ipBin = path.join(root, 'mock-ip');
    mkdirSync(ipBin, { recursive: true });
    const quote = value => String(value ?? '').replace(/'/g, "'\\''");
    const v4 = quote(ip.v4);
    const v6 = quote(ip.v6);
    const v4Exit = ip.v4Exit ?? 0;
    const v6Exit = ip.v6Exit ?? 0;
    const ipScript = path.join(ipBin, 'ip');
    writeFileSync(ipScript, `#!/bin/sh
case "$1" in
  -6) printf '%s\\n' '${v6}'; exit ${v6Exit} ;;
  *) printf '%s\\n' '${v4}'; exit ${v4Exit} ;;
esac
`);
    chmodSync(ipScript, 0o755);
    mockIpPath = ipBin + path.delimiter + process.env.PATH;
  }
  function run(...args) {
    return spawnSync('bash', [shellPath(fileURLToPath(helper)), ...args], {
      encoding: 'utf8', timeout: 10000,
        env: { ...process.env, ...(mockIpPath ? { PATH: mockIpPath } : {}), BB: shellPath(bb), ABP_HISTORY_LOG_SCRIPT: shellPath(historyLogger), ABP_DNS_TRANSITION_LOCKED: '1',
        ABP_AGH_DIR: shellPath(agh), ABP_STATE_DIR: shellPath(state), ABP_MODULE_DIR: shellPath(mod),
        ABP_SYS_CLASS_NET: shellPath(sys), ABP_PROC_ROOT: shellPath(proc),
        ABP_NETPROXY_DIR: shellPath(netproxyDir), NETPROXY_STATUS: shellPath(netproxyStatus),
        FIREWALL_STATE: shellPath(fwState), FIREWALL_CALLS: shellPath(calls), FAIL_DISABLE: failDisable ? '1' : '0', FAIL_ENABLE: failEnable ? '1' : '0',
        DESCRIPTION_FILE: shellPath(description), DESCRIPTION_CALLS: shellPath(descriptionCalls), FAIL_DESCRIPTION: failDescription ? '1' : '0' },
    });
  }
  const readIfPresent = file => {
    try { return readFileSync(file, 'utf8'); } catch (error) {
      if (error.code === 'ENOENT') return '';
      throw error;
    }
  };
  return { root, run, setNetProxyStatus: value => writeFileSync(netproxyStatus, value + '\n'),
    setEnableFailure: enabled => { failEnable = enabled; },
    state: name => readIfPresent(path.join(state, name)).trim(), writeState: (name, value) => writeFileSync(path.join(state, name), value), firewall: () => readFileSync(fwState, 'utf8').trim(), calls: () => readIfPresent(calls), history: () => readIfPresent(path.join(agh, 'history.log')), description: () => readIfPresent(description), descriptionCalls: () => readIfPresent(descriptionCalls) };
}

for (const backend of ['tun', 'ebpf']) {
  test(`running NetProxy ${backend} automatically bypasses DNS takeover and resumes after stop`, t => {
    const f = fixture(t, { netproxy: backend, interfaces: backend === 'tun' ? [['netproxy', '0x1001']] : [] });
    assert.equal(f.run('start-guard').stdout.trim(), 'paused-netproxy');
    assert.equal(f.state('vpn-compat-state'), `netproxy_${backend}`);
    assert.equal(f.firewall(), '0');
    assert.equal(f.state('dns-takeover'), 'on');
    f.setNetProxyStatus('unknown');
    assert.equal(f.run('watch').status, 0);
    assert.equal(f.firewall(), '0');
    f.setNetProxyStatus('stopped');
    for (let i = 0; i < 2; i++) {
      assert.equal(f.run('watch').status, 0);
      assert.equal(f.firewall(), '0');
    }
    assert.equal(f.run('watch').status, 0);
    assert.equal(f.firewall(), '1');
  });
}

test('running NetProxy ebpf_direct keeps DNS takeover active without pausing', t => {
  const f = fixture(t, { netproxy: 'ebpf_direct', interfaces: [] });
  assert.equal(f.run('start-guard').stdout.trim(), 'ready');
  assert.equal(f.run('netproxy-status').stdout.trim(), 'ebpf_direct');
  assert.equal(f.state('vpn-compat-state'), '');
  assert.equal(f.firewall(), '1');
  assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '1');
});

test('NetProxy ebpf_direct still pauses when tun/wg is active or interfaces are unreadable, and recovers when stable', t => {
  const withTun = fixture(t, { netproxy: 'ebpf_direct', interfaces: [['wg0', '0x1001']] });
  assert.equal(withTun.run('start-guard').stdout.trim(), 'paused-vpn');
  assert.equal(withTun.state('vpn-compat-state'), 'vpn');
  assert.equal(withTun.firewall(), '0');

  const unreadable = fixture(t, { netproxy: 'ebpf_direct', netReadable: false });
  assert.equal(unreadable.run('start-guard').stdout.trim(), 'paused-unknown');
  assert.equal(unreadable.state('vpn-compat-state'), 'unknown');
  assert.equal(unreadable.firewall(), '0');

  const switchMode = fixture(t, { netproxy: 'ebpf_direct', interfaces: [] });
  switchMode.setNetProxyStatus('ebpf');
  assert.equal(switchMode.run('watch').status, 0);
  assert.equal(switchMode.state('vpn-compat-state'), 'netproxy_ebpf');
  assert.equal(switchMode.firewall(), '0');
  switchMode.setNetProxyStatus('ebpf_direct');
  for (let i = 0; i < 2; i++) {
    assert.equal(switchMode.run('watch').status, 0);
    assert.equal(switchMode.firewall(), '0');
  }
  assert.equal(switchMode.run('watch').status, 0);
  assert.equal(switchMode.firewall(), '1');
  assert.equal(switchMode.state('vpn-compat-state'), '');
});

test('upgrading from legacy netproxy_ebpf pause state recovers under ebpf_direct and manual takeover off stays absent', t => {
  const f = fixture(t, { netproxy: 'ebpf_direct', paused: 'netproxy_ebpf', redirect: false, interfaces: [] });
  for (let i = 0; i < 3; i++) assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '1');
  assert.equal(f.state('vpn-compat-state'), '');

  const off = fixture(t, { netproxy: 'ebpf_direct', takeover: 'off', redirect: false, interfaces: [] });
  assert.equal(off.run('start-guard').stdout.trim(), 'ready');
  assert.equal(off.run('watch').status, 0);
  assert.equal(off.firewall(), '0');
});

for (const compat of ['on', 'off']) {
  test(`failed startup DNS takeover retries after the firewall becomes available (compatibility ${compat})`, t => {
    const f = fixture(t, { compat, redirect: false, failEnable: true });
    assert.equal(f.run('start-redirect').status, 1);
    assert.equal(f.state('vpn-compat-state'), 'error');
    assert.equal(f.firewall(), '0');
    assert.equal(f.state('dns-takeover'), 'on');

    f.setEnableFailure(false);
    for (let i = 0; i < 3; i++) assert.equal(f.run('watch').status, 0);
    assert.equal(f.firewall(), '1');
    assert.equal(f.state('vpn-compat-state'), '');
  });
}

test('installed but stopped NetProxy does not pause filtering', t => {
  const f = fixture(t, { netproxy: 'stopped' });
  assert.equal(f.run('start-guard').stdout.trim(), 'ready');
  assert.equal(f.run('netproxy-status').stdout.trim(), 'stopped');
  assert.equal(f.firewall(), '1');
});

test('watch retries DNS cleanup when takeover and VPN compatibility are both off', t => {
  const f = fixture(t, { compat: 'off', takeover: 'off', redirect: true, paused: false });
  const r = f.run('watch');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.firewall(), '0');
  assert.equal(f.state('dns-takeover'), 'off');
});

test('failed retry keeps takeover off and does not claim redirect cleanup', t => {
  const f = fixture(t, { compat: 'off', takeover: 'off', redirect: true, paused: false, failDisable: true });
  const r = f.run('watch');
  assert.notEqual(r.status, 0);
  assert.equal(f.firewall(), '1');
  assert.equal(f.state('dns-takeover'), 'off');
});

test('startup pauses only module DNS redirection when a TUN interface is present', t => {
  const f = fixture(t, { vpn: true, paused: false });
  const r = f.run('start-guard');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'paused-vpn', 'firewall log output must not pollute the start guard result');
  assert.equal(f.state('vpn-compat-state'), 'vpn');
  assert.equal(f.state('dns-takeover'), 'on');
  assert.equal(f.firewall(), '0');
  assert.match(f.history(), /过滤核心继续运行/);
  assert.match(f.description(), /VPN 旁路/);
});

test('a down kernel tunl0 placeholder is not mistaken for an active VPN', t => {
  const f = fixture(t, { interfaces: [['tunl0', '0x80']] });
  const r = f.run('detect');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'absent');
});

test('custom-named active TUN interface with sysfs tun_flags and default route triggers VPN bypass', t => {
  const f = fixture(t, {
    interfaces: [['wlan0', '0x1003'], ['Meta', '0x1091', '0x1001']],
    paused: false,
    ip: { v4: 'default dev Meta scope link' },
  });
  assert.equal(f.run('detect').stdout.trim(), 'active');
  const r = f.run('start-guard');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'paused-vpn');
  assert.equal(f.state('vpn-compat-state'), 'vpn');
  assert.equal(f.firewall(), '0');
  assert.match(f.history(), /接口（Meta）/);
});

test('system clatd/dummy/tunnel interfaces with tun_flags are never mistaken for a VPN', t => {
  const f = fixture(t, {
    interfaces: [
      ['wlan0', '0x1003'],
      ['lo', '0x1003', '0x1001'],
      ['dummy0', '0x1003', '0x1001'],
      ['tunl0', '0x1003', '0x1001'],
      ['sit0', '0x1003', '0x1001'],
      ['ip6tnl0', '0x1003', '0x1001'],
      ['gre0', '0x1003', '0x1001'],
      ['v4-rmnet_data4', '0x1003', '0x1001'],
      ['v4-wlan0', '0x1003', '0x1001'],
      ['clat4', '0x1003', '0x1001'],
    ],
    // Even a default route mock must not override the known non-VPN ignore list.
    ip: { v4: 'default dev ignored scope link', v6: 'default dev ignored metric 1024' },
  });
  const detect = f.run('detect');
  assert.equal(detect.status, 0, detect.stderr);
  assert.equal(detect.stdout.trim(), 'absent');
  assert.equal(f.run('start-guard').stdout.trim(), 'ready');
  assert.equal(f.state('vpn-compat-state'), '');
  assert.equal(f.firewall(), '1');
});

test('custom-named TUN without default/half-space routes is not treated as a VPN', t => {
  const f = fixture(t, {
    interfaces: [['oplus_sla', '0x1091', '0x1001']],
    paused: false,
    ip: {
      v4: '172.30.0.1 dev oplus_sla scope link\n172.30.1.0/24 dev oplus_sla scope link',
      v6: 'fe80::/64 dev oplus_sla metric 256',
    },
  });
  const detect = f.run('detect');
  assert.equal(detect.status, 0, detect.stderr);
  assert.equal(detect.stdout.trim(), 'absent');
  assert.equal(f.run('start-guard').stdout.trim(), 'ready');
  assert.equal(f.state('vpn-compat-state'), '');
  assert.equal(f.firewall(), '1');
});

test('custom-named TUN with default or half-space routes triggers paused-vpn', t => {
  const cases = [
    ['Meta', { v4: 'default dev Meta scope link' }],
    ['sing-tun', { v4: '0.0.0.0/1 dev sing-tun scope link' }],
    ['sing-tun', { v4: '128.0.0.0/1 dev sing-tun scope link' }],
    ['Meta', { v4: '0.0.0.0/0 dev Meta scope link' }],
    ['Meta', { v6: '::/0 dev Meta metric 1024' }],
    ['sing-tun', { v6: '::/1 dev sing-tun metric 1024' }],
    ['sing-tun', { v6: '8000::/1 dev sing-tun metric 1024' }],
  ];
  for (const [name, ip] of cases) {
    const f = fixture(t, { interfaces: [[name, '0x1091', '0x1001']], paused: false, ip });
    assert.equal(f.run('detect').stdout.trim(), 'active', `${name} ${JSON.stringify(ip)}`);
  }
  const defaultRoute = fixture(t, {
    interfaces: [['Meta', '0x1091', '0x1001']],
    paused: false,
    ip: { v4: 'default dev Meta scope link' },
  });
  const r = defaultRoute.run('start-guard');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'paused-vpn');
  assert.equal(defaultRoute.state('vpn-compat-state'), 'vpn');
  assert.equal(defaultRoute.firewall(), '0');
  assert.match(defaultRoute.history(), /接口（Meta）/);

  const halfSpace = fixture(t, {
    interfaces: [['sing-tun', '0x1091', '0x1001']],
    paused: false,
    ip: { v4: '0.0.0.0/1 dev sing-tun scope link' },
  });
  const half = halfSpace.run('start-guard');
  assert.equal(half.status, 0, half.stderr);
  assert.equal(half.stdout.trim(), 'paused-vpn');
  assert.equal(halfSpace.state('vpn-compat-state'), 'vpn');
  assert.match(halfSpace.history(), /接口（sing-tun）/);
});

test('custom-named TUN with unreadable ip route state fails open as active', t => {
  const f = fixture(t, {
    interfaces: [['Meta', '0x1091', '0x1001']],
    paused: false,
    ip: { v4Exit: 127, v6Exit: 127 },
  });
  assert.equal(f.run('detect').stdout.trim(), 'active');
  const r = f.run('start-guard');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'paused-vpn');
  assert.equal(f.state('vpn-compat-state'), 'vpn');
  assert.equal(f.firewall(), '0');
});

test('standard VPN interface names stay active on IFF_UP without route inspection', t => {
  for (const name of ['tun0', 'wg0', 'tailscale0']) {
    const f = fixture(t, {
      interfaces: [[name, '0x1001', name === 'tun0' ? '0x1001' : undefined]],
      paused: false,
      ip: { v4: '172.30.0.1 dev wlan0 scope link' },
    });
    const detect = f.run('detect');
    assert.equal(detect.status, 0, detect.stderr);
    assert.equal(detect.stdout.trim(), 'active', `${name} should stay active on IFF_UP`);
  }
});

test('active TAP or non-IFF_TUN tun_flags is not mistaken for a VPN tunnel', t => {
  const f = fixture(t, { interfaces: [['wlan0', '0x1003'], ['tap0', '0x1003', '0x1002'], ['brtap0', '0x1003', '0x0002'], ['tun9', '0x1003', '0x1002'], ['other0', '0x1003', '0x1000'], ['zero0', '0x1003', '0x0000']] });
  const r = f.run('detect');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'absent');
});

test('down custom-named TUN interface and module down empty tun0 do not trigger VPN bypass', t => {
  const f = fixture(t, { interfaces: [['tun0', '0x1090', '0x1001'], ['sing-tun', '0x1090', '0x1001'], ['wlan0', '0x1003']] });
  const r = f.run('detect');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'absent');
});

test('active wg0, utun0 and tailscale0 interfaces trigger VPN bypass via name fallback', t => {
  for (const name of ['wg0', 'utun0', 'tailscale0']) {
    const f = fixture(t, { interfaces: [[name, '0x1091']] });
    const r = f.run('detect');
    assert.equal(r.status, 0, r.stderr);
    assert.equal(r.stdout.trim(), 'active', `${name} should be detected as active`);
  }
});

test('malformed hex tun_flags or flags on a tunnel interface fail open as unknown without arithmetic error', t => {
  for (const bad of ['not-hex', '0x1001xyz', '0x1g', '0x', '']) {
    const r = fixture(t, { interfaces: [['Meta', '0x1091', bad]] }).run('detect');
    assert.equal(r.status, 0, `tun_flags=${JSON.stringify(bad)} stderr=${r.stderr}`);
    assert.equal(r.stdout.trim(), 'unknown', `tun_flags=${JSON.stringify(bad)} should be unknown`);
  }
  for (const badFlags of ['0x1091xyz', '0x1g', '', null]) {
    const r = fixture(t, { interfaces: [['Meta', badFlags, '0x1001']] }).run('detect');
    assert.equal(r.status, 0, `flags=${JSON.stringify(badFlags)} stderr=${r.stderr}`);
    assert.equal(r.stdout.trim(), 'unknown', `flags=${JSON.stringify(badFlags)} should be unknown`);
  }
});

test('an unreadable matching tunnel state remains unknown', t => {
  const f = fixture(t, { interfaces: [['tun0', null]] });
  const r = f.run('detect');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'unknown');
});

test('an unreadable interface directory pauses rather than assuming VPN is absent', t => {
  const f = fixture(t, { netReadable: false });
  const r = f.run('start-guard');
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /paused-unknown/);
  assert.equal(f.state('vpn-compat-state'), 'unknown');
  assert.equal(f.firewall(), '0');
  assert.match(f.description(), /代理状态未知/);
});

test('redirect resumes only after three consecutive confirmed VPN-absent checks', t => {
  const f = fixture(t, { vpn: false, paused: true, redirect: false });
  for (let i = 0; i < 2; i += 1) {
    const r = f.run('watch');
    assert.equal(r.status, 0, r.stderr);
    assert.equal(f.firewall(), '0');
    assert.equal(f.state('vpn-compat-state'), 'resume_wait');
    assert.match(f.description(), /等待代理稳定停止/);
  }
  const last = f.run('watch');
  assert.equal(last.status, 0, last.stderr);
  assert.equal(f.firewall(), '1');
  assert.equal(f.state('dns-takeover'), 'on');
  assert.equal(f.state('vpn-compat-state'), '');
  assert.match(f.history(), /连续稳定/);
  assert.match(f.description(), /DNS 防护运行中/);
  assert.doesNotMatch(f.description(), /VPN 旁路/);
});

test('manual takeover off wins over VPN auto-resume', t => {
  const f = fixture(t, { vpn: false, paused: true, takeover: 'off', redirect: false });
  const r = f.run('watch');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.firewall(), '0');
  assert.equal(f.state('dns-takeover'), 'off');
  assert.equal(f.state('vpn-compat-state'), '');
  assert.doesNotMatch(f.calls(), /enable/);
  assert.match(f.description(), /接管关闭/);
});

test('manual takeover on while VPN is active records intent without restoring redirect', t => {
  const f = fixture(t, { vpn: true, takeover: 'off', redirect: false });
  const r = f.run('set-takeover', 'on');
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /preference saved/);
  assert.equal(f.state('dns-takeover'), 'on');
  assert.equal(f.state('vpn-compat-state'), 'vpn');
  assert.equal(f.firewall(), '0');
  assert.match(f.description(), /VPN 旁路/);
});

test('manual takeover on requires the resolver to be ready before adding redirects', t => {
  const f = fixture(t, { vpn: false, takeover: 'off', redirect: false, core: false });
  const r = f.run('set-takeover', 'on');
  assert.notEqual(r.status, 0);
  assert.match(r.stderr, /both DNS listeners must be ready/);
  assert.equal(f.state('dns-takeover'), 'off');
  assert.equal(f.firewall(), '0');
  assert.doesNotMatch(f.calls(), /enable/);
});

test('manual takeover off persists the choice if firewall cleanup needs retry', t => {
  const f = fixture(t, { takeover: 'on', redirect: true, failDisable: true });
  const r = f.run('set-takeover', 'off');
  assert.notEqual(r.status, 0);
  assert.equal(f.state('dns-takeover'), 'off');
  assert.equal(f.state('vpn-compat-state'), 'error');
  assert.equal(f.firewall(), '1');
  assert.match(f.description(), /重定向错误/);
  const retry = f.run('watch');
  assert.notEqual(retry.status, 0);
  assert.doesNotMatch(f.calls(), /enable/);
});

test('failed initial VPN bypass keeps compatibility enabled for watchdog retry', t => {
  const f = fixture(t, { vpn: true, failDisable: true });
  const r = f.run('set-mode', 'on');
  assert.notEqual(r.status, 0);
  assert.equal(f.state('vpn-compat'), 'on');
  assert.equal(f.state('vpn-compat-state'), 'error');
  assert.equal(f.firewall(), '1');
  assert.match(f.description(), /重定向错误/);
});

test('repeated VPN checks do not rebuild an already absent redirect chain', t => {
  const f = fixture(t, { vpn: true, paused: true, redirect: false });
  f.run('start-guard');
  f.run('start-guard');
  assert.equal((f.calls().match(/^disable$/gm) || []).length, 0);
});

test('disabling compatibility restores the saved takeover preference after listener checks', t => {
  const f = fixture(t, { vpn: true, redirect: false });
  const r = f.run('set-mode', 'off');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.state('vpn-compat'), 'off');
  assert.equal(f.state('dns-takeover'), 'on');
  assert.equal(f.firewall(), '1');
  assert.match(f.description(), /DNS 防护运行中/);
});

test('a dead or unready resolver is never reconnected after the stability window', t => {
  const f = fixture(t, { vpn: false, paused: true, redirect: false, core: false });
  for (let i = 0; i < 3; i += 1) assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '0');
  assert.equal(f.state('vpn-compat-state'), 'resume_wait');
  assert.doesNotMatch(f.calls(), /enable/);
  assert.match(f.description(), /未就绪/);
});

test('failed auto-resume never advertises active DNS protection', t => {
  const f = fixture(t, { vpn: false, paused: true, redirect: false, failEnable: true });
  for (let i = 0; i < 3; i += 1) f.run('watch');
  assert.equal(f.firewall(), '0');
  assert.equal(f.state('vpn-compat-state'), 'error');
  assert.match(f.description(), /重定向错误/);
});

test('unchanged VPN polls do not rewrite the manager description', t => {
  const f = fixture(t, { vpn: true, paused: false });
  for (let i = 0; i < 3; i += 1) assert.equal(f.run('watch').status, 0);
  assert.match(f.description(), /VPN 旁路/);
  assert.equal(f.descriptionCalls().trim().split('\n').length, 1);
});

test('manager description failure never changes DNS transition success', t => {
  const f = fixture(t, { vpn: false, paused: true, redirect: false, failDescription: true });
  for (let i = 0; i < 3; i += 1) assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '1');
  assert.equal(f.state('vpn-compat-state'), '');
});

test('missing compatibility setting preserves legacy behavior and never auto-mutates redirects', t => {
  const f = fixture(t, { vpn: true, paused: false, compat: null, redirect: true });
  const r = f.run('watch');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.firewall(), '1');
  assert.equal(f.state('vpn-compat-state'), '');
  assert.equal(f.calls(), '');
});

test('scope refresh rebuilds active redirects without changing saved preferences', t => {
  const f = fixture(t), result = f.run('refresh');
  assert.equal(result.status, 0, result.stderr);
  assert.equal(f.calls(), 'enable\n');
  assert.equal(f.state('dns-takeover'), 'on');
  assert.equal(f.state('vpn-compat'), 'on');
  assert.equal(result.stderr, '', 'readonly settings must not be sourced repeatedly');
  assert.match(result.stdout, /无需更新订阅规则/);
});

for (const options of [{ takeover: 'off' }, { firewallEnabled: 'false' }, { disabled: true }, { core: false }]) {
  test('scope refresh saves settings without resuming inactive DNS: ' + JSON.stringify(options), t => {
    const f = fixture(t, options), result = f.run('refresh');
    assert.equal(result.status, 0, result.stderr);
    assert.equal(f.firewall(), '0');
    assert.equal(f.calls(), 'disable\n');
    assert.equal(f.state('dns-takeover'), options.takeover || 'on');
    assert.match(result.stdout, /当前未启用 DNS 重定向/);
  });
}

for (const options of [{ takeover: 'invalid' }, { firewallEnabled: 'invalid' }, { takeover: 'off', failDisable: true }]) {
  test('scope refresh does not treat invalid intent or failed cleanup as success: ' + JSON.stringify(options), t => {
    const f = fixture(t, options), result = f.run('refresh');
    assert.notEqual(result.status, 0);
    assert.doesNotMatch(f.calls(), /enable/);
    assert.match(f.description(), /重定向错误/);
  });
}

for (const [options, expected] of [[{ vpn: true }, 'vpn'], [{ netReadable: false }, 'unknown'],
  [{ paused: true, redirect: false }, 'resume_wait'], [{ paused: true, redirect: true }, 'resume_wait']]) {
  test('scope refresh respects VPN bypass/recovery: ' + expected, t => {
    const f = fixture(t, options), result = f.run('refresh');
    assert.equal(result.status, 0, result.stderr);
    assert.equal(f.firewall(), '0');
    assert.doesNotMatch(f.calls(), /enable/);
    assert.equal(f.state('vpn-compat-state'), expected);
    assert.equal(f.state('dns-takeover'), 'on');
    assert.equal(f.state('vpn-compat'), 'on');
    assert.match(result.stdout, /暂不接管 DNS/);
  });
}

test('scope refresh leaves redirects off when installing the new rules fails', t => {
  const f = fixture(t, { failEnable: true }), result = f.run('refresh');
  assert.notEqual(result.status, 0);
  assert.equal(f.firewall(), '0');
  assert.equal(f.calls(), 'enable\ndisable\n');
  assert.equal(f.state('vpn-compat-state'), 'error');
  assert.equal(f.state('dns-takeover'), 'on');
  assert.match(f.description(), /重定向错误/);
});

for (const firewallEnabled of ['false', 'invalid']) test('VPN disconnect does not override disabled/invalid firewall settings: ' + firewallEnabled, t => {
  const f = fixture(t, { paused: true, redirect: false, firewallEnabled });
  for (let i = 0; i < 3; i += 1) assert.equal(f.run('watch').status, 0);
  assert.equal(f.firewall(), '0');
  assert.doesNotMatch(f.calls(), /enable/);
  assert.equal(f.state('dns-takeover'), 'on');
  assert.equal(f.state('vpn-compat'), 'on');
  if (firewallEnabled === 'false') assert.match(f.description(), /接管关闭/);
  else assert.match(f.description(), /重定向错误/);
});

test('set-mode on restores redirect immediately when no proxy is active and prior pause state is stale', t => {
  const f = fixture(t, { paused: true, redirect: false, compat: 'off' });
  const r = f.run('set-mode', 'on');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.state('vpn-compat'), 'on');
  assert.equal(f.state('vpn-compat-state'), '');
  assert.equal(f.firewall(), '1');
});

test('watch heals orphaned resume_wait or vpn state when vpn-compat is off', t => {
  for (const stale of ['resume_wait', 'vpn']) {
    const f = fixture(t, { paused: false, redirect: false, compat: 'off' });
    f.writeState('vpn-compat-state', stale + '\n');
    const r = f.run('watch');
    assert.equal(r.status, 0, r.stderr);
    assert.equal(f.state('vpn-compat-state'), '');
    assert.equal(f.firewall(), '1');
  }
});

function runWithMockNetfilter(f, rules, ...args) {
  const bin = path.join(f.root, 'nf-bin');
  mkdirSync(bin, { recursive: true });
  for (const [cmd, tables] of Object.entries(rules)) {
    const script = path.join(bin, cmd);
    const mangle = (tables.mangle ?? '').replace(/'/g, "'\\''");
    const nat = (tables.nat ?? '').replace(/'/g, "'\\''");
    writeFileSync(script, `#!/bin/sh
table=''
prev=''
for a in "$@"; do
  if [ "$prev" = '-t' ]; then table=$a; fi
  prev=$a
done
case "$table" in
  mangle) printf '%s\\n' '${mangle}' ;;
  nat) printf '%s\\n' '${nat}' ;;
  *) exit 1 ;;
esac
`);
    chmodSync(script, 0o755);
  }
  return spawnSync('bash', [shellPath(fileURLToPath(helper)), ...args], {
    encoding: 'utf8',
    timeout: 10000,
    env: {
      ...process.env,
      PATH: bin + path.delimiter + process.env.PATH,
      BB: shellPath(path.join(f.root, 'busybox')),
      ABP_HISTORY_LOG_SCRIPT: shellPath(historyLogger),
      ABP_DNS_TRANSITION_LOCKED: '1',
      ABP_AGH_DIR: shellPath(path.join(f.root, 'agh')),
      ABP_STATE_DIR: shellPath(path.join(f.root, 'state')),
      ABP_MODULE_DIR: shellPath(path.join(f.root, 'module')),
      ABP_SYS_CLASS_NET: shellPath(path.join(f.root, 'net')),
      ABP_PROC_ROOT: shellPath(path.join(f.root, 'proc')),
      ABP_NETPROXY_DIR: shellPath(path.join(f.root, 'netproxy')),
      NETPROXY_STATUS: shellPath(path.join(f.root, 'netproxy-status')),
    },
  });
}

test('detects third-party TPROXY on iptables-legacy and ignores own ADGUARD_TPROXY_DNS chain', t => {
  const f = fixture(t, { interfaces: [] });
  const ownOnly = runWithMockNetfilter(f, {
    'iptables-legacy': { mangle: '-A ADGUARD_TPROXY_DNS -p udp --dport 53 -j TPROXY --on-port 5591' },
  }, 'proxy-conflict');
  assert.equal(ownOnly.status, 0, ownOnly.stderr);
  assert.equal(ownOnly.stdout.trim(), 'none');

  const hit = runWithMockNetfilter(f, {
    'iptables-legacy': { mangle: '-A PREROUTING -j BOX_LOCAL\n-A BOX_LOCAL -p udp -j TPROXY --on-port 1536 --tproxy-mark 0x1/0x1' },
  }, 'proxy-conflict');
  assert.equal(hit.status, 0, hit.stderr);
  assert.equal(hit.stdout.trim(), 'tproxy');

  const orphan = runWithMockNetfilter(f, {
    'iptables-legacy': { mangle: '-A BOX_ORPHAN -p udp -j TPROXY --on-port 1536 --tproxy-mark 0x1/0x1' },
  }, 'proxy-conflict');
  assert.equal(orphan.status, 0, orphan.stderr);
  assert.equal(orphan.stdout.trim(), 'none');

  const detect = runWithMockNetfilter(f, {
    'iptables-legacy': { mangle: '-A PREROUTING -j BOX_LOCAL\n-A BOX_LOCAL -p udp -j TPROXY --on-port 1536 --tproxy-mark 0x1/0x1' },
  }, 'detect');
  assert.equal(detect.stdout.trim(), 'active');
});

test('detects third-party NAT port-53 REDIRECT/DNAT and ignores own chains, POSTROUTING, negated, commented, orphan, and port 5353', t => {
  const f = fixture(t, { interfaces: [] });
  const ignored = runWithMockNetfilter(f, {
    ip6tables: {
      nat: [
        '-A OUTPUT -j ADGUARD_REDIRECT_DNS6',
        '-A ADGUARD_REDIRECT_DNS6 -p udp --dport 53 -j DNAT --to-destination [::1]:5591',
        '-A ADGUARD_REDIRECT_DNS -p udp --dport 53 -j REDIRECT --to-ports 5591',
        '-A ADGUARD_HOTSPOT_DNS -p udp --dport 53 -j REDIRECT --to-ports 5591',
        '-A POSTROUTING -p udp --dport 53 -j DNAT --to-destination 1.1.1.1:53',
        '-A OUTPUT -p udp --dport 5353 -j REDIRECT --to-ports 1053',
        '-A OUTPUT -p udp ! --dport 53 -j REDIRECT --to-ports 1053',
        '-A OUTPUT -m comment --comment "--dport 53 -j REDIRECT" -j RETURN',
        '-A BOX_ORPHAN -p udp --dport 53 -j REDIRECT --to-ports 1053',
      ].join('\n'),
    },
  }, 'proxy-conflict');
  assert.equal(ignored.status, 0, ignored.stderr);
  assert.equal(ignored.stdout.trim(), 'none');

  const hitRedirect = runWithMockNetfilter(f, {
    ip6tables: { nat: '-A OUTPUT -j CLASH_DNS_LOCAL\n-A CLASH_DNS_LOCAL -p udp -m udp --dport 53 -j REDIRECT --to-ports 1053' },
  }, 'proxy-conflict');
  assert.equal(hitRedirect.status, 0, hitRedirect.stderr);
  assert.equal(hitRedirect.stdout.trim(), 'nat_dns');

  const hitDnat = runWithMockNetfilter(f, {
    iptables: { nat: '-A OUTPUT -j BOX_DNS\n-A BOX_DNS -p tcp -m multiport --dports 853,53 -j DNAT --to-destination 127.0.0.1:1053' },
  }, 'detect');
  assert.equal(hitDnat.status, 0, hitDnat.stderr);
  assert.equal(hitDnat.stdout.trim(), 'active');

  const hitRange = runWithMockNetfilter(f, {
    iptables: { nat: '-A PREROUTING -p udp -m multiport --dports 50:60 -j REDIRECT --to-ports 1053' },
  }, 'proxy-conflict');
  assert.equal(hitRange.status, 0, hitRange.stderr);
  assert.equal(hitRange.stdout.trim(), 'nat_dns');
});

test('dedupes multi-call binaries per address family so shared iptables/ip6tables still checks IPv6', t => {
  const f = fixture(t, { interfaces: [] });
  const bin = path.join(f.root, 'multicall-bin');
  mkdirSync(bin, { recursive: true });
  const sharedReadlink = path.join(bin, 'readlink');
  writeFileSync(sharedReadlink, '#!/bin/sh\nprintf "%s\\n" "/system/bin/xtables-multi"\n');
  chmodSync(sharedReadlink, 0o755);
  const v4 = path.join(bin, 'iptables');
  writeFileSync(v4, '#!/bin/sh\nexit 0\n');
  chmodSync(v4, 0o755);
  const v6 = path.join(bin, 'ip6tables');
  writeFileSync(v6, `#!/bin/sh
table=''
prev=''
for a in "$@"; do
  if [ "$prev" = '-t' ]; then table=$a; fi
  prev=$a
done
if [ "$table" = 'nat' ]; then
  printf '%s\\n' '-A OUTPUT -p udp --dport 53 -j REDIRECT --to-ports 1053'
fi
exit 0
`);
  chmodSync(v6, 0o755);
  // Make busybox readlink -f also return the shared multi-call binary path.
  const bb = path.join(f.root, 'busybox');
  writeFileSync(bb, readFileSync(bb, 'utf8').replace('case "$1" in', 'case "$1" in\n  readlink) printf "%s\\n" "/system/bin/xtables-multi" ;;'));
  chmodSync(bb, 0o755);
  const res = spawnSync('bash', [shellPath(fileURLToPath(helper)), 'proxy-conflict'], {
    encoding: 'utf8',
    timeout: 10000,
    env: {
      ...process.env,
      PATH: bin + path.delimiter + process.env.PATH,
      BB: shellPath(bb),
      ABP_HISTORY_LOG_SCRIPT: shellPath(historyLogger),
      ABP_DNS_TRANSITION_LOCKED: '1',
      ABP_AGH_DIR: shellPath(path.join(f.root, 'agh')),
      ABP_STATE_DIR: shellPath(path.join(f.root, 'state')),
      ABP_MODULE_DIR: shellPath(path.join(f.root, 'module')),
      ABP_SYS_CLASS_NET: shellPath(path.join(f.root, 'net')),
      ABP_PROC_ROOT: shellPath(path.join(f.root, 'proc')),
      ABP_NETPROXY_DIR: shellPath(path.join(f.root, 'netproxy')),
      NETPROXY_STATUS: shellPath(path.join(f.root, 'netproxy-status')),
    },
  });
  assert.equal(res.status, 0, res.stderr);
  assert.equal(res.stdout.trim(), 'nat_dns');
});

test('proxy-conflict returns unknown when all netfilter backends fail to read', t => {
  const f = fixture(t, { interfaces: [] });
  const bin = path.join(f.root, 'fail-bin');
  mkdirSync(bin, { recursive: true });
  const bad = path.join(bin, 'iptables');
  writeFileSync(bad, '#!/bin/sh\nexit 1\n');
  chmodSync(bad, 0o755);
  const res = spawnSync('bash', [shellPath(fileURLToPath(helper)), 'proxy-conflict'], {
    encoding: 'utf8',
    timeout: 10000,
    env: {
      ...process.env,
      PATH: bin + path.delimiter + process.env.PATH,
      BB: shellPath(path.join(f.root, 'busybox')),
      ABP_HISTORY_LOG_SCRIPT: shellPath(historyLogger),
      ABP_DNS_TRANSITION_LOCKED: '1',
      ABP_AGH_DIR: shellPath(path.join(f.root, 'agh')),
      ABP_STATE_DIR: shellPath(path.join(f.root, 'state')),
      ABP_MODULE_DIR: shellPath(path.join(f.root, 'module')),
      ABP_SYS_CLASS_NET: shellPath(path.join(f.root, 'net')),
      ABP_PROC_ROOT: shellPath(path.join(f.root, 'proc')),
      ABP_NETPROXY_DIR: shellPath(path.join(f.root, 'netproxy')),
      NETPROXY_STATUS: shellPath(path.join(f.root, 'netproxy-status')),
    },
  });
  assert.equal(res.status, 0, res.stderr);
  assert.equal(res.stdout.trim(), 'unknown');
});

test('prefers adblock-bootstrap proxy-conflict when available and falls back to shell on error or invalid output', t => {
  const f = fixture(t, { interfaces: [] });
  const bootstrap = path.join(f.root, 'agh/bin/adblock-bootstrap');
  const marker = path.join(f.root, 'iptables-called');
  const bin = path.join(f.root, 'fallback-bin');
  mkdirSync(bin, { recursive: true });
  const ipt = path.join(bin, 'iptables');
  writeFileSync(ipt, `#!/bin/sh\necho 1 >> "${shellPath(marker)}"\nprintf '%s\\n' '-A OUTPUT -p udp --dport 53 -j REDIRECT --to-ports 1053'\n`);
  chmodSync(ipt, 0o755);

  const runWithHelper = (helperScript, ...args) => {
    writeFileSync(bootstrap, helperScript);
    chmodSync(bootstrap, 0o755);
    return spawnSync('bash', [shellPath(fileURLToPath(helper)), ...args], {
      encoding: 'utf8',
      timeout: 10000,
      env: {
        ...process.env,
        PATH: bin + path.delimiter + process.env.PATH,
        BB: shellPath(path.join(f.root, 'busybox')),
        ABP_HISTORY_LOG_SCRIPT: shellPath(historyLogger),
        ABP_DNS_TRANSITION_LOCKED: '1',
        ABP_AGH_DIR: shellPath(path.join(f.root, 'agh')),
        ABP_STATE_DIR: shellPath(path.join(f.root, 'state')),
        ABP_MODULE_DIR: shellPath(path.join(f.root, 'module')),
        ABP_SYS_CLASS_NET: shellPath(path.join(f.root, 'net')),
        ABP_PROC_ROOT: shellPath(path.join(f.root, 'proc')),
        ABP_NETPROXY_DIR: shellPath(path.join(f.root, 'netproxy')),
        NETPROXY_STATUS: shellPath(path.join(f.root, 'netproxy-status')),
      },
    });
  };

  // Go helper returns none -> trust it without invoking shell iptables fallback.
  const goNone = runWithHelper('#!/bin/sh\n[ "$1" = proxy-conflict ] && { echo none; exit 0; }\nexit 1\n', 'proxy-conflict');
  assert.equal(goNone.status, 0, goNone.stderr);
  assert.equal(goNone.stdout.trim(), 'none');
  assert.equal(f.state('__missing__'), '');
  assert.throws(() => readFileSync(marker, 'utf8'));

  // Go helper returns tproxy -> detect returns active without invoking shell iptables.
  const goActive = runWithHelper('#!/bin/sh\n[ "$1" = proxy-conflict ] && { echo tproxy; exit 0; }\nexit 1\n', 'detect');
  assert.equal(goActive.status, 0, goActive.stderr);
  assert.equal(goActive.stdout.trim(), 'active');
  assert.throws(() => readFileSync(marker, 'utf8'));

  // Go helper returns invalid output -> falls back to shell iptables.
  const badOut = runWithHelper('#!/bin/sh\n[ "$1" = proxy-conflict ] && { echo garbage; exit 0; }\nexit 1\n', 'proxy-conflict');
  assert.equal(badOut.status, 0, badOut.stderr);
  assert.equal(badOut.stdout.trim(), 'nat_dns');
  assert.match(readFileSync(marker, 'utf8'), /1/);
});

test('custom TUN route check tolerates single-family ip failure and distinguishes unicast vs unreachable default', t => {
  // IPv6 disabled (v6Exit=1), IPv4 readable with only non-default/unreachable routes -> not a VPN.
  const f1 = fixture(t, {
    interfaces: [['wlan0', '0x1003'], ['oplus_sla', '0x1091', '0x1001']],
    paused: false,
    ip: { v4: '172.30.208.0/24 dev oplus_sla scope link\nunreachable default dev oplus_sla', v6Exit: 1 },
  });
  assert.equal(f1.run('detect').stdout.trim(), 'absent');

  // Explicit iproute2 `unicast default` still triggers VPN bypass.
  const f2 = fixture(t, {
    interfaces: [['wlan0', '0x1003'], ['sing-tun', '0x1091', '0x1001']],
    paused: false,
    ip: { v4: 'unicast default dev sing-tun table 2024 scope link', v6Exit: 1 },
  });
  assert.equal(f2.run('detect').stdout.trim(), 'active');
});

test('apply_redirect and set_takeover resync SNI block, TPROXY exclusions, and bypass stale pause during restore', () => {
  const src = readFileSync(fileURLToPath(helper), 'utf8');
  const applySlice = src.slice(src.indexOf('apply_redirect() {'), src.indexOf('\nstart_guard() {'));
  assert.match(applySlice, /ABP_RESTORING_REDIRECT=1 "\$BB" sh "\$FIREWALL" enable/);
  assert.match(applySlice, /sync_sni_block/);
  assert.match(applySlice, /sync_tproxy_exclusions/);

  const takeoverSlice = src.slice(src.indexOf('set_takeover() {'), src.indexOf('\n# Scope changes'));
  assert.match(takeoverSlice, /ABP_RESTORING_REDIRECT=1 "\$BB" sh "\$FIREWALL" enable/);
  assert.match(takeoverSlice, /sync_sni_block/);
  assert.match(takeoverSlice, /sync_tproxy_exclusions/);

  const watchSlice = src.slice(src.indexOf('watch() {'), src.indexOf('\nset_mode() {'));
  assert.match(watchSlice, /apply_redirect heal/);
});
