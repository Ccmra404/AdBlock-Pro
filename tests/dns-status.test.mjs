import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, readFileSync, writeFileSync, chmodSync, renameSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

function statusFixture(t, { takeover = 'on', vpnCompat = 'off', vpnState = '', listener = true, redirect = true, running = true, api = true, firewallOutput, firewallExit, networkDiagnostics = false, filtering = '{"enabled":true,"filters":[]}', appliedSources = '', cacheEntries = null, privateDns = null, settingsPutFails = false } = {}) {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const runtime = path.join(root.dir, 'runtime'), state = path.join(root.dir, 'state'), proc = path.join(root.dir, 'proc');
  for (const dir of [path.join(runtime, 'bin'), path.join(runtime, 'scripts'), state, path.join(proc, 'net'), path.join(proc, '1234')]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(runtime, 'bin/agh.pid'), '1234\n');
  writeFileSync(path.join(runtime, 'admin.auth'), 'fixture-only\n');
  writeFileSync(path.join(proc, '1234/cmdline'), shellPath(runtime) + '/bin/abp-dns\0');
  writeFileSync(path.join(proc, '1234/stat'), '1234 (abp-dns) S ' + Array(18).fill('0').join(' ') + ' 12345\n');
  writeFileSync(path.join(proc, '1234/status'), 'VmRSS: 0 kB\n');
  writeFileSync(path.join(proc, '1234/smaps_rollup'), 'Rss: 32768 kB\nPss: 25484 kB\n');
  writeFileSync(path.join(proc, 'net/udp'), 'header\n0: 0100007F:15D7 00000000:0000 07\n');
  writeFileSync(path.join(proc, 'net/tcp'), 'header\n' + (listener ? '0: 0100007F:15D7 00000000:0000 0A\n' : ''));
  writeFileSync(path.join(state, 'dns-takeover'), takeover + '\n');
  writeFileSync(path.join(state, 'vpn-compat'), vpnCompat + '\n');
  writeFileSync(path.join(state, 'vpn-compat-state'), vpnState ? vpnState + '\n' : '');
  if (appliedSources) writeFileSync(path.join(state, 'sources-applied.txt'), appliedSources);
  writeFileSync(path.join(state, 'engine-version'), 'fixture-engine\n');
  writeFileSync(path.join(root.dir, 'module.prop'), 'version=v0.13.0-rc.3\n');
  for (const file of ['memory.sh', 'footprint.sh']) writeFileSync(path.join(runtime, 'scripts', file), readFileSync(new URL('../scripts/' + file, import.meta.url), 'utf8'));
  writeFileSync(path.join(runtime, 'scripts/iptables.sh'), `#!/bin/sh\n[ "$1" = status-ipv4 ] || exit 2\nprintf '%s\\n' '${firewallOutput ?? (redirect ? 'present' : 'absent')}'\nexit ${firewallExit ?? (redirect ? 0 : 1)}\n`);
  const networkTrace = path.join(root.dir, 'network-queries');
  writeFileSync(networkTrace, '');
  if (networkDiagnostics) {
    writeFileSync(path.join(runtime, 'scripts/compat.sh'), readFileSync(root.compatFile, 'utf8'));
    writeFileSync(path.join(runtime, 'scripts/network-diagnostics.sh'), readFileSync(new URL('../scripts/network-diagnostics.sh', import.meta.url), 'utf8'));
    for (const command of ['settings', 'dumpsys']) {
      const mock = path.join(root.dir, command);
      writeFileSync(mock, `#!/bin/sh\nprintf '%s\\n' '${command}' >> '${shellPath(networkTrace)}'\nexit 1\n`);
      chmodSync(mock, 0o755);
    }
  }
  const privateDnsFile = path.join(root.dir, 'private-dns-mode');
  const settingsLog = path.join(root.dir, 'settings-calls');
  writeFileSync(settingsLog, '');
  if (privateDns !== null) {
    writeFileSync(privateDnsFile, privateDns ? privateDns + '\n' : 'null\n');
    writeFileSync(path.join(root.dir, 'settings'), [
      '#!/bin/sh',
      `printf '%s\\n' "$*" >> '${shellPath(settingsLog)}'`,
      'case "$1 $2 $3" in',
      `  'get global private_dns_mode') cat '${shellPath(privateDnsFile)}' 2>/dev/null; exit 0 ;;`,
      settingsPutFails
        ? "  'put global private_dns_mode') exit 1 ;;"
        : `  'put global private_dns_mode') printf '%s\\n' "$4" > '${shellPath(privateDnsFile)}'; exit 0 ;;`,
      'esac',
      'exit 1',
      '',
    ].join('\n'));
    chmodSync(path.join(root.dir, 'settings'), 0o755);
  }
  const curl = path.join(root.dir, 'curl');
  const requests = path.join(root.dir, 'requests');
  writeFileSync(curl, '#!/bin/sh\n' + (api ? '' : 'exit 1\n') + `printf '%s\\n' "$*" >> '${shellPath(requests)}'\n` + `case "$*" in */filtering/status*) printf '%s\\n' '${filtering}';; */api/v1/status*) printf '%s\\n' '${cacheEntries === null ? '{}' : JSON.stringify({ cache_entries: cacheEntries })}';; *) echo '{}';; esac\n`); chmodSync(curl, 0o755);
  const source = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8')
    .replaceAll('/data/adb/adblockpro', shellPath(runtime)).replaceAll('/data/adb/bindhosts_personal', shellPath(state))
    .replaceAll('/proc/', shellPath(proc) + '/');
  const script = path.join(root.dir, 'bindhosts.sh');
  writeFileSync(script, `kill() { return ${running ? 0 : 1}; }\niptables() { return ${redirect ? 0 : 1}; }\n` + source);
  function run(command = '--status', ...args) {
    const result = spawnSync('bash', [shellPath(script), command, ...args], { timeout: 15000, encoding: 'utf8', env: {
      ...root.env('Magisk'), PATH: root.dir + path.delimiter + process.env.PATH,
      CURL: shellPath(curl), ABP_AGH_DIR: shellPath(runtime), ABP_STATE_DIR: shellPath(state), ABP_PROC_DIR: shellPath(proc),
    } });
    assert.equal(result.status, 0, result.stderr);
    return Object.fromEntries(result.stdout.trim().split(/\n| (?=blocked=|mode=)/).map(row => {
      const index = row.indexOf('='); return [row.slice(0, index), row.slice(index + 1)];
    }));
  }
  run.spawn = (command, ...args) => spawnSync('bash', [shellPath(script), command, ...args], { timeout: 15000, encoding: 'utf8', env: {
    ...root.env('Magisk'), PATH: root.dir + path.delimiter + process.env.PATH,
    CURL: shellPath(curl), ABP_AGH_DIR: shellPath(runtime), ABP_STATE_DIR: shellPath(state), ABP_PROC_DIR: shellPath(proc),
  } });
  run.settingsCalls = () => readFileSync(settingsLog, 'utf8');
  run.requests = () => readFileSync(requests, 'utf8');
  run.networkQueries = () => readFileSync(networkTrace, 'utf8');
  run.replaceCore = version => {
    const replacement = path.join(runtime, 'bin/abp-dns.new');
    writeFileSync(replacement, `#!/bin/sh\necho 'abp-dns ${version}'\n`);
    chmodSync(replacement, 0o755);
    renameSync(replacement, path.join(runtime, 'bin/abp-dns'));
  };
  return run;
}

