import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, chmodSync, mkdtempSync, mkdirSync, rmSync, readdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import vm from 'node:vm';
import { shellPath } from './shell-fixture.mjs';

// P3: on-demand NFQUEUE SNI observation is opt-in. iptables.sh must install a
// narrowly scoped first-packet jump, clean it up in disable/pause paths, and the
// WebUI must only offer the toggle when the kernel probe succeeded.

const original = readFileSync(new URL('../scripts/iptables.sh', import.meta.url), 'utf8');
const bindhosts = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const vpnCompat = readFileSync(new URL('../scripts/vpn-compat.sh', import.meta.url), 'utf8');

const sniRule = '-p tcp --dport 443 -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets -j NFQUEUE --queue-num 5353 --queue-bypass';
const sniUdpRule = '-p udp --dport 443 -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets -j NFQUEUE --queue-num 5353 --queue-bypass';
const sniBlockTcpRule = '-p tcp --dport 443 -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets -j NFQUEUE --queue-num 5595 --queue-bypass';
const sniBlockUdpRule = '-p udp --dport 443 -m connbytes --connbytes 0:4 --connbytes-dir original --connbytes-mode packets -j NFQUEUE --queue-num 5595 --queue-bypass';

const mock = [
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
  "  if (Object.keys(data).filter(sameFamily).some(k => (data[k] || []).some(line => ['-j ', '-g ', '--jump ', '--goto '].some(flag => line === flag + chain || line.endsWith(' ' + flag + chain))))) fail();",
  "  delete data[key]; ok();",
  "}",
  "if (action === '-A' || action === '-I') {",
  "  if (!data[key]) fail();",
  "  if (process.env.FAIL_CONNBYTES === '1' && rule.includes('connbytes')) fail();",
  "  if (process.env.FAIL_JUMP === '1' && action === '-I' && chain === 'OUTPUT') fail();",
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

function fixture(t, overrides = {}) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-sni-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const config = {
    'nat:OUTPUT': [], 'nat:PREROUTING': [], 'filter:OUTPUT': [], 'filter:PREROUTING': [],
    'mangle:OUTPUT': [], 'mangle:PREROUTING': [],
    'ip6:nat:OUTPUT': [], 'ip6:nat:PREROUTING': [], 'ip6:filter:OUTPUT': [], 'ip6:filter:PREROUTING': [],
    'ip6:mangle:OUTPUT': [], 'ip6:mangle:PREROUTING': [],
  };
  const stateFile = path.join(dir, 'firewall.json');
  writeFileSync(stateFile, JSON.stringify(config));
  const executable = path.join(dir, 'iptables');
  writeFileSync(executable, mock);
  chmodSync(executable, 0o755);
  const ip6 = path.join(dir, 'ip6tables');
  writeFileSync(ip6, mock);
  chmodSync(ip6, 0o755);
  const ipStub = path.join(dir, 'ip');
  writeFileSync(ipStub, '#!/bin/sh\ncase "$*" in rule*) exit 1 ;; esac\nexit 0\n');
  chmodSync(ipStub, 0o755);
  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\nexec "$@"\n');
  chmodSync(busybox, 0o755);
  const stateDir = path.join(dir, 'state');
  const proc = path.join(dir, 'proc');
  mkdirSync(path.join(proc, 'net'), { recursive: true });
  mkdirSync(stateDir, { recursive: true });
  const wrapper = path.join(dir, 'run.sh');
  writeFileSync(wrapper, [
    '#!/usr/bin/env bash',
    'adg_user=root', 'adg_group=net_raw', 'redir_port=5591',
    'enable_ipv6_dns=false', 'block_ipv6_dns=false', 'block_dot_853=off',
    'per_app_tproxy=off', 'ignore_dest_list=""', 'ignore_src_list=""',
    'log() { :; }',
    original.replace(/^#![^\n]*\n/, '')
      .replace(/^\. \/data\/adb\/adblockpro\/(?:settings.conf|scripts\/base.sh)\r?$/gm, ''),
  ].join('\n'));
  function run(command, extraEnv = {}) {
    return spawnSync(process.env.ABP_FIREWALL_TEST_SHELL || 'bash', [shellPath(wrapper), command], {
      encoding: 'utf8',
      env: {
        ...process.env, PATH: dir + path.delimiter + process.env.PATH,
        FIREWALL_TEST_STATE: stateFile, BB: shellPath(busybox),
        ABP_STATE_DIR: shellPath(stateDir), ABP_PROC_DIR: shellPath(proc),
        ...overrides, ...extraEnv,
      },
    });
  }
  return { run, read: () => JSON.parse(readFileSync(stateFile, 'utf8')), write: obj => writeFileSync(stateFile, JSON.stringify(obj)) };
}

test('sni-capable probes NFQUEUE on a temporary chain and removes it', t => {
  const f = fixture(t);
  const result = f.run('sni-capable');
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout.trim(), 'supported');
  const state = f.read();
  assert.equal(state['mangle:OUTPUT'].length, 0, 'capability probe must not add a live jump');
  assert.ok(!('mangle:ADGUARD_SNI_PROBE' in state), 'probe chain must be deleted');
});

