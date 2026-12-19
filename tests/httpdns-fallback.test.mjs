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
import { shellPath } from './shell-fixture.mjs';

const settingsConf = readFileSync(new URL('../settings.conf', import.meta.url), 'utf8');
const iptablesSource = readFileSync(new URL('../scripts/iptables.sh', import.meta.url), 'utf8');
const bindhostsSource = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const webuiConfigSource = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8');
const webuiJobSource = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
const configBackupSource = readFileSync(new URL('../scripts/config-backup.sh', import.meta.url), 'utf8');
const diagExportSource = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');

const EXPECTED_HTTPDNS_IPS = [
  '203.107.1.1',
  '203.107.1.33',
  '203.107.1.34',
  '203.107.1.97',
  '119.29.29.29',
  '119.29.29.98',
  '119.29.29.99',
  '43.132.43.43',
  '43.132.55.55',
  '180.76.76.200',
  '180.184.1.1',
  '180.184.2.2',
];

const EXPECTED_HTTPDNS_IPV6 = [
  '2400:3200::1',
  '2400:3200:baba::1',
  '2402:4e00::',
  '2402:4e00:1::',
  '2400:da00::6666',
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
  "  if (process.env.FAIL_HTTPDNS_RULE === '1' && chain === 'ADGUARD_BLOCK_HTTPDNS' && rule.includes('--dport 443')) fail();",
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
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-httpdns-fw-'));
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
    'enable_ipv6_dns=false',
    'block_ipv6_dns=false',
    'block_dot_853=${TEST_BLOCK_DOT_853:-off}',
    'block_httpdns=${TEST_BLOCK_HTTPDNS:-off}',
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

function bindhostsFixture(t, { settingsText = settingsConf, redirected = false } = {}) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-httpdns-bh-'));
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
  writeFileSync(path.join(aghDir, 'scripts/memory.sh'), '#!/bin/sh\nexit 0\n');
  chmodSync(path.join(aghDir, 'scripts/memory.sh'), 0o755);

  const iptLog = path.join(dir, 'iptables-calls.log');
  writeFileSync(path.join(aghDir, 'scripts/iptables.sh'), [
    '#!/bin/sh',
    `printf '%s\\n' "$*" >> "${shellPath(iptLog)}"`,
    'if [ "$1" = status-ipv4 ]; then',
    redirected ? '  echo present; exit 0' : '  echo absent; exit 1',
    'fi',
    'if [ "$1" = sni-capable ]; then exit 1; fi',
    'exit 0',
  ].join('\n') + '\n');
  chmodSync(path.join(aghDir, 'scripts/iptables.sh'), 0o755);

  const patched = bindhostsSource
    .replace('AGH=/data/adb/adblockpro', `AGH=${shellPath(aghDir)}`)
    .replace('STATE=/data/adb/bindhosts_personal', `STATE=${shellPath(stateDir)}`);
  const bhPath = path.join(modDir, 'bindhosts.sh');
  writeFileSync(bhPath, patched);
  chmodSync(bhPath, 0o755);

  return {
    aghDir,
    stateDir,
    run: (...args) => spawnSync('bash', [shellPath(bhPath), ...args], {
      encoding: 'utf8',
      env: { ...process.env, ABP_ASH_REEXEC: '1' },
    }),
    readSettings: () => readFileSync(path.join(aghDir, 'settings.conf'), 'utf8'),
    iptCalls: () => {
      try { return readFileSync(iptLog, 'utf8').trim().split('\n').filter(Boolean); }
      catch { return []; }
    },
  };
}

test('settings.conf ships with block_httpdns=off by default', () => {
  assert.match(settingsConf, /^block_httpdns=off$/m);
});

test('iptables.sh does not install ADGUARD_BLOCK_HTTPDNS when block_httpdns=off', t => {
  const f = firewallFixture(t);
  const res = f.run('enable');
  assert.equal(res.status, 0, res.stderr);
  const state = f.read();
  assert.deepEqual(state['filter:OUTPUT'], []);
  assert.equal(state['filter:ADGUARD_BLOCK_HTTPDNS'], undefined);
  assert.deepEqual(state['ip6:filter:OUTPUT'], []);
  assert.equal(state['ip6:filter:ADGUARD_BLOCK_HTTPDNS'], undefined);
  assert.equal(state['nat:OUTPUT'].filter(x => x === '-j ADGUARD_REDIRECT_DNS').length, 1);
});

