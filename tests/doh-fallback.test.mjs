import test from 'node:test';
import assert from 'node:assert/strict';
import {
  readFileSync,
  writeFileSync,
  chmodSync,
  mkdtempSync,
  mkdirSync,
  rmSync,
  copyFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const settingsConf = readFileSync(new URL('../settings.conf', import.meta.url), 'utf8');
const iptablesSource = readFileSync(new URL('../scripts/iptables.sh', import.meta.url), 'utf8');
const bindhostsSource = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const webuiJobSource = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
const configBackupSource = readFileSync(new URL('../scripts/config-backup.sh', import.meta.url), 'utf8');
const diagExportSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');

const EXPECTED_DOH_IPV4 = [
  '223.5.5.5',
  '223.6.6.6',
  '1.12.12.12',
  '120.53.53.53',
  '1.1.1.1',
  '1.0.0.1',
  '8.8.8.8',
  '8.8.4.4',
  '9.9.9.9',
  '149.112.112.112',
];

const EXPECTED_DOH_IPV6 = [
  '2400:3200::1',
  '2400:3200:baba::1',
  '2402:4e00::',
  '2402:4e00:1::',
  '2606:4700:4700::1111',
  '2606:4700:4700::1001',
  '2001:4860:4860::8888',
  '2001:4860:4860::8844',
  '2620:fe::fe',
  '2620:fe::9',
];

const iptablesMock = [
  '#!/usr/bin/env node',
  "const fs = require('node:fs');",
  "const file = process.env.FIREWALL_TEST_STATE;",
  "const data = JSON.parse(fs.readFileSync(file, 'utf8'));",
  "const ipv6 = /[\\\\/]ip6tables$/.test(process.argv[1]);",
  "let args = process.argv.slice(2);",
  "if (args[0] === '-w') args = args.slice(2);",
  "let table = 'filter';",
  "if (args[0] === '-t') { table = args[1]; args = args.slice(2); }",
  "const action = args.shift(), chain = args.shift();",
  "const key = (ipv6 ? 'ip6:' : '') + table + ':' + chain;",
  "const rule = args.join(' ');",
  "const ok = () => { fs.writeFileSync(file, JSON.stringify(data)); process.exit(0); };",
  "const fail = () => process.exit(1);",
  "if (action === '-N') { if (data[key]) fail(); data[key] = []; ok(); }",
  "if (action === '-L') { if (!data[key]) fail(); ok(); }",
  "if (action === '-S') {",
  "  if (!data[key]) fail();",
  "  console.log('-P ' + chain + ' ACCEPT\\n' + data[key].map(r => '-A ' + chain + ' ' + r).join('\\n'));",
  "  ok();",
  "}",
  "if (action === '-F') { if (!data[key]) fail(); data[key] = []; ok(); }",
  "if (action === '-X') {",
  "  if (!data[key]) fail();",
  "  const sameFamily = k => k.startsWith('ip6:') === ipv6;",
  "  if (Object.keys(data).filter(sameFamily).some(k => data[k].some(line => ['-j ', '-g ', '--jump ', '--goto '].some(flag => line === flag + chain || line.endsWith(' ' + flag + chain))))) fail();",
  "  delete data[key]; ok();",
  "}",
  "if (action === '-A' || action === '-I') {",
  "  if (!data[key]) fail();",
  "  if (process.env.FAIL_DOH_RULE === 'ipv4' && !ipv6 && chain === 'ADGUARD_BLOCK_DOH' && rule.includes('--dport 443')) fail();",
  "  if (process.env.FAIL_DOH_RULE === 'ipv6' && ipv6 && chain === 'ADGUARD_BLOCK_DOH' && rule.includes('--dport 443')) fail();",
  "  if (process.env.FAIL_IPV6_BLOCK === '1' && ipv6 && chain === 'ADGUARD_BLOCK_DNS' && rule.includes('--dport 53')) fail();",
  "  if (action === '-A') data[key].push(rule); else data[key].unshift(rule);",
  "  ok();",
  "}",
  "if (action === '-D') {",
  "  if (!data[key]) fail();",
  "  const i = data[key].indexOf(rule); if (i < 0) fail();",
  "  data[key].splice(i, 1); ok();",
  "}",
  "fail();",
].join('\n') + '\n';

function firewallFixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-doh-fw-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const initialState = {
    'nat:OUTPUT': [], 'nat:PREROUTING': [],
    'filter:OUTPUT': [], 'filter:PREROUTING': [],
    'mangle:OUTPUT': [], 'mangle:PREROUTING': [],
    'ip6:nat:OUTPUT': [], 'ip6:filter:OUTPUT': [],
    'ip6:nat:PREROUTING': [], 'ip6:filter:PREROUTING': [],
  };
  const stateFile = path.join(dir, 'firewall.json');
  writeFileSync(stateFile, JSON.stringify(initialState));
  const ipt = path.join(dir, 'iptables');
  writeFileSync(ipt, iptablesMock);
  chmodSync(ipt, 0o755);
  const ip6 = path.join(dir, 'ip6tables');
  copyFileSync(ipt, ip6);
  chmodSync(ip6, 0o755);
  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\nexec "$@"\n');
  chmodSync(busybox, 0o755);
  const stateDir = path.join(dir, 'state');
  mkdirSync(stateDir, { recursive: true });
  const excluded = path.join(dir, 'app-exclusions.txt');
  const helper = path.join(dir, 'app-filter');
  writeFileSync(helper, '#!/bin/sh\nprintf "%s" "$TEST_APP_UIDS"\n');
  chmodSync(helper, 0o755);

  const wrapper = path.join(dir, 'run-iptables.sh');
  writeFileSync(wrapper, [
    '#!/usr/bin/env bash',
    'adg_user=root',
    'adg_group=net_raw',
    'redir_port=5591',
    'enable_ipv6_dns=${TEST_ENABLE_IPV6_DNS:-false}',
    'block_ipv6_dns=${TEST_BLOCK_IPV6_DNS:-false}',
    'block_dot_853=${TEST_BLOCK_DOT_853:-off}',
    'block_httpdns=${TEST_BLOCK_HTTPDNS:-off}',
    '[ "${TEST_UNSET_BLOCK_DOH:-0}" = 1 ] || block_doh=${TEST_BLOCK_DOH:-off}',
    'per_app_tproxy=off',
    'ignore_dest_list=""',
    'ignore_src_list=""',
    'log() { :; }',
    iptablesSource.replace(/^#![^\n]*\n/, '')
      .replace(/^\. \/data\/adb\/adblockpro\/(?:settings\.conf|scripts\/base\.sh)\r?$/gm, ''),
  ].join('\n'));

  function run(command, extraEnv = {}) {
    return spawnSync('bash', [shellPath(wrapper), command], {
      encoding: 'utf8',
      env: {
        ...process.env,
        PATH: dir + path.delimiter + process.env.PATH,
        FIREWALL_TEST_STATE: stateFile,
        BB: shellPath(busybox),
        ABP_APP_FILTER: shellPath(helper),
        ABP_APP_EXCLUSIONS: shellPath(excluded),
        ABP_STATE_DIR: shellPath(stateDir),
        ...extraEnv,
      },
    });
  }

  return {
    run,
    read: () => JSON.parse(readFileSync(stateFile, 'utf8')),
    vpn: mode => writeFileSync(path.join(stateDir, 'vpn-compat-state'), mode + '\n'),
    vpnCompat: mode => writeFileSync(path.join(stateDir, 'vpn-compat'), mode + '\n'),
    exclude: () => writeFileSync(excluded, '0:com.example.excluded\n'),
  };
}

function bindhostsPolicyFixture(t, { settingsText = 'block_dot_853=off\nredir_port=5591\n', running = false } = {}) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-doh-bh-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const modDir = path.join(dir, 'mod');
  const aghDir = path.join(dir, 'agh');
  const stateDir = path.join(dir, 'state');
  mkdirSync(path.join(modDir, 'scripts'), { recursive: true });
  mkdirSync(path.join(aghDir, 'scripts'), { recursive: true });
  mkdirSync(path.join(aghDir, 'bin'), { recursive: true });
  mkdirSync(stateDir, { recursive: true });

  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\ncase "$1" in sh) shift; exec bash "$@" ;; *) exec "$@" ;; esac\n');
  chmodSync(busybox, 0o755);
  writeFileSync(path.join(modDir, 'scripts/compat.sh'), `BB="${shellPath(busybox)}"\n`);
  writeFileSync(path.join(modDir, 'module.prop'), 'version=v3-test\nversionCode=1\n');
  writeFileSync(path.join(aghDir, 'settings.conf'), settingsText);
  writeFileSync(path.join(aghDir, 'abp-dns.json'), JSON.stringify({
    version: 1,
    dns: {
      listen_udp: '127.0.0.1:5591',
      upstream_dns: ['223.5.5.5:53'],
      upstream_mode: 'load_balance',
      block_mode: 'ip',
      cache_size: 4096,
    },
    querylog: { enabled: false },
  }, null, 2) + '\n');

  const toolLog = path.join(dir, 'tool.log');
  writeFileSync(path.join(aghDir, 'scripts/tool.sh'),
    `#!/bin/bash\nprintf '%s\\n' "$1" >> '${shellPath(toolLog)}'\nexit 0\n`);
  chmodSync(path.join(aghDir, 'scripts/tool.sh'), 0o755);
  writeFileSync(path.join(aghDir, 'bin/abp-dns'),
    `#!/bin/bash\n[ "$1" = -check-config ] || exit 0\ngrep -Eq '"block_mode"[[:space:]]*:[[:space:]]*"(ip|nxdomain|refused)"' "$3"\n`);
  chmodSync(path.join(aghDir, 'bin/abp-dns'), 0o755);
  if (running) {
    writeFileSync(path.join(aghDir, 'bin/agh.pid'), '123\n');
  }

  const runningFlag = running ? '1' : '0';
  const patched = bindhostsSource
    .replace('AGH=/data/adb/adblockpro', `AGH=${shellPath(aghDir)}`)
    .replace('STATE=/data/adb/bindhosts_personal', `STATE=${shellPath(stateDir)}`)
    .replace(/is_our_process\(\) \{[\s\S]*?\n\}/, `is_our_process() { [ -n "$1" ] && [ "${runningFlag}" = 1 ]; }`);
  const bhPath = path.join(modDir, 'bindhosts.sh');
  writeFileSync(bhPath, patched);
  chmodSync(bhPath, 0o755);

  return {
    run: (...args) => spawnSync('bash', [shellPath(bhPath), ...args], {
      encoding: 'utf8',
      env: { ...process.env, ABP_ASH_REEXEC: '1', ABP_UPDATE_LOCKED: '1' },
    }),
    readSettings: () => readFileSync(path.join(aghDir, 'settings.conf'), 'utf8'),
    readJson: () => JSON.parse(readFileSync(path.join(aghDir, 'abp-dns.json'), 'utf8')),
    toolCalls: () => {
      try { return readFileSync(toolLog, 'utf8').trim().split(/\r?\n/).filter(Boolean); }
      catch { return []; }
    },
  };
}