test('sni-capable reports unsupported when connbytes/NFQUEUE is rejected', t => {
  const f = fixture(t);
  const result = f.run('sni-capable', { FAIL_CONNBYTES: '1' });
  assert.notEqual(result.status, 0);
  assert.equal(result.stdout.trim(), 'unsupported');
  const state = f.read();
  assert.ok(!('mangle:ADGUARD_SNI_PROBE' in state), 'failed probe must not leave a chain');
});

test('enable-sni-nfqueue installs the first-packet jump with --queue-bypass', t => {
  const f = fixture(t);
  const result = f.run('enable-sni-nfqueue');
  assert.equal(result.status, 0, result.stderr);
  const state = f.read();
  assert.deepEqual(state['mangle:ADGUARD_SNI_OBS'], [sniRule, sniUdpRule]);
  assert(state['mangle:OUTPUT'].includes('-j ADGUARD_SNI_OBS'));
  // IPv6 is best-effort but present in this fixture.
  assert.deepEqual(state['ip6:mangle:ADGUARD_SNI_OBS'], [sniRule, sniUdpRule]);
  assert(state['ip6:mangle:OUTPUT'].includes('-j ADGUARD_SNI_OBS'));
});

test('sni-block-capable probes NFQUEUE + mark REJECT and cleans up probe chains', t => {
  const f = fixture(t);
  const ok = f.run('sni-block-capable');
  assert.equal(ok.status, 0, ok.stderr);
  assert.equal(ok.stdout.trim(), 'supported');
  const state = f.read();
  assert.ok(!('mangle:ADGUARD_SNI_PROBE' in state));
  assert.ok(!('filter:ADGUARD_SNI_PROBE' in state));
  assert.equal(state['mangle:OUTPUT'].length, 0);
  assert.equal(state['filter:OUTPUT'].length, 0);

  const unsupported = f.run('sni-block-capable', { FAIL_CONNBYTES: '1' });
  assert.notEqual(unsupported.status, 0);
  assert.equal(unsupported.stdout.trim(), 'unsupported');
});