test('iptables.sh installs ADGUARD_BLOCK_HTTPDNS only on TCP 80/443 and UDP 443, never port 53', t => {
  const f = firewallFixture(t);
  f.exclude();
  const res = f.run('enable', { TEST_BLOCK_HTTPDNS: 'on', TEST_APP_UIDS: '10123\n' });
  assert.equal(res.status, 0, res.stderr);
  const state = f.read();
  assert.deepEqual(state['filter:OUTPUT'], ['-j ADGUARD_BLOCK_HTTPDNS']);
  assert.deepEqual(state['ip6:filter:OUTPUT'], ['-j ADGUARD_BLOCK_HTTPDNS']);
  const chain = state['filter:ADGUARD_BLOCK_HTTPDNS'];
  assert.ok(Array.isArray(chain));
  assert.equal(chain[0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
  assert.equal(chain[1], '-m owner --uid-owner 10123 -j RETURN');

  for (const ip of EXPECTED_HTTPDNS_IPS) {
    assert.ok(
      chain.includes(`-d ${ip} -p tcp --dport 80 -j REJECT --reject-with tcp-reset`),
      `missing TCP 80 tcp-reset for ${ip}`,
    );
    assert.ok(
      chain.includes(`-d ${ip} -p tcp --dport 443 -j REJECT --reject-with tcp-reset`),
      `missing TCP 443 tcp-reset for ${ip}`,
    );
    assert.ok(
      chain.includes(`-d ${ip} -p udp --dport 443 -j REJECT --reject-with icmp-port-unreachable`),
      `missing UDP 443 icmp-port-unreachable for ${ip}`,
    );
  }

  const chain6 = state['ip6:filter:ADGUARD_BLOCK_HTTPDNS'];
  assert.ok(Array.isArray(chain6));
  assert.equal(chain6[0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
  assert.equal(chain6[1], '-m owner --uid-owner 10123 -j RETURN');
  for (const ip of EXPECTED_HTTPDNS_IPV6) {
    assert.ok(
      chain6.includes(`-d ${ip} -p tcp --dport 80 -j REJECT --reject-with tcp-reset`),
      `missing IPv6 TCP 80 tcp-reset for ${ip}`,
    );
    assert.ok(
      chain6.includes(`-d ${ip} -p tcp --dport 443 -j REJECT --reject-with tcp-reset`),
      `missing IPv6 TCP 443 tcp-reset for ${ip}`,
    );
    assert.ok(
      chain6.includes(`-d ${ip} -p udp --dport 443 -j REJECT --reject-with icmp6-port-unreachable`),
      `missing IPv6 UDP 443 icmp6-port-unreachable for ${ip}`,
    );
  }

  // Never touch port 53; every REJECT rule targets only port 80 or 443.
  assert.equal(chain.some(rule => /--dport 53\b/.test(rule)), false);
  assert.equal(chain6.some(rule => /--dport 53\b/.test(rule)), false);
  const rejectRules = chain.filter(rule => rule.includes('-j REJECT'));
  assert.equal(rejectRules.length, EXPECTED_HTTPDNS_IPS.length * 3);
  const rejectRules6 = chain6.filter(rule => rule.includes('-j REJECT'));
  assert.equal(rejectRules6.length, EXPECTED_HTTPDNS_IPV6.length * 3);
  for (const rule of [...rejectRules, ...rejectRules6]) {
    assert.match(rule, /--dport (80|443)\b/);
  }

  // Repeated enable stays idempotent without duplicating OUTPUT jumps.
  assert.equal(f.run('enable', { TEST_BLOCK_HTTPDNS: 'on', TEST_APP_UIDS: '10123\n' }).status, 0);
  assert.deepEqual(f.read()['filter:OUTPUT'], ['-j ADGUARD_BLOCK_HTTPDNS']);
  assert.deepEqual(f.read()['ip6:filter:OUTPUT'], ['-j ADGUARD_BLOCK_HTTPDNS']);

  // disable cleans up jump and chain completely across both IPv4 and IPv6.
  assert.equal(f.run('disable').status, 0);
  assert.deepEqual(f.read()['filter:OUTPUT'], []);
  assert.equal(f.read()['filter:ADGUARD_BLOCK_HTTPDNS'], undefined);
  assert.deepEqual(f.read()['ip6:filter:OUTPUT'], []);
  assert.equal(f.read()['ip6:filter:ADGUARD_BLOCK_HTTPDNS'], undefined);
});

for (const vpnMode of ['vpn', 'netproxy_tun', 'netproxy_ebpf']) {
  test(`iptables.sh suppresses ADGUARD_BLOCK_HTTPDNS while ${vpnMode} is active`, t => {
    const f = firewallFixture(t);
    assert.equal(f.run('enable', { TEST_BLOCK_HTTPDNS: 'on' }).status, 0);
    assert.deepEqual(f.read()['filter:OUTPUT'], ['-j ADGUARD_BLOCK_HTTPDNS']);
    f.vpn(vpnMode);
    assert.equal(f.run('enable', { TEST_BLOCK_HTTPDNS: 'on' }).status, 0);
    assert.deepEqual(f.read()['filter:OUTPUT'], []);
    assert.equal(f.read()['filter:ADGUARD_BLOCK_HTTPDNS'], undefined);
    assert.deepEqual(f.read()['ip6:filter:OUTPUT'], []);
    assert.equal(f.read()['ip6:filter:ADGUARD_BLOCK_HTTPDNS'], undefined);
  });
}

test('iptables.sh rolls back only ADGUARD_BLOCK_HTTPDNS on rule failure and keeps DNS takeover', t => {
  const f = firewallFixture(t);
  const res = f.run('enable', { TEST_BLOCK_HTTPDNS: 'on', FAIL_HTTPDNS_RULE: '1' });
  assert.equal(res.status, 0, res.stderr);
  const state = f.read();
  assert.deepEqual(state['filter:OUTPUT'], []);
  assert.equal(state['filter:ADGUARD_BLOCK_HTTPDNS'], undefined);
  assert.deepEqual(state['ip6:filter:OUTPUT'], []);
  assert.equal(state['ip6:filter:ADGUARD_BLOCK_HTTPDNS'], undefined);
  assert.equal(state['nat:OUTPUT'].filter(x => x === '-j ADGUARD_REDIRECT_DNS').length, 1);
});

test('iptables.sh ignores stale vpn-compat-state when vpn-compat=off and reports orphaned HTTPDNS in status', t => {
  const f = firewallFixture(t);
  f.vpn('vpn');
  f.vpnCompat('off');
  const res = f.run('enable', { TEST_BLOCK_HTTPDNS: 'on' });
  assert.equal(res.status, 0, res.stderr);
  assert.deepEqual(f.read()['filter:OUTPUT'], ['-j ADGUARD_BLOCK_HTTPDNS']);
  const st = f.run('status');
  assert.equal(st.status, 0, st.stderr);
  assert.equal(st.stdout.trim(), 'present');
});

test('bindhosts.sh --set-httpdns validates input, persists atomically, and reapplies only when takeover is active', t => {
  const inactive = bindhostsFixture(t, { redirected: false });
  const bad = inactive.run('--set-httpdns', 'invalid');
  assert.notEqual(bad.status, 0);
  assert.match(inactive.readSettings(), /^block_httpdns=off$/m);

  const onInactive = inactive.run('--set-httpdns', 'on');
  assert.equal(onInactive.status, 0, onInactive.stderr);
  assert.equal(inactive.readSettings().match(/^block_httpdns=/gm)?.length, 1);
  assert.match(inactive.readSettings(), /^block_httpdns=on$/m);
  assert.deepEqual(inactive.iptCalls(), ['status-ipv4']);

  const active = bindhostsFixture(t, { redirected: true });
  const onActive = active.run('--set-httpdns', 'on');
  assert.equal(onActive.status, 0, onActive.stderr);
  assert.match(active.readSettings(), /^block_httpdns=on$/m);
  assert.deepEqual(active.iptCalls(), ['status-ipv4', 'enable']);

  const offActive = active.run('--set-httpdns', 'off');
  assert.equal(offActive.status, 0, offActive.stderr);
  assert.match(active.readSettings(), /^block_httpdns=off$/m);
  assert.deepEqual(active.iptCalls(), ['status-ipv4', 'enable', 'status-ipv4', 'enable']);
});

test('bindhosts.sh --status reports block_httpdns=off by default and reflects on', t => {
  const missingKey = settingsConf.replace(/^block_httpdns=.*\n?/m, '');
  const f1 = bindhostsFixture(t, { settingsText: missingKey });
  const s1 = f1.run('--status');
  assert.equal(s1.status, 0, s1.stderr);
  assert.match(s1.stdout, /^block_httpdns=off$/m);

  const enabledText = settingsConf.replace(/^block_httpdns=off$/m, 'block_httpdns=on');
  const f2 = bindhostsFixture(t, { settingsText: enabledText });
  const s2 = f2.run('--status');
  assert.equal(s2.status, 0, s2.stderr);
  assert.match(s2.stdout, /^block_httpdns=on$/m);
});

test('webui-job.sh and webui-config.sh whitelist --set-httpdns / httpdns for on|off only', t => {
  assert.match(webuiJobSource, /\|--set-httpdns\|clear-app-cache\)/);
  assert.match(webuiJobSource, /--filtering\|--takeover\|--set-per-app-tproxy\|--set-httpdns\) case "\$4" in on\|off\)/);
  assert.match(webuiJobSource, /httpdns\) case "\$3" in on\|off\)/);
  assert.match(webuiConfigSource, /\n  httpdns\)\n[\s\S]{0,180}--set-httpdns/);

  const dir = mkdtempSync(path.join(tmpdir(), 'abp-httpdns-job-'));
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

  const accepted = spawnSync('bash', [shellPath(jobScript), 'start', '1001', '--set-httpdns', 'on'], {
    encoding: 'utf8',
    env: { ...process.env, ABP_ASH_REEXEC: '1' },
  });
  assert.equal(accepted.status, 0, accepted.stderr);
  assert.match(accepted.stdout, /started/);

  const rejected = spawnSync('bash', [shellPath(jobScript), 'start', '1002', '--set-httpdns', 'bogus'], {
    encoding: 'utf8',
    env: { ...process.env, ABP_ASH_REEXEC: '1' },
  });
  assert.notEqual(rejected.status, 0);

  const rejectedConfig = spawnSync('bash', [shellPath(jobScript), 'config', 'httpdns', 'bogus'], {
    encoding: 'utf8',
    env: { ...process.env, ABP_ASH_REEXEC: '1' },
  });
  assert.notEqual(rejectedConfig.status, 0);
});