test('iptables.sh does not install ADGUARD_BLOCK_DOH when block_doh is off or unset', t => {
  const f = firewallFixture(t);
  for (const env of [{}, { TEST_UNSET_BLOCK_DOH: '1' }]) {
    const res = f.run('enable', env);
    assert.equal(res.status, 0, res.stderr);
    const state = f.read();
    assert.deepEqual(state['filter:OUTPUT'], []);
    assert.equal(state['filter:ADGUARD_BLOCK_DOH'], undefined);
    assert.deepEqual(state['ip6:filter:OUTPUT'], []);
    assert.equal(state['ip6:filter:ADGUARD_BLOCK_DOH'], undefined);
    assert.equal(state['nat:OUTPUT'].filter(x => x === '-j ADGUARD_REDIRECT_DNS').length, 1);
  }
});

test('iptables.sh installs ADGUARD_BLOCK_DOH on IPv4/IPv6 TCP+UDP 443 REJECT only, exempting abp-dns and excluded UIDs first', t => {
  const f = firewallFixture(t);
  f.exclude();
  const res = f.run('enable', { TEST_BLOCK_DOH: 'on', TEST_APP_UIDS: '10123\n' });
  assert.equal(res.status, 0, res.stderr);
  const state = f.read();
  assert.deepEqual(state['filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOH']);
  assert.deepEqual(state['ip6:filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOH']);

  const chain = state['filter:ADGUARD_BLOCK_DOH'];
  assert.ok(Array.isArray(chain));
  assert.equal(chain[0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
  assert.equal(chain[1], '-m owner --uid-owner 10123 -j RETURN');
  for (const ip of EXPECTED_DOH_IPV4) {
    assert.ok(
      chain.includes(`-d ${ip} -p tcp --dport 443 -j REJECT --reject-with tcp-reset`),
      `missing IPv4 TCP 443 tcp-reset for ${ip}`,
    );
    assert.ok(
      chain.includes(`-d ${ip} -p udp --dport 443 -j REJECT --reject-with icmp-port-unreachable`),
      `missing IPv4 UDP 443 icmp-port-unreachable for ${ip}`,
    );
  }

  const chain6 = state['ip6:filter:ADGUARD_BLOCK_DOH'];
  assert.ok(Array.isArray(chain6));
  assert.equal(chain6[0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
  assert.equal(chain6[1], '-m owner --uid-owner 10123 -j RETURN');
  for (const ip of EXPECTED_DOH_IPV6) {
    assert.ok(
      chain6.includes(`-d ${ip} -p tcp --dport 443 -j REJECT --reject-with tcp-reset`),
      `missing IPv6 TCP 443 tcp-reset for ${ip}`,
    );
    assert.ok(
      chain6.includes(`-d ${ip} -p udp --dport 443 -j REJECT --reject-with icmp6-port-unreachable`),
      `missing IPv6 UDP 443 icmp6-port-unreachable for ${ip}`,
    );
  }

  // Never touch port 80 or port 53, and never use DROP.
  for (const rule of [...chain, ...chain6]) {
    assert.equal(/--dport (80|53)\b/.test(rule), false, `unexpected port 80/53 rule: ${rule}`);
    assert.equal(/-j DROP\b/.test(rule), false, `DROP is forbidden: ${rule}`);
  }
  const rejectRules = chain.filter(rule => rule.includes('-j REJECT'));
  assert.equal(rejectRules.length, EXPECTED_DOH_IPV4.length * 2);
  const rejectRules6 = chain6.filter(rule => rule.includes('-j REJECT'));
  assert.equal(rejectRules6.length, EXPECTED_DOH_IPV6.length * 2);
  for (const rule of [...rejectRules, ...rejectRules6]) {
    assert.match(rule, /--dport 443\b/);
  }

  // Repeated enable stays idempotent without duplicating OUTPUT jumps.
  assert.equal(f.run('enable', { TEST_BLOCK_DOH: 'on', TEST_APP_UIDS: '10123\n' }).status, 0);
  assert.deepEqual(f.read()['filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOH']);
  assert.deepEqual(f.read()['ip6:filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOH']);

  // disable cleans up jump and chain completely across both IPv4 and IPv6.
  assert.equal(f.run('disable').status, 0);
  assert.deepEqual(f.read()['filter:OUTPUT'], []);
  assert.equal(f.read()['filter:ADGUARD_BLOCK_DOH'], undefined);
  assert.deepEqual(f.read()['ip6:filter:OUTPUT'], []);
  assert.equal(f.read()['ip6:filter:ADGUARD_BLOCK_DOH'], undefined);
});

for (const vpnMode of ['vpn', 'netproxy_tun', 'netproxy_ebpf']) {
  test(`iptables.sh suppresses and removes ADGUARD_BLOCK_DOH while ${vpnMode} is active`, t => {
    const f = firewallFixture(t);
    assert.equal(f.run('enable', { TEST_BLOCK_DOH: 'on' }).status, 0);
    assert.deepEqual(f.read()['filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOH']);
    assert.deepEqual(f.read()['ip6:filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOH']);
    f.vpn(vpnMode);
    assert.equal(f.run('enable', { TEST_BLOCK_DOH: 'on' }).status, 0);
    assert.deepEqual(f.read()['filter:OUTPUT'], []);
    assert.equal(f.read()['filter:ADGUARD_BLOCK_DOH'], undefined);
    assert.deepEqual(f.read()['ip6:filter:OUTPUT'], []);
    assert.equal(f.read()['ip6:filter:ADGUARD_BLOCK_DOH'], undefined);
  });
}

test('iptables.sh rolls back ADGUARD_BLOCK_DOH cleanly on IPv4/IPv6 rule failure and full enable rollback', t => {
  const f = firewallFixture(t);
  for (const failFamily of ['ipv4', 'ipv6']) {
    const res = f.run('enable', { TEST_BLOCK_DOH: 'on', FAIL_DOH_RULE: failFamily });
    assert.equal(res.status, 0, res.stderr);
    const state = f.read();
    assert.deepEqual(state['filter:OUTPUT'], []);
    assert.equal(state['filter:ADGUARD_BLOCK_DOH'], undefined);
    assert.deepEqual(state['ip6:filter:OUTPUT'], []);
    assert.equal(state['ip6:filter:ADGUARD_BLOCK_DOH'], undefined);
    assert.equal(state['nat:OUTPUT'].filter(x => x === '-j ADGUARD_REDIRECT_DNS').length, 1);
  }

  // Pre-existing ADGUARD_BLOCK_DOH is also removed when rollback_failed_enable runs.
  assert.equal(f.run('enable', { TEST_BLOCK_DOH: 'on' }).status, 0);
  assert.deepEqual(f.read()['filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOH']);
  const failEnable = f.run('enable', {
    TEST_BLOCK_DOH: 'on',
    TEST_ENABLE_IPV6_DNS: 'true',
    TEST_BLOCK_IPV6_DNS: 'true',
    FAIL_IPV6_BLOCK: '1',
  });
  assert.notEqual(failEnable.status, 0);
  const rolledBack = f.read();
  assert.deepEqual(rolledBack['filter:OUTPUT'], []);
  assert.equal(rolledBack['filter:ADGUARD_BLOCK_DOH'], undefined);
  assert.deepEqual(rolledBack['ip6:filter:OUTPUT'], []);
  assert.equal(rolledBack['ip6:filter:ADGUARD_BLOCK_DOH'], undefined);
});

test('iptables.sh ignores stale vpn-compat-state when vpn-compat=off and reports orphaned DoH chain in status', t => {
  const f = firewallFixture(t);
  f.vpn('vpn');
  f.vpnCompat('off');
  const res = f.run('enable', { TEST_BLOCK_DOH: 'on' });
  assert.equal(res.status, 0, res.stderr);
  assert.deepEqual(f.read()['filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOH']);
  const st = f.run('status');
  assert.equal(st.status, 0, st.stderr);
  assert.equal(st.stdout.trim(), 'present');
});

test('bindhosts.sh --dns-policy-info / --dns-policy preserves 4/5-arg callers and supports 6-arg block_doh', t => {
  const f = bindhostsPolicyFixture(t, { running: true });
  let info = f.run('--dns-policy-info');
  assert.equal(info.status, 0, info.stderr);
  assert.match(info.stdout, /^block_doh=off$/m);

  // 6-argument payload enables block_doh and restarts running core (refreshing firewall).
  let r = f.run('--dns-policy', 'ip:on:off:off:off:on');
  assert.equal(r.status, 0, r.stderr);
  assert.match(f.readSettings(), /^block_doh=on$/m);
  assert.deepEqual(f.toolCalls(), ['stop', 'start']);
  info = f.run('--dns-policy-info');
  assert.match(info.stdout, /^block_doh=on$/m);

  // Legacy 5-argument payload updates aaaa_policy without wiping existing block_doh=on.
  r = f.run('--dns-policy', 'nxdomain:on:off:off:nodata_all');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.readJson().dns.aaaa_policy, 'nodata_all');
  assert.match(f.readSettings(), /^block_doh=on$/m);

  // Legacy 4-argument payload preserves both aaaa_policy and block_doh.
  r = f.run('--dns-policy', 'refused:off:on:on');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.readJson().dns.block_mode, 'refused');
  assert.equal(f.readJson().dns.aaaa_policy, 'nodata_all');
  assert.match(f.readSettings(), /^block_dot_853=on$/m);
  assert.match(f.readSettings(), /^block_doh=on$/m);

  // 6-argument payload can switch block_doh back off.
  r = f.run('--dns-policy', 'ip:on:off:off:off:off');
  assert.equal(r.status, 0, r.stderr);
  assert.match(f.readSettings(), /^block_doh=off$/m);

  // Invalid 6th argument fails closed without mutating files.
  const beforeSettings = f.readSettings();
  const bad = f.run('--dns-policy', 'ip:on:off:off:off:bogus');
  assert.notEqual(bad.status, 0);
  assert.equal(f.readSettings(), beforeSettings);
});

test('webui-job.sh whitelists 4/5/6-field --dns-policy payloads and rejects invalid 6th values', t => {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-doh-job-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const modDir = path.join(dir, 'mod');
  const jobsDir = path.join(dir, 'jobs');
  mkdirSync(path.join(modDir, 'scripts'), { recursive: true });
  mkdirSync(jobsDir, { recursive: true });
  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\ncase "$1" in nohup) exit 0 ;; sh) shift; exec bash "$@" ;; *) exec "$@" ;; esac\n');
  chmodSync(busybox, 0o755);
  writeFileSync(path.join(modDir, 'scripts/compat.sh'), `BB="${shellPath(busybox)}"\nabp_mkdir_p() { mkdir -p "$@"; }\n`);
  const jobScript = path.join(modDir, 'webui-job.sh');
  writeFileSync(jobScript, webuiJobSource.replace('DIR=/data/adb/bindhosts_personal/webui-jobs', `DIR=${shellPath(jobsDir)}`));
  chmodSync(jobScript, 0o755);

  const runJob = (...args) => spawnSync('bash', [shellPath(jobScript), ...args], {
    encoding: 'utf8',
    env: { ...process.env, ABP_ASH_REEXEC: '1' },
  });

  for (const [id, payload] of [
    ['2001', 'ip:on:off:on'],
    ['2002', 'ip:on:off:on:nodata_all'],
    ['2003', 'ip:on:off:on:off:on'],
    ['2004', 'refused:off:on:off:nodata_all:off'],
  ]) {
    const res = runJob('start', id, '--dns-policy', payload);
    assert.equal(res.status, 0, `expected ${payload} accepted: ${res.stderr}`);
    assert.match(res.stdout, /started/);
  }

  for (const action of ['start', 'worker', 'execute']) {
    for (const bad of ['ip:on:off:on:off:maybe', 'ip:on:off:on:off:on:extra', 'ip:on:off:on:extra:on']) {
      const res = runJob(action, '2099', '--dns-policy', bad);
      assert.notEqual(res.status, 0, `${action} must reject ${bad}`);
    }
  }
});