test('enable-sni-block installs fail-open mangle NFQUEUE + filter mark REJECT and cleans up on disable', t => {
  const f = fixture(t);
  const enable = f.run('enable-sni-block');
  assert.equal(enable.status, 0, enable.stderr);
  let state = f.read();
  assert.deepEqual(state['mangle:ADGUARD_SNI_BLK'], [
    '-o lo -j RETURN',
    '-m owner --uid-owner root --gid-owner net_raw -j RETURN',
    '-m mark --mark 0x20000000/0x20000000 -j RETURN',
    sniBlockTcpRule,
    sniBlockUdpRule,
  ]);
  assert.deepEqual(state['filter:ADGUARD_SNI_REJ'], [
    '-m mark --mark 0x40000000/0x40000000 -j CONNMARK --set-xmark 0x40000000/0x40000000',
    '-m connmark --mark 0x40000000/0x40000000 -p tcp ! --tcp-flags RST RST -j REJECT --reject-with tcp-reset',
    '-m connmark --mark 0x40000000/0x40000000 -p udp -j REJECT --reject-with icmp-port-unreachable',
    '-m mark --mark 0x40000000/0x40000000 -p tcp ! --tcp-flags RST RST -j REJECT --reject-with tcp-reset',
    '-m mark --mark 0x40000000/0x40000000 -p udp -j REJECT --reject-with icmp-port-unreachable',
  ]);
  assert(state['mangle:OUTPUT'].includes('-j ADGUARD_SNI_BLK'));
  assert(state['filter:OUTPUT'].includes('-j ADGUARD_SNI_REJ'));
  assert(state['ip6:mangle:OUTPUT'].includes('-j ADGUARD_SNI_BLK'));
  assert(state['ip6:filter:OUTPUT'].includes('-j ADGUARD_SNI_REJ'));

  // iptables.sh disable must clean up both SNI enforcement chains.
  const disabled = f.run('disable');
  assert.equal(disabled.status, 0, disabled.stderr);
  state = f.read();
  assert.ok(!('mangle:ADGUARD_SNI_BLK' in state));
  assert.ok(!('filter:ADGUARD_SNI_REJ' in state));
  assert.ok(!('ip6:mangle:ADGUARD_SNI_BLK' in state));
  assert.ok(!('ip6:filter:ADGUARD_SNI_REJ' in state));
});

test('enable-sni-nfqueue rolls back when the kernel rejects the rule', t => {
  const f = fixture(t);
  const result = f.run('enable-sni-nfqueue', { FAIL_CONNBYTES: '1' });
  assert.notEqual(result.status, 0);
  const state = f.read();
  assert.ok(!('mangle:ADGUARD_SNI_OBS' in state));
  assert.ok(!('ip6:mangle:ADGUARD_SNI_OBS' in state));
  assert.equal(state['mangle:OUTPUT'].length, 0);
});

test('disable-sni-nfqueue removes the jump and chain from both families', t => {
  const f = fixture(t);
  assert.equal(f.run('enable-sni-nfqueue').status, 0);
  const result = f.run('disable-sni-nfqueue');
  assert.equal(result.status, 0, result.stderr);
  const state = f.read();
  assert.ok(!('mangle:ADGUARD_SNI_OBS' in state));
  assert.ok(!('ip6:mangle:ADGUARD_SNI_OBS' in state));
  assert.equal(state['mangle:OUTPUT'].includes('-j ADGUARD_SNI_OBS'), false);
  assert.equal(state['ip6:mangle:OUTPUT'].includes('-j ADGUARD_SNI_OBS'), false);
});

test('iptables.sh disable always cleans up a leftover observation chain', t => {
  const f = fixture(t);
  f.write({
    ...f.read(),
    'mangle:OUTPUT': ['-j ADGUARD_SNI_OBS'],
    'mangle:ADGUARD_SNI_OBS': [sniRule],
    'ip6:mangle:OUTPUT': ['-j ADGUARD_SNI_OBS'],
    'ip6:mangle:ADGUARD_SNI_OBS': [sniRule],
  });
  const result = f.run('disable');
  assert.equal(result.status, 0, result.stderr);
  const state = f.read();
  assert.ok(!('mangle:ADGUARD_SNI_OBS' in state));
  assert.ok(!('ip6:mangle:ADGUARD_SNI_OBS' in state));
  assert.equal(state['mangle:OUTPUT'].includes('-j ADGUARD_SNI_OBS'), false);
  assert.equal(state['ip6:mangle:OUTPUT'].includes('-j ADGUARD_SNI_OBS'), false);
});

test('vpn-compat pause paths clean SNI observation before disabling DNS', () => {
  const setPause = vpnCompat.slice(vpnCompat.indexOf('set_pause()'), vpnCompat.indexOf('clear_pause()'));
  assert.match(vpnCompat, /sni_firewall_cleanup\(\)/);
  assert.match(vpnCompat, /disable-sni-block/);
  assert.ok(setPause.indexOf('sni_firewall_cleanup') < setPause.indexOf('"$BB" sh "$FIREWALL" disable'));
});