test('config-backup.sh validates block_httpdns=(on|off) and diag-export.sh allows block_httpdns', t => {
  assert.match(configBackupSource, /\^block_httpdns=\(on\|off\)\$/);
  assert.match(diagExportSource, /block_dot_853 notice_enabled redir_port block_httpdns/);

  const dir = mkdtempSync(path.join(tmpdir(), 'abp-httpdns-backup-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const fnMatch = configBackupSource.match(/validate_runtime_settings\(\) \{[\s\S]*?\n\}/);
  assert.ok(fnMatch, 'validate_runtime_settings function must exist');
  const validator = path.join(dir, 'validate.sh');
  writeFileSync(validator, `#!/bin/sh\nBB=busybox\n${fnMatch[0].replaceAll('"$BB" awk', 'awk')}\nvalidate_runtime_settings "$1"\n`);
  chmodSync(validator, 0o755);

  const validOn = path.join(dir, 'on.conf');
  writeFileSync(validOn, settingsConf.replace('block_httpdns=off', 'block_httpdns=on'));
  const rOn = spawnSync('sh', [shellPath(validator), shellPath(validOn)], { encoding: 'utf8' });
  assert.equal(rOn.status, 0, rOn.stderr);
  assert.match(rOn.stdout, /^block_httpdns=on$/m);

  const validOff = path.join(dir, 'off.conf');
  writeFileSync(validOff, settingsConf);
  const rOff = spawnSync('sh', [shellPath(validator), shellPath(validOff)], { encoding: 'utf8' });
  assert.equal(rOff.status, 0, rOff.stderr);
  assert.match(rOff.stdout, /^block_httpdns=off$/m);

  const invalid = path.join(dir, 'bad.conf');
  writeFileSync(invalid, settingsConf.replace('block_httpdns=off', 'block_httpdns=true'));
  const rBad = spawnSync('sh', [shellPath(validator), shellPath(invalid)], { encoding: 'utf8' });
  assert.notEqual(rBad.status, 0);
});