test('config-backup.sh validates block_doh=(on|off) and diag-export.sh emits allowlisted block_doh and summary states', t => {
  assert.match(configBackupSource, /\^block_doh=\(on\|off\)\$/);
  assert.match(diagExportSource, /block_dot_853 notice_enabled redir_port block_httpdns block_doh/);

  const dir = mkdtempSync(path.join(tmpdir(), 'abp-doh-backup-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const fnMatch = configBackupSource.match(/validate_runtime_settings\(\) \{[\s\S]*?\n\}/);
  assert.ok(fnMatch, 'validate_runtime_settings function must exist');
  const validator = path.join(dir, 'validate.sh');
  writeFileSync(validator, `#!/bin/sh\nBB=busybox\n${fnMatch[0].replaceAll('"$BB" awk', 'awk')}\nvalidate_runtime_settings "$1"\n`);
  chmodSync(validator, 0o755);

  const validOn = path.join(dir, 'on.conf');
  writeFileSync(validOn, settingsConf + '\nblock_doh=on\n');
  const rOn = spawnSync('sh', [shellPath(validator), shellPath(validOn)], { encoding: 'utf8' });
  assert.equal(rOn.status, 0, rOn.stderr);
  assert.match(rOn.stdout, /^block_doh=on$/m);

  const validOff = path.join(dir, 'off.conf');
  writeFileSync(validOff, settingsConf + '\nblock_doh=off\n');
  const rOff = spawnSync('sh', [shellPath(validator), shellPath(validOff)], { encoding: 'utf8' });
  assert.equal(rOff.status, 0, rOff.stderr);
  assert.match(rOff.stdout, /^block_doh=off$/m);

  const invalid = path.join(dir, 'bad.conf');
  writeFileSync(invalid, settingsConf + '\nblock_doh=true\n');
  const rBad = spawnSync('sh', [shellPath(validator), shellPath(invalid)], { encoding: 'utf8' });
  assert.notEqual(rBad.status, 0);

  // Verify diag-export.sh --summary distinguishes off_default, on, off, and unknown.
  const f = rootFixture(t);
  f.addBusybox('Magisk');
  const d = f.dir;
  for (const p of ['scripts', 'tmp', 'out', 'proc', 'state', 'bin']) {
    mkdirSync(path.join(d, p), { recursive: true });
  }
  const diagPath = path.join(d, 'scripts', 'diag-export.sh');
  writeFileSync(diagPath, diagExportSource);
  writeFileSync(path.join(d, 'module.prop'), 'id=bindhosts_personal\nversion=v0.15.3\nversionCode=68\n');
  const runSummary = (settingsBody) => {
    writeFileSync(path.join(d, 'settings.conf'), settingsBody);
    return spawnSync('bash', [shellPath(diagPath), '--summary'], {
      encoding: 'utf8',
      timeout: 60000,
      env: {
        ...f.env('Magisk'),
        ABP_AGH_DIR: shellPath(d),
        ABP_DIAG_TMP_DIR: shellPath(path.join(d, 'tmp')),
        ABP_DIAG_OUT_DIR: shellPath(path.join(d, 'out')),
        ABP_DIAG_ARCHIVER: 'tar',
        ABP_DIAG_NOW: '20261224-081620',
        ABP_PROC_ROOT: shellPath(path.join(d, 'proc')),
        ABP_SETTINGS_FILE: shellPath(path.join(d, 'settings.conf')),
        ABP_STATE_DIR: shellPath(path.join(d, 'state')),
        ABP_MODULE_PROP: shellPath(path.join(d, 'module.prop')),
      },
    });
  };

  const sDefault = runSummary('enable_iptables=true\n');
  assert.equal(sDefault.status, 0, sDefault.stderr);
  assert.match(sDefault.stdout, /^dns_policy_block_doh=off_default$/m);

  const sOn = runSummary('enable_iptables=true\nblock_doh=on\n');
  assert.equal(sOn.status, 0, sOn.stderr);
  assert.match(sOn.stdout, /^dns_policy_block_doh=on$/m);
  assert.match(sOn.stdout, /^block_doh=on$/m);

  const sOff = runSummary('enable_iptables=true\nblock_doh=off\n');
  assert.equal(sOff.status, 0, sOff.stderr);
  assert.match(sOff.stdout, /^dns_policy_block_doh=off$/m);

  const sUnknown = runSummary('enable_iptables=true\nblock_doh=bogus\n');
  assert.equal(sUnknown.status, 0, sUnknown.stderr);
  assert.match(sUnknown.stdout, /^dns_policy_block_doh=unknown$/m);
});