test('bindhosts exposes sni_supported and orders --sni-observe API/firewall correctly', () => {
  assert.match(bindhosts, /printf 'sni_supported=%s\\n'/);
  const on = bindhosts.slice(bindhosts.indexOf('sni_observe_on()'), bindhosts.indexOf('\nsni_observe_off()'));
  assert.ok(on.indexOf('native_api_post /sni-observe') >= 0);
  assert.ok(on.indexOf('native_api_post /sni-observe') < on.indexOf('enable-sni-nfqueue'));
  assert.match(on, /native_api_post \/sni-observe '\{"enabled":false\}'/, 'firewall failure must roll the API back');
  const off = bindhosts.slice(bindhosts.indexOf('sni_observe_off()'), bindhosts.indexOf('\n# Idempotent guard'));
  assert.ok(off.indexOf('disable-sni-nfqueue') < off.indexOf('native_api_post /sni-observe'));
});

const appSource = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

function harness() {
  const context = vm.createContext({
    document: { documentElement: {}, body: {}, hidden: false, addEventListener() {}, querySelector() { return null; }, querySelectorAll() { return []; } },
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    window: {},
    exec() { return Promise.resolve({ errno: 0, stdout: '' }); },
    requestAnimationFrame() { return 1; },
    cancelAnimationFrame() {},
    setTimeout() { return 1; },
    clearTimeout() {},
    setInterval() {},
  });
  vm.runInContext(appSource, context);
  return vm.runInContext('({ state, observationPanel, observationRows, observationSourceBadge, parseObservationSnapshot, dnsPolicyMarkup })', context);
}

function sniInput(markup) {
  const match = markup.match(/<input[^>]*data-sni-observe[^>]*>/);
  assert(match, 'SNI observation checkbox is missing');
  return match[0];
}

test('SNI toggle is available only when the kernel probe succeeded', () => {
  const h = harness();
  h.state.status = { sni_supported: '1' };
  let markup = h.observationPanel();
  assert.match(markup, /同时嗅探 HTTPS 首包 SNI（实验）/);
  assert.doesNotMatch(sniInput(markup), /\bdisabled\b/);
  assert.doesNotMatch(markup, /当前内核不支持 NFQUEUE/);

  h.state.status = { sni_supported: '0' };
  markup = h.observationPanel();
  assert.match(sniInput(markup), /\bdisabled\b/);
  assert.match(markup, /当前内核不支持 NFQUEUE/);
});