test('status reports upstream cache entries and degrades safely when the native API is unavailable', t => {
  assert.equal(statusFixture(t, { cacheEntries: 42 })().dns_cache_entries, '42');
  assert.equal(statusFixture(t, { api: false })().dns_cache_entries, '0');
  assert.equal(statusFixture(t, { running: false })().dns_cache_entries, '0');
});

test('clear-cache posts to the local control endpoint without a proxy', t => {
  const run = statusFixture(t);
  run('--clear-cache');
  assert.match(run.requests(), /--noproxy ['"]?\*['"]?[\s\S]*--basic[\s\S]*--user[\s\S]*-X POST[\s\S]*\/control\/cache_clear/);});

test('status updates its core version after the native updater replaces the binary', t => {
  const run = statusFixture(t);
  run.replaceCore('0.1.0');
  assert.match(run().module, /AdBlockPro DNS 0\.1\.0$/);
  run.replaceCore('0.1.1');
  assert.match(run().module, /AdBlockPro DNS 0\.1\.1$/);
});

test('network probes run only on explicit diagnosis and failed probes remain unknown', t => {
  const run = statusFixture(t, { networkDiagnostics: true });
  // Status may read the local Private DNS preference, but must not probe
  // networks or dump other system state on every poll.
  run();
  assert.equal(run.networkQueries().replace(/settings\n/g, ''), '');
  const diagnosis = run('--diagnose');
  assert.equal(diagnosis.diag_private_dns, 'unknown');
  assert.equal(diagnosis.diag_global_http_proxy, 'unknown');
  assert.equal(diagnosis.diag_vpn, 'unknown');
  assert.equal(diagnosis.diag_ipv6_mode, 'unknown');
  assert.match(run.networkQueries(), /settings/);
  assert.match(run.networkQueries(), /dumpsys/);
});

test('status exposes module-applied source URLs for separating native subscriptions', t => {
  const run = statusFixture(t, { appliedSources: 'https://old.example/list.txt\nshared\nhttps://private.example/feed?token=fixture\n' });
  assert.equal(run().module_source_urls, 'https://old.example/list.txt|shared|https://private.example/feed?token=fixture');
});

for (const [stored, expected] of [['off', 'off'], ['opportunistic', 'opportunistic'], ['hostname', 'hostname'],
  ['private.example', 'hostname'], ['', 'unknown']]) {
  test('status reports the system private DNS mode: ' + JSON.stringify(stored), t => {
    const run = statusFixture(t, { privateDns: stored });
    assert.equal(run().private_dns_mode, expected);
    assert.match(run.settingsCalls(), /get global private_dns_mode/);
  });
}

test('status keeps the private DNS mode unknown without a settings command', t => {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const runtime = path.join(root.dir, 'runtime'), state = path.join(root.dir, 'state'), proc = path.join(root.dir, 'proc');
  for (const dir of [path.join(runtime, 'scripts'), state, path.join(proc, 'net')]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(root.dir, 'module.prop'), 'version=v0.15.0\n');
  for (const file of ['memory.sh', 'footprint.sh']) writeFileSync(path.join(runtime, 'scripts', file), readFileSync(new URL('../scripts/' + file, import.meta.url), 'utf8'));
  writeFileSync(path.join(runtime, 'scripts/iptables.sh'), '#!/bin/sh\necho absent\nexit 1\n');
  const curl = path.join(root.dir, 'curl');
  writeFileSync(curl, '#!/bin/sh\nexit 1\n'); chmodSync(curl, 0o755);
  const source = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8')
    .replaceAll('/data/adb/adblockpro', shellPath(runtime)).replaceAll('/data/adb/bindhosts_personal', shellPath(state))
    .replaceAll('/proc/', shellPath(proc) + '/');
  const script = path.join(root.dir, 'bindhosts.sh');
  writeFileSync(script, 'kill() { return 1; }\n' + source);
  // A PATH without `settings` is the only way to prove the fallback.
  const result = spawnSync('bash', [shellPath(script), '--status'], { timeout: 15000, encoding: 'utf8', env: {
    ...root.env('Magisk'), PATH: '/usr/bin:/bin', CURL: shellPath(curl),
  } });
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /private_dns_mode=unknown\n/);
});

test('disable-private-dns turns the system setting off and verifies it', t => {
  const run = statusFixture(t, { privateDns: 'opportunistic' });
  const result = run.spawn('--disable-private-dns');
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /已关闭系统私人 DNS/);
  assert.match(run.settingsCalls(), /put global private_dns_mode off/);
  assert.equal(run().private_dns_mode, 'off');
});

test('disable-private-dns fails loudly when the write is rejected', t => {
  const run = statusFixture(t, { privateDns: 'hostname', settingsPutFails: true });
  const result = run.spawn('--disable-private-dns');
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /未能确认生效|失败/);
  assert.equal(run().private_dns_mode, 'hostname');
});

for (const [name, filtering, expected] of [
  ['enabled subscription and paused global filtering', '{"filters":[{"enabled":true}],"interval":24,"enabled":false}', 'false'],
  ['disabled subscription and enabled global filtering', '{"filters":[{"enabled":false}],"enabled":true,"interval":24}', 'true'],
  ['global key before subscriptions', '{"enabled":false,"filters":[{"enabled":true}],"interval":24}', 'false'],
  ['escaped text and multiline response', '{\n"filters":[{"name":"fake \\"enabled\\":true ] }","enabled":true}],\n"enabled" : false,"interval":24}', 'false'],
  ['missing global key', '{"filters":[{"enabled":true}],"interval":24}', 'unknown'],
  ['nonboolean global value', '{"filters":[{"enabled":true}],"enabled":null,"interval":24}', 'unknown'],
]) {
  test('filtering state reads only the top-level switch: ' + name, t => {
    assert.equal(statusFixture(t, { filtering })().filtering_enabled, expected);
  });
}

for (const [firewallOutput, firewallExit] of [['unknown', 2], ['', 1], ['absent', 2], ['present', 1]]) {
  for (const takeover of ['on', 'off']) test(`unreliable firewall query stays unknown: ${takeover}/${firewallOutput}/${firewallExit}`, t => {
    const run = statusFixture(t, { takeover, redirect: false, firewallOutput, firewallExit });
    const status = run();
    assert.equal(status.dns_redirect, 'unknown');
    assert.equal(status.dns_health, 'takeover_state_unknown');
    assert.equal(status.state, 'degraded');
    const diag = run('--diagnose');
    assert.equal(diag.diag_dns_redirect, 'unknown');
    assert.equal(diag.diag_dns_health, 'takeover_state_unknown');
  });
}

test('changing update interval preserves paused filtering despite enabled subscriptions', t => {
  const run = statusFixture(t, { filtering: '{"filters":[{"enabled":true}],"interval":24,"enabled":false}' });
  run('--set-auto-update', 'off');
  assert.match(run.requests(), /--data-binary \{"enabled":false,"interval":0\}/);
});

for (const [title, options, health, state] of [
  ['active takeover', {}, 'active', 'active'],
  ['user disabled takeover', { takeover: 'off', redirect: false }, 'takeover_off', 'bypassed'],
  ['redirect left after takeover disabled', { takeover: 'off' }, 'takeover_cleanup_pending', 'degraded'],
  ['unreadable management API', { api: false }, 'api_failed', 'degraded'],
  ['missing TCP listener even when takeover off', { listener: false, takeover: 'off', redirect: false }, 'listener_failed', 'degraded'],
  ['failed firewall takeover', { redirect: false }, 'takeover_failed', 'degraded'],
  ['VPN TUN pause', { vpnCompat: 'on', vpnState: 'vpn', redirect: false }, 'vpn_paused', 'bypassed'],
  ['unknown VPN state pause', { vpnCompat: 'on', vpnState: 'unknown', redirect: false }, 'vpn_state_unknown', 'bypassed'],
  ['waiting to resume after VPN', { vpnCompat: 'on', vpnState: 'resume_wait', redirect: false }, 'vpn_resume_wait', 'bypassed'],
  ['VPN pause with redirect still present', { vpnCompat: 'on', vpnState: 'vpn', redirect: true }, 'vpn_compat_error', 'degraded'],
  ['unknown saved preference', { takeover: '' }, 'takeover_unknown', 'degraded'],
  ['stopped core', { running: false }, 'stopped', 'paused'],
]) {
  test('status and diagnosis distinguish ' + title, t => {
    const run = statusFixture(t, options);
    const result = run();
    assert.equal(result.state, state);
    assert.equal(result.dns_health, health);
    assert.equal(result.dns_core_running, options.running === false ? '0' : '1');
    const diag = run('--diagnose');
    assert.equal(diag.diag_dns_health, health);
    assert.equal(diag.diag_service_state, state === 'active' ? 'ready' : state === 'paused' ? 'stopped' : state);
    if (options.running === false) assert.equal(diag.diag_mem_rss_kb, 'unavailable');
    else {
      assert.equal(diag.diag_mem_rss_kb, '32768');
      assert.equal(run().dns_rss_kb, '32768');
      assert.equal(run().dns_mem_source, 'rollup_sample');
    }
  });
}

test('status never inflates blocked count from cached filter files when core is stopped or API fails', t => {
  for (const options of [{ running: false }, { api: false }]) {
    const root = rootFixture(t); root.addBusybox('Magisk');
    const runtime = path.join(root.dir, 'runtime'), state = path.join(root.dir, 'state'), proc = path.join(root.dir, 'proc');
    for (const dir of [path.join(runtime, 'bin/data/filters'), path.join(runtime, 'scripts'), state, path.join(proc, 'net'), path.join(proc, '1234')]) mkdirSync(dir, { recursive: true });
    writeFileSync(path.join(runtime, 'bin/data/filters/stale.txt'), '||a.example^\n||b.example^\n||c.example^\n');
    writeFileSync(path.join(runtime, 'bin/agh.pid'), '1234\n');
    writeFileSync(path.join(runtime, 'admin.auth'), 'fixture-only\n');
    writeFileSync(path.join(proc, '1234/cmdline'), shellPath(runtime) + '/bin/abp-dns\0');
    writeFileSync(path.join(proc, '1234/stat'), '1234 (abp-dns) S ' + Array(18).fill('0').join(' ') + ' 12345\n');
    writeFileSync(path.join(proc, '1234/status'), 'VmRSS: 0 kB\n');
    writeFileSync(path.join(proc, 'net/udp'), 'header\n0: 0100007F:15D7 00000000:0000 07\n');
    writeFileSync(path.join(proc, 'net/tcp'), 'header\n0: 0100007F:15D7 00000000:0000 0A\n');
    writeFileSync(path.join(state, 'dns-takeover'), 'on\n');
    writeFileSync(path.join(state, 'engine-version'), 'fixture-engine\n');
    writeFileSync(path.join(root.dir, 'module.prop'), 'version=v0.14.9\n');
    for (const file of ['memory.sh', 'footprint.sh']) writeFileSync(path.join(runtime, 'scripts', file), readFileSync(new URL('../scripts/' + file, import.meta.url), 'utf8'));
    writeFileSync(path.join(runtime, 'scripts/iptables.sh'), '#!/bin/sh\necho absent\nexit 1\n');
    const curl = path.join(root.dir, 'curl');
    writeFileSync(curl, '#!/bin/sh\nexit 1\n'); chmodSync(curl, 0o755);
    const source = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8')
      .replaceAll('/data/adb/adblockpro', shellPath(runtime)).replaceAll('/data/adb/bindhosts_personal', shellPath(state))
      .replaceAll('/proc/', shellPath(proc) + '/');
    const script = path.join(root.dir, 'bindhosts.sh');
    writeFileSync(script, `kill() { return ${options.running === false ? 1 : 0}; }\n` + source);
    const result = spawnSync('bash', [shellPath(script), '--status'], { timeout: 15000, encoding: 'utf8', env: {
      ...root.env('Magisk'), PATH: root.dir + path.delimiter + process.env.PATH, CURL: shellPath(curl),
    } });
    assert.equal(result.status, 0, result.stderr);
    assert.match(result.stdout, /blocked=0 /);
  }
});