test('observed rows render SNI/DNS source badges next to the App badge', () => {
  const h = harness();
  h.state.observationDomains = [
    { domain: 'sni.example', count: 2, source: 'sni' },
    { domain: 'dns.example', count: 1 },
  ];
  h.state.observation = { sni: true, active: false };
  h.state.lists = { whitelist: [], blacklist: [] };
  h.state.selectedObservationDomains = [];
  h.state.observationPage = 0;
  h.state.observationSearch = '';
  h.state.observationFilter = 'all';
  const rows = h.observationRows();
  assert.match(rows, /source-badge-sni">SNI</);
  assert.match(rows, /source-badge-dns">DNS</);
  assert.equal(h.observationSourceBadge({ source: 'sni' }), '<span class="source-badge source-badge-sni">SNI</span>');
});

test('SNI source is preserved by the observation snapshot parser', () => {
  const h = harness();
  const payload = JSON.stringify({ data: [
    { time: '2026-12-12T10:00:00Z', question: { name: 'sni.example' }, source: 'sni' },
    { time: '2026-12-12T10:00:01Z', question: { name: 'dns.example' } },
  ] });
  const snapshot = h.parseObservationSnapshot(payload, 0);
  assert.equal(snapshot.domains.find(item => item.domain === 'sni.example').source, 'sni');
  assert.equal(snapshot.domains.find(item => item.domain === 'dns.example').source, '');
});

test('webroot keeps zero fetch() and XMLHttpRequest usage', () => {
  const dir = new URL('../webroot/', import.meta.url);
  for (const name of readdirSync(dir)) {
    if (!/\.(js|css|html)$/.test(name)) continue;
    const text = readFileSync(new URL(name, dir), 'utf8');
    assert.doesNotMatch(text, /\bfetch\s*\(/, `webroot/${name} must not call fetch()`);
    assert.doesNotMatch(text, /XMLHttpRequest/, `webroot/${name} must not use XMLHttpRequest`);
  }
});

test('sni_block toggle is capability-gated in WebUI and wired through scripts', () => {
  const h = harness();
  h.state.dnsPolicyLoaded = true;
  h.state.dnsPolicyInfo = { available: true, block_mode: 'ip', optimistic_cache: 'on', block_doh_canary: 'off', block_dot_853: 'off', aaaa_policy: 'off', aaaa_policy_supported: false, block_doh: 'off', block_doh_supported: false };
  h.state.dnsPolicyDraft = { ...h.state.dnsPolicyInfo };

  h.state.status = { sni_block_supported: '0', sni_block: 'off' };
  assert.doesNotMatch(h.dnsPolicyMarkup(), /data-toggle="sni-block"/);

  h.state.status = { sni_block_supported: '1', sni_block: 'on' };
  const markup = h.dnsPolicyMarkup();
  assert.match(markup, /零 MitM SNI\/QUIC 防绕过（实验）/);
  assert.match(markup, /data-toggle="sni-block"[^>]*checked/);

  assert.match(bindhosts, /--set-sni-block\)/);
  assert.match(bindhosts, /printf 'sni_block_supported=%s\\nsni_block=%s\\n'/);
  assert.match(vpnCompat, /sync_sni_block/);
  const backup = readFileSync(new URL('../scripts/config-backup.sh', import.meta.url), 'utf8');
  assert.match(backup, /\^sni_block=\(on\|off\)\$/);
  const diag = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');
  assert.match(diag, /dns_policy_sni_block=/);
  assert.match(diag, /log##\*\/\}" = "bin\.log"/);
});

test('enable-sni-nfqueue appends after ADGUARD_SNI_BLK so observation never shadows SNI blocking', t => {
  const f = fixture(t);
  assert.equal(f.run('enable-sni-block').status, 0);
  const obs = f.run('enable-sni-nfqueue');
  assert.equal(obs.status, 0, obs.stderr);
  const state = f.read();
  assert.deepEqual(state['mangle:OUTPUT'], ['-j ADGUARD_SNI_BLK', '-j ADGUARD_SNI_OBS']);
  assert.deepEqual(state['ip6:mangle:OUTPUT'], ['-j ADGUARD_SNI_BLK', '-j ADGUARD_SNI_OBS']);
});

test('iptables.sh disable fails non-zero when disable_sni_block fails and uninstall checks new chains', t => {
  assert.match(original, /disable_sni_block >\/dev\/null 2>&1 \|\| disable_rc=1/);
  assert.match(original, /disable_sni_nfqueue >\/dev\/null 2>&1 \|\| disable_rc=1/);
  const uninstall = readFileSync(new URL('../uninstall.sh', import.meta.url), 'utf8');
  for (const chain of ['ADGUARD_TPROXY_DNS', 'ADGUARD_SNI_BLK', 'ADGUARD_SNI_REJ', 'ADGUARD_SNI_OBS']) {
    assert.ok(uninstall.includes(chain), `uninstall.sh must verify ${chain} is absent`);
  }
  assert.match(vpnCompat, /main_takeover_absent\(\)/);
  assert.match(vpnCompat, /disable_takeover_firewall/);
  assert.match(vpnCompat, /our_core_port_3000_allowed/);
  const webuiJob = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
  assert.match(webuiJob, /httpdns\|ipv6-dns\|sni-block\) loggable=1/);
  const backup = readFileSync(new URL('../scripts/config-backup.sh', import.meta.url), 'utf8');
  assert.match(backup, /rm -f "\$AGH\/warm-cache\.bin"/);
});
