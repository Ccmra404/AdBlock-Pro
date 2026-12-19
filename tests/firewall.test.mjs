import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, chmodSync, mkdtempSync, mkdirSync, rmSync, copyFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';

const original = readFileSync(new URL('../scripts/iptables.sh', import.meta.url), 'utf8');
const mock = [
  '#!/usr/bin/env node',
  "const fs = require('node:fs');",
  "const file = process.env.FIREWALL_TEST_STATE;",
  "const data = JSON.parse(fs.readFileSync(file, 'utf8'));",
  "const ipv6 = /[\\\\/]ip6tables$/.test(process.argv[1]);",
  "if (process.env.FAIL_IP6_BACKEND === '1' && ipv6) { console.error(\"ip6tables: can't initialize ip6tables table `nat': Table does not exist (do you need to insmod?)\"); process.exit(3); }",
  "if (process.env.FAIL_IP6_NAT === '1' && ipv6 && process.argv.slice(2).join(' ').includes('-t nat')) { console.error(\"ip6tables: can't initialize ip6tables table `nat': Table does not exist (do you need to insmod?)\"); process.exit(3); }",
  "let args = process.argv.slice(2);",
  "if (args[0] === '--version') { if (process.env.FAIL_VERSION === '1') process.exit(1); console.log(process.env.IPTABLES_VERSION || 'iptables v1.8.10 (nf_tables)'); process.exit(0); }",
  "if (args[0] === '-w') args = args.slice(2);",
  "let table = 'filter';",
  "if (args[0] === '-t') { table = args[1]; args = args.slice(2); }",
  "const action = args.shift(), chain = args.shift();",
  "if (process.env.CHECK_RESULT && action === '-C') process.exit(Number(process.env.CHECK_RESULT));",
  "if (process.env.QUERY_RESULT && action === '-S' && (!process.env.QUERY_IPV6_ONLY || ipv6)) process.exit(Number(process.env.QUERY_RESULT));",
  "if (process.env.FAIL_IP6_PROBE === '1' && ipv6 && action === '-L') process.exit(1);",
  "if (process.env.FAIL_CHAIN_LOOKUP === '1' && action === '-L' && chain !== 'OUTPUT') process.exit(1);",
  "const key = (ipv6 ? 'ip6:' : '') + table + ':' + chain;",
  "const rule = args.join(' ');",
  "const ok = () => { fs.writeFileSync(file, JSON.stringify(data)); process.exit(0); };",
  "const fail = () => process.exit(1);",
  "if (action === '-L' && !chain) ok();",
  "if (action === '-N') { if (data[key]) fail(); data[key] = []; ok(); }",
  "if (action === '-L') {",
  "  if (!data[key]) fail();",
  "  if (args.includes('-v') && process.env.CHAIN_VERBOSE_OUT !== undefined) { console.log(process.env.CHAIN_VERBOSE_OUT); ok(); }",
  "  ok();",
  "}",
  "if (action === '-S') {",
  "  if (!data[key]) fail();",
  "  if (process.env.INVALID_SNAPSHOT === '1') { console.log('unparseable response'); ok(); }",
  "  if (process.env.EMPTY_SNAPSHOT !== '1') console.log('-P ' + chain + ' ACCEPT\\n' + data[key].map(r => '-A ' + chain + ' ' + r).join('\\n'));",
  "  ok();",
  "}",
  "if (action === '-C') { if (!data[key] || !data[key].includes(rule)) fail(); ok(); }",
  "if (action === '-F') { if (!data[key]) fail(); data[key] = []; ok(); }",
  "if (action === '-X') {",
  "  if (!data[key]) fail();",
  "  const sameFamily = k => k.startsWith('ip6:') === ipv6;",
  "  if (Object.keys(data).filter(sameFamily).some(k => data[k].some(line => ['-j ', '-g ', '--jump ', '--goto '].some(flag => line === flag + chain || line.endsWith(' ' + flag + chain))))) fail();",
  "  delete data[key]; ok();",
  "}",
  "if (action === '-A' || action === '-I') {",
  "  if (!data[key]) fail();",
  "  if (process.env.FAIL_TCP === '1' && chain === 'ADGUARD_REDIRECT_DNS' && rule.includes('-p tcp')) fail();",
  "  if (process.env.FAIL_DOT_RULE === '1' && !ipv6 && chain === 'ADGUARD_BLOCK_DOT' && rule.includes('--dport 853')) fail();",
  "  if (process.env.FAIL_IP6_DOT_RULE === '1' && ipv6 && chain === 'ADGUARD_BLOCK_DOT' && rule.includes('--dport 853')) fail();",
  "  if ((process.env.FAIL_APP_RULE === '1' || (process.env.FAIL_IP6_APP_RULE === '1' && ipv6)) && /--uid-owner [0-9]+ -j RETURN/.test(rule)) fail();",
  "  if (action === '-A') data[key].push(rule); else data[key].unshift(rule);",
  "  ok();",
  "}",
  "if (action === '-D') {",
  "  if (process.env.DELETE_RESULT) process.exit(Number(process.env.DELETE_RESULT));",
  "  if (process.env.DELETE_NOOP === '1') ok();",
  "  if (!data[key]) fail();",
  "  const i = data[key].indexOf(rule); if (i < 0) fail();",
  "  data[key].splice(i, 1); ok();",
  "}",
  "fail();",
].join('\n') + '\n';

function fixture(t, overrides = {}) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-firewall-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const config = {
    'nat:OUTPUT': [], 'nat:PREROUTING': [],
    'filter:OUTPUT': [], 'filter:PREROUTING': [],
    'mangle:OUTPUT': [], 'mangle:PREROUTING': [],
    'ip6:nat:OUTPUT': [], 'ip6:filter:OUTPUT': [],
    'ip6:nat:PREROUTING': [], 'ip6:filter:PREROUTING': [],
  };
  const stateFile = path.join(dir, 'firewall.json');
  writeFileSync(stateFile, JSON.stringify(config));
  const executable = path.join(dir, 'iptables');
  writeFileSync(executable, mock);
  chmodSync(executable, 0o755);
  const ip6 = path.join(dir, 'ip6tables');
  copyFileSync(executable, ip6);
  chmodSync(ip6, 0o755);
  const excluded = path.join(dir, 'app-exclusions.txt');
  const helper = path.join(dir, 'app-filter');
  const lookups = path.join(dir, 'app-lookups');
  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\nexec "$@"\n');
  chmodSync(busybox, 0o755);
  const ipStub = path.join(dir, 'ip');
  writeFileSync(ipStub, '#!/bin/sh\ncase "$*" in rule*) exit 1 ;; esac\n[ "$*" = "-4 route show table all" ] && printf \'%s\\n\' "$IP_ROUTE_OUTPUT"\nexit 0\n');
  chmodSync(ipStub, 0o755);
  const tun = path.join(dir, 'tun');
  writeFileSync(tun, '');
  const stateDir = path.join(dir, 'state');
  mkdirSync(stateDir, { recursive: true });
  // The IPv6 redirect target must show a real UDP listener in /proc/net/udp6.
  const proc = path.join(dir, 'proc');
  mkdirSync(path.join(proc, 'net'), { recursive: true });
  writeFileSync(path.join(proc, 'net/udp6'), [
    '  sl  local_address                         remote_address                        st',
    '   0: 00000000000000000000000001000000:15D7 00000000000000000000000000000000:0000 07',
    '',
  ].join('\n'));
  mkdirSync(path.join(dir, 'no-proc'), { recursive: true });
  writeFileSync(helper, '#!/bin/sh\n[ "$1" = uids ] || exit 2\nprintf "lookup\\n" >> "$APP_LOOKUPS"\n[ "$FAIL_UID_LOOKUP" != 1 ] || exit 1\nprintf "%s" "$TEST_APP_UIDS"\n');
  chmodSync(helper, 0o755);
  const wrapper = path.join(dir, 'run.sh');
  writeFileSync(wrapper, [
    '#!/usr/bin/env bash',
    'adg_user=root',
    'adg_group=net_raw',
    'redir_port=5591',
    'enable_ipv6_dns=${TEST_IPV6_ENABLED:-false}',
    'block_ipv6_dns=${TEST_IPV6_BLOCK:-false}',
    'block_dot_853=${TEST_BLOCK_DOT_853:-off}',
    'per_app_tproxy=${TEST_PER_APP_TPROXY:-off}',
    'ignore_dest_list=""',
    'ignore_src_list=""',
    'log() { :; }',
    original.replace(/^#![^\n]*\n/, '')
      .replace(/^\. \/data\/adb\/adblockpro\/(?:settings.conf|scripts\/base.sh)\r?$/gm, ''),
  ].join('\n'));
  function run(command, extraEnv = {}) {
    return spawnSync(process.env.ABP_FIREWALL_TEST_SHELL || 'bash', [shellPath(wrapper), command], {
      encoding: 'utf8',
      env: { ...process.env, PATH: dir + path.delimiter + process.env.PATH,
        FIREWALL_TEST_STATE: stateFile, BB: shellPath(busybox), ABP_APP_FILTER: shellPath(helper),
        ABP_APP_EXCLUSIONS: shellPath(excluded), APP_LOOKUPS: shellPath(lookups),
        ABP_STATE_DIR: shellPath(stateDir), ABP_PROC_DIR: shellPath(proc),
        ...overrides, ...extraEnv },
    });
  }
  return {
    run,
    dir,
    exclude: () => writeFileSync(excluded, '0:com.example.excluded\n'),
    vpn: state => writeFileSync(path.join(stateDir, 'vpn-compat-state'), state + '\n'),
    tun: () => shellPath(tun),
    lookups: () => { try { return readFileSync(lookups, 'utf8'); } catch { return ''; } },
    read: () => JSON.parse(readFileSync(stateFile, 'utf8')),
    write: obj => writeFileSync(stateFile, JSON.stringify(obj)),
  };
}
const jump = '-j ADGUARD_REDIRECT_DNS';

for (const [options, expected] of [[{}, 'disabled'], [{ TEST_IPV6_ENABLED: 'true' }, 'redirect'],
  [{ TEST_IPV6_ENABLED: 'true', TEST_IPV6_BLOCK: 'true' }, 'block'], [{ TEST_IPV6_ENABLED: 'invalid' }, 'unknown']]) {
  test('IPv6 diagnosis distinguishes preference from actual owned jumps: ' + expected, t => {
    const f = fixture(t); f.write({ 'ip6:nat:OUTPUT': ['-j ADGUARD_REDIRECT_DNS6'], 'ip6:filter:OUTPUT': [] });
    const before = f.read(), result = f.run('diagnose-ipv6', options);
    assert.equal(result.status, 0);
    assert.match(result.stdout, new RegExp('diag_ipv6_mode=' + expected + '\\n'));
    assert.match(result.stdout, /diag_ipv6_nat_table=readable\ndiag_ipv6_redirect=present/);
    assert.match(result.stdout, /diag_ipv6_filter_table=readable\ndiag_ipv6_block=absent/);
    assert.deepEqual(f.read(), before);
  });
}

for (const [env, expected] of [[{ FAIL_IP6_BACKEND: '1' }, 'unsupported'], [{ QUERY_RESULT: '2' }, 'unknown'],
  [{ EMPTY_SNAPSHOT: '1' }, 'unknown'], [{ INVALID_SNAPSHOT: '1' }, 'unknown']]) {
  test('IPv6 diagnosis distinguishes explicit table absence from query failure: ' + JSON.stringify(env), t => {
    const f = fixture(t), before = f.read(), result = f.run('diagnose-ipv6', env);
    assert.equal(result.status, 0);
    assert.match(result.stdout, new RegExp('diag_ipv6_nat_table=' + expected + '\\n'));
    assert.match(result.stdout, new RegExp('diag_ipv6_redirect=' + expected + '\\n'));
    assert.deepEqual(f.read(), before);
  });
}

test('IPv4 status does not mistake a legacy IPv6 jump for IPv4 takeover', t => {
  const f = fixture(t);
  f.write({ 'nat:OUTPUT': [], 'filter:OUTPUT': [],
    'ip6:nat:OUTPUT': ['-j ADGUARD_REDIRECT_DNS6'], 'ip6:filter:OUTPUT': [] });
  assert.equal(f.run('status').stdout.trim(), 'present');
  const before = f.read();
  const result = f.run('status-ipv4', { QUERY_RESULT: '2', QUERY_IPV6_ONLY: '1' });
  assert.equal(result.status, 1);
  assert.equal(result.stdout.trim(), 'absent');
  assert.deepEqual(f.read(), before);
});

for (const env of [{ QUERY_RESULT: '1' }, { QUERY_RESULT: '2' }, { EMPTY_SNAPSHOT: '1' }, { INVALID_SNAPSHOT: '1' }]) {
  test('IPv4 status keeps failed or malformed queries unknown: ' + JSON.stringify(env), t => {
    const f = fixture(t);
    const result = f.run('status-ipv4', env);
    assert.equal(result.status, 2);
    assert.equal(result.stdout.trim(), 'unknown');
  });
}

test('read-only status distinguishes present and confirmed absent without changing rules', t => {
  const f = fixture(t);
  const absent = f.run('status');
  assert.equal(absent.status, 1);
  assert.equal(absent.stdout.trim(), 'absent');
  assert.equal(f.run('enable').status, 0);
  const before = f.read();
  const r = f.run('status', { CHECK_RESULT: '2' });
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.stdout.trim(), 'present');
  assert.deepEqual(f.read(), before);
});

for (const env of [{ QUERY_RESULT: '1' }, { QUERY_RESULT: '2' }, { EMPTY_SNAPSHOT: '1' }, { INVALID_SNAPSHOT: '1' }]) {
  test('read-only status reports unknown on unreliable snapshots: ' + JSON.stringify(env), t => {
    const f = fixture(t);
    const r = f.run('status', env);
    assert.equal(r.status, 2);
    assert.equal(r.stdout.trim(), 'unknown');
  });
}

test('read-only status accepts explicitly unsupported IPv6 tables but not unknown ones', t => {
  const f = fixture(t);
  assert.equal(f.run('status', { FAIL_IP6_BACKEND: '1' }).status, 1);
  assert.equal(f.run('status', { QUERY_IPV6_ONLY: '1', QUERY_RESULT: '1' }).status, 2);
});

test('read-only status detects legacy IPv6 jumps with default IPv6 takeover disabled', t => {
  const f = fixture(t);
  const before = f.read();
  before['ip6:nat:OUTPUT'] = ['-g ADGUARD_REDIRECT_DNS6'];
  before['ip6:filter:OUTPUT'] = ['-j ADGUARD_BLOCK_DNS'];
  f.write(before);
  assert.equal(f.run('status').status, 0);
  assert.deepEqual(f.read(), before);
});

test('a visible IPv4 redirect takes precedence over unknown IPv6 state', t => {
  const f = fixture(t);
  const before = f.read();
  before['nat:OUTPUT'] = [jump];
  f.write(before);
  assert.equal(f.run('status', { QUERY_IPV6_ONLY: '1', QUERY_RESULT: '2' }).status, 0);
});

test('enable creates complete IPv4 redirect rules', t => {
  const f = fixture(t);
  const r = f.run('enable');
  assert.equal(r.status, 0, r.stderr);
  const s = f.read();
  assert.equal(s['nat:OUTPUT'].filter(x => x === jump).length, 1);
  assert.equal(s['nat:ADGUARD_REDIRECT_DNS'].length, 3);
  assert(s['nat:ADGUARD_REDIRECT_DNS'].some(x => x.includes('-p udp')));
  assert(s['nat:ADGUARD_REDIRECT_DNS'].some(x => x.includes('-p tcp')));
});

test('default scope does not query Android packages or require the app helper', t => {
  const f = fixture(t), r = f.run('enable', { ABP_APP_FILTER: '/missing/helper' });
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.lookups(), '');
});

for (const ipv6Mode of ['disabled', 'redirect', 'block']) test('application bypass precedes DNS rules in ' + ipv6Mode + ' mode', t => {
  const f = fixture(t); f.exclude();
  const r = f.run('enable', { TEST_APP_UIDS: '10123\n10124\n',
    TEST_IPV6_ENABLED: ipv6Mode === 'disabled' ? 'false' : 'true', TEST_IPV6_BLOCK: ipv6Mode === 'block' ? 'true' : 'false' });
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.lookups(), 'lookup\n', 'resolve the same snapshot once across protocol families');
  const state = f.read();
  const chains = ['nat:ADGUARD_REDIRECT_DNS'];
  if (ipv6Mode === 'redirect') chains.push('ip6:nat:ADGUARD_REDIRECT_DNS6');
  if (ipv6Mode === 'block') chains.push('ip6:filter:ADGUARD_BLOCK_DNS');
  for (const chain of chains) {
    const rules = state[chain];
    for (const uid of ['10123', '10124']) {
      const index = rules.indexOf('-m owner --uid-owner ' + uid + ' -j RETURN');
      assert(index >= 0, chain + ' missing app bypass');
      assert(index < rules.findIndex(rule => rule.includes('-p udp')), chain + ' UDP bypass order');
      assert(index < rules.findIndex(rule => rule.includes('-p tcp')), chain + ' TCP bypass order');
    }
    if (chain.startsWith('nat:')) assert.equal(rules[0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
  }
});

for (const uid of ['10123', '2147483647', '2147483648', '4294967294']) {
  test('valid UID remains valid on Android-style shell: ' + uid, t => {
    const f = fixture(t); f.exclude();
    const result = f.run('enable', { TEST_APP_UIDS: uid + '\n' });
    assert.equal(result.status, 0, result.stderr);
    assert(f.read()['nat:ADGUARD_REDIRECT_DNS'].includes('-m owner --uid-owner ' + uid + ' -j RETURN'));
  });
}

for (const env of [{ FAIL_UID_LOOKUP: '1' }, { TEST_APP_UIDS: '10123\n--jump DROP\n' },
  { TEST_APP_UIDS: '4294967295\n' }, { TEST_APP_UIDS: '9999999999\n' },
  { TEST_APP_UIDS: '10000000000\n' }, { ABP_APP_FILTER: '/missing/helper' }]) {
  test('invalid or unavailable app identities preserve the installed firewall: ' + JSON.stringify(env), t => {
    const f = fixture(t); assert.equal(f.run('enable').status, 0); f.exclude();
    const before = f.read(), r = f.run('enable', env);
    assert.notEqual(r.status, 0);
    assert.deepEqual(f.read(), before);
  });
}

test('removed packages yield no stale numeric UID bypass', t => {
  const f = fixture(t); f.exclude();
  assert.equal(f.run('enable', { TEST_APP_UIDS: '10123\n' }).status, 0);
  const r = f.run('enable', { TEST_APP_UIDS: '' });
  assert.equal(r.status, 0, r.stderr);
  assert.equal(f.read()['nat:ADGUARD_REDIRECT_DNS'].length, 3);
});

for (const env of [{ FAIL_APP_RULE: '1' }, { FAIL_IP6_APP_RULE: '1', TEST_IPV6_ENABLED: 'true' },
  { FAIL_IP6_APP_RULE: '1', TEST_IPV6_ENABLED: 'true', TEST_IPV6_BLOCK: 'true' }]) {
  test('app bypass installation failure leaves no partial DNS takeover: ' + JSON.stringify(env), t => {
    const f = fixture(t); f.exclude();
    const r = f.run('enable', { TEST_APP_UIDS: '10123\n', ...env });
    assert.notEqual(r.status, 0);
    const state = f.read();
    assert.deepEqual(state['nat:OUTPUT'], []);
    assert.deepEqual(state['filter:OUTPUT'], []);
  });
}

test('repeated enable repairs incomplete chain and never duplicates jump', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  const s = f.read();
  s['nat:ADGUARD_REDIRECT_DNS'].pop();
  f.write(s);
  assert.equal(f.run('enable').status, 0);
  const repaired = f.read();
  assert.equal(repaired['nat:OUTPUT'].filter(x => x === jump).length, 1);
  assert.equal(repaired['nat:ADGUARD_REDIRECT_DNS'].length, 3);
});

test('disable removes duplicate legacy jumps and owned chain', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  const s = f.read();
  s['nat:OUTPUT'].push(jump);
  f.write(s);
  assert.equal(f.run('disable').status, 0);
  const cleaned = f.read();
  assert.equal(cleaned['nat:OUTPUT'].filter(x => x === jump).length, 0);
  assert.equal(cleaned['nat:ADGUARD_REDIRECT_DNS'], undefined);
});

test('failed rule installation leaves no active DNS redirection', t => {
  const f = fixture(t);
  const r = f.run('enable', { FAIL_TCP: '1' });
  assert.notEqual(r.status, 0);
  const s = f.read();
  assert.equal(s['nat:OUTPUT'].filter(x => x === jump).length, 0);
  assert.equal(s['nat:ADGUARD_REDIRECT_DNS'], undefined);
});


test('no IPv6 iptables backend does not disable default IPv4-only DNS takeover', t => {
  const f = fixture(t, { FAIL_IP6_BACKEND: '1' });
  const start = f.run('enable');
  assert.equal(start.status, 0, start.stderr);
  assert.equal(f.read()['nat:OUTPUT'].filter(x => x === jump).length, 1);
  const stop = f.run('disable');
  assert.equal(stop.status, 0, stop.stderr);
  assert.equal(f.read()['nat:ADGUARD_REDIRECT_DNS'], undefined);
});


test('legacy IPv6 jumps are cleaned when the backend is available without enabling IPv6', t => {
  const f = fixture(t);
  const before = f.read();
  before['ip6:nat:OUTPUT'] = ['-j ADGUARD_REDIRECT_DNS6', '-j ADGUARD_REDIRECT_DNS6'];
  before['ip6:nat:ADGUARD_REDIRECT_DNS6'] = ['legacy'];
  before['ip6:filter:OUTPUT'] = ['-j ADGUARD_BLOCK_DNS'];
  before['ip6:filter:ADGUARD_BLOCK_DNS'] = ['legacy'];
  f.write(before);
  assert.equal(f.run('enable').status, 0);
  const after = f.read();
  assert.deepEqual(after['nat:OUTPUT'], [jump]);
  assert.deepEqual(after['ip6:filter:OUTPUT'], []);
  assert.equal(after['ip6:nat:ADGUARD_REDIRECT_DNS6'], undefined);
});

for (const code of ['1', '2']) test('snapshot query error ' + code + ' must not claim successful cleanup', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  const result = f.run('disable', { CHECK_RESULT: '1', QUERY_RESULT: code, FAIL_CHAIN_LOOKUP: '1' });
  assert.notEqual(result.status, 0);
  assert(f.read()['nat:OUTPUT'].includes(jump));
});

test('-C exit 1 cannot hide a jump visible in a successful snapshot', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  const result = f.run('disable', { CHECK_RESULT: '1', DELETE_RESULT: '1' });
  assert.notEqual(result.status, 0);
  assert(f.read()['nat:OUTPUT'].includes(jump));
});

test('successful snapshots remove visible jumps even if -C is broken', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  assert.equal(f.run('disable', { CHECK_RESULT: '1' }).status, 0);
  assert.deepEqual(f.read()['nat:OUTPUT'], []);
});

for (const flag of ['EMPTY_SNAPSHOT', 'INVALID_SNAPSHOT']) test(flag + ' is unknown rather than absent', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  assert.notEqual(f.run('disable', { [flag]: '1' }).status, 0);
  assert(f.read()['nat:OUTPUT'].includes(jump));
});

test('a deletion reported as successful must actually reduce residual jumps', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  const result = f.run('disable', { CHECK_RESULT: '1', DELETE_NOOP: '1' });
  assert.notEqual(result.status, 0);
  assert(f.read()['nat:OUTPUT'].includes(jump));
});

test('IPv6 query failure is not evidence of an unsupported backend', t => {
  const f = fixture(t);
  const s = f.read();
  s['ip6:nat:OUTPUT'] = ['-j ADGUARD_REDIRECT_DNS6'];
  s['ip6:nat:ADGUARD_REDIRECT_DNS6'] = ['legacy'];
  f.write(s);
  assert.notEqual(f.run('disable', { CHECK_RESULT: '1', QUERY_RESULT: '1', QUERY_IPV6_ONLY: '1', FAIL_IP6_PROBE: '1' }).status, 0);
  assert(f.read()['ip6:nat:OUTPUT'].includes('-j ADGUARD_REDIRECT_DNS6'));
});

test('cleanup preserves unrelated rules and ignores jump text inside quoted comments', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  const s = f.read();
  const unrelated = '-m comment --comment "text -j ADGUARD_REDIRECT_DNS" -j RETURN';
  s['nat:OUTPUT'].push(unrelated, '-j ADGUARD_REDIRECT_DNS_OTHER');
  f.write(s);
  assert.equal(f.run('disable').status, 0);
  assert.deepEqual(f.read()['nat:OUTPUT'], [unrelated, '-j ADGUARD_REDIRECT_DNS_OTHER']);
});

for (const residual of ['-p udp -j ADGUARD_REDIRECT_DNS', '-g ADGUARD_REDIRECT_DNS']) {
  test('unexpected owned reference requires recovery instead of deleting another rule: ' + residual, t => {
    const f = fixture(t);
    assert.equal(f.run('enable').status, 0);
    const s = f.read();
    s['nat:OUTPUT'].push(residual);
    f.write(s);
    assert.notEqual(f.run('disable').status, 0);
    assert(f.read()['nat:OUTPUT'].includes(residual));
    assert(f.read()['nat:ADGUARD_REDIRECT_DNS'].length > 0);
  });
}

test('diagnose-ipv4 reports backend, OUTPUT order, and exact chain packet counters', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  const verbose = [
    'Chain ADGUARD_REDIRECT_DNS (1 references)',
    '    pkts      bytes target     prot opt in     out     source               destination',
    '      12        960 RETURN     all  --  *      *       0.0.0.0/0            0.0.0.0/0            owner UID match 0 owner GID match 3004',
    '     120       8400 REDIRECT   udp  --  *      *       0.0.0.0/0            0.0.0.0/0            udp dpt:53 redir ports 5591',
    '       5        300 REDIRECT   tcp  --  *      *       0.0.0.0/0            0.0.0.0/0            tcp dpt:53 redir ports 5591',
  ].join('\n');
  const first = f.run('diagnose-ipv4', { IPTABLES_VERSION: 'iptables v1.8.10 (nf_tables)', CHAIN_VERBOSE_OUT: verbose });
  assert.equal(first.status, 0);
  assert.match(first.stdout, /diag_ipv4_iptables_backend=nf_tables\n/);
  assert.match(first.stdout, /diag_ipv4_output_position=first\n/);
  assert.match(first.stdout, /diag_ipv4_owner_bypass_pkts=12\n/);
  assert.match(first.stdout, /diag_ipv4_redirect_pkts=125\n/);

  const s = f.read();
  s['nat:OUTPUT'].unshift('-j OEM_DNS_CHAIN');
  f.write(s);
  const notFirst = f.run('diagnose-ipv4', { IPTABLES_VERSION: 'iptables v1.8.7 (legacy)', CHAIN_VERBOSE_OUT: verbose });
  assert.equal(notFirst.status, 0);
  assert.match(notFirst.stdout, /diag_ipv4_iptables_backend=legacy\n/);
  assert.match(notFirst.stdout, /diag_ipv4_output_position=not_first\n/);

  assert.equal(f.run('disable').status, 0);
  const absent = f.run('diagnose-ipv4', { FAIL_VERSION: '1' });
  assert.equal(absent.status, 0);
  assert.match(absent.stdout, /diag_ipv4_iptables_backend=unknown\n/);
  assert.match(absent.stdout, /diag_ipv4_output_position=absent\n/);
  assert.match(absent.stdout, /diag_ipv4_owner_bypass_pkts=absent\n/);
  assert.match(absent.stdout, /diag_ipv4_redirect_pkts=absent\n/);
});

test('a legacy hotspot PREROUTING redirect is removed instead of being re-enabled', t => {
  const f = fixture(t);
  const seeded = f.read();
  seeded['nat:PREROUTING'] = ['-j ADGUARD_HOTSPOT_DNS'];
  seeded['nat:ADGUARD_HOTSPOT_DNS'] = ['-i ap+ -p udp --dport 53 -j REDIRECT --to-ports 5591'];
  f.write(seeded);
  assert.equal(f.run('enable').status, 0);
  let state = f.read();
  assert.deepEqual(state['nat:PREROUTING'], []);
  assert.equal(state['nat:ADGUARD_HOTSPOT_DNS'], undefined);
  assert.equal(state['nat:OUTPUT'].filter(x => x === jump).length, 1);

  seeded['nat:PREROUTING'] = ['-j ADGUARD_HOTSPOT_DNS'];
  seeded['nat:ADGUARD_HOTSPOT_DNS'] = ['legacy'];
  f.write(seeded);
  assert.equal(f.run('disable').status, 0);
  state = f.read();
  assert.deepEqual(state['nat:PREROUTING'], []);
  assert.equal(state['nat:ADGUARD_HOTSPOT_DNS'], undefined);
});

test('port 853 blocking exports only the resolver and is removed on disable', t => {
  const f = fixture(t);
  const r = f.run('enable', { TEST_BLOCK_DOT_853: 'on' });
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  const expected = [
    '-m owner --uid-owner root --gid-owner net_raw -j RETURN',
    '-p tcp --dport 853 -j REJECT --reject-with tcp-reset',
    '-p udp --dport 853 -j REJECT --reject-with icmp-port-unreachable',
  ];
  const expectedV6 = [
    '-m owner --uid-owner root --gid-owner net_raw -j RETURN',
    '-p tcp --dport 853 -j REJECT --reject-with tcp-reset',
    '-p udp --dport 853 -j REJECT --reject-with icmp6-port-unreachable',
  ];
  assert.deepEqual(state['filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOT']);
  assert.deepEqual(state['filter:ADGUARD_BLOCK_DOT'], expected);
  assert.deepEqual(state['ip6:filter:OUTPUT'], ['-j ADGUARD_BLOCK_DOT']);
  assert.deepEqual(state['ip6:filter:ADGUARD_BLOCK_DOT'], expectedV6);
  assert.equal(f.run('disable').status, 0);
  assert.deepEqual(f.read()['filter:OUTPUT'], []);
  assert.equal(f.read()['filter:ADGUARD_BLOCK_DOT'], undefined);
  assert.deepEqual(f.read()['ip6:filter:OUTPUT'], []);
  assert.equal(f.read()['ip6:filter:ADGUARD_BLOCK_DOT'], undefined);
});

test('port 853 blocking is opt-in and suppressed while a VPN proxy is active', t => {
  const f = fixture(t);
  assert.equal(f.run('enable').status, 0);
  assert.deepEqual(f.read()['filter:OUTPUT'], []);
  f.vpn('netproxy_tun');
  assert.equal(f.run('enable', { TEST_BLOCK_DOT_853: 'on' }).status, 0);
  assert.deepEqual(f.read()['filter:OUTPUT'], []);
});

test('a failed port 853 rule keeps DNS takeover and leaves no block chain', t => {
  const f = fixture(t);
  const r = f.run('enable', { TEST_BLOCK_DOT_853: 'on', FAIL_DOT_RULE: '1' });
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  assert.deepEqual(state['filter:OUTPUT'], []);
  assert.equal(state['filter:ADGUARD_BLOCK_DOT'], undefined);
  assert.equal(state['nat:OUTPUT'].filter(x => x === jump).length, 1);
});

test('a failed IPv6 853 rule removes both block chains and keeps DNS takeover', t => {
  const f = fixture(t);
  const r = f.run('enable', { TEST_BLOCK_DOT_853: 'on', FAIL_IP6_DOT_RULE: '1' });
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  assert.deepEqual(state['filter:OUTPUT'], []);
  assert.equal(state['filter:ADGUARD_BLOCK_DOT'], undefined);
  assert.deepEqual(state['ip6:filter:OUTPUT'], []);
  assert.equal(state['ip6:filter:ADGUARD_BLOCK_DOT'], undefined);
  assert.equal(state['nat:OUTPUT'].filter(x => x === jump).length, 1);
});

for (const [ipRoute, expected] of [['default via 192.168.1.1 dev eth0', 'block'], ['', 'none']]) {
  test('unsupported IPv6 NAT falls back to blocking only on a dual-stack network (' + (ipRoute ? 'dual-stack' : 'IPv6-only') + ')', t => {
    const f = fixture(t);
    const r = f.run('enable', { TEST_IPV6_ENABLED: 'true', FAIL_IP6_NAT: '1', IP_ROUTE_OUTPUT: ipRoute });
    assert.equal(r.status, 0, r.stderr);
    const state = f.read();
    assert.equal(state['nat:OUTPUT'].filter(x => x === jump).length, 1, 'IPv4 takeover must stay active');
    if (expected === 'block') {
      assert.deepEqual(state['ip6:filter:OUTPUT'], ['-j ADGUARD_BLOCK_DNS']);
      assert(state['ip6:filter:ADGUARD_BLOCK_DNS'].some(x => x.includes('--dport 53')));
      assert.equal(state['ip6:filter:ADGUARD_BLOCK_DNS'][0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
      assert.equal(state['ip6:nat:ADGUARD_REDIRECT_DNS6'], undefined);
    } else {
      assert.deepEqual(state['ip6:filter:OUTPUT'], []);
      assert.equal(state['ip6:nat:ADGUARD_REDIRECT_DNS6'], undefined);
    }
    assert.equal(f.run('disable').status, 0);
  });
}

test('IPv6 redirection needs a live local listener and drops a stale jump', t => {
  const f = fixture(t);
  const ready = f.run('enable', { TEST_IPV6_ENABLED: 'true' });
  assert.equal(ready.status, 0, ready.stderr);
  assert.equal(f.read()['ip6:nat:OUTPUT'].filter(x => x === '-j ADGUARD_REDIRECT_DNS6').length, 1);

  // The core restarted without an IPv6 listener: never point DNS at it.
  const stale = f.run('enable', { TEST_IPV6_ENABLED: 'true', ABP_PROC_DIR: shellPath(path.join(f.dir, 'no-proc')) });
  assert.equal(stale.status, 0, stale.stderr);
  assert.equal(f.read()['ip6:nat:OUTPUT'].filter(x => x === '-j ADGUARD_REDIRECT_DNS6').length, 0);
  assert.equal(f.read()['ip6:nat:ADGUARD_REDIRECT_DNS6'], undefined);
});

test('IPv6 redirect targets the [::1] listener and exempts the resolver', t => {
  const f = fixture(t);
  const r = f.run('enable', { TEST_IPV6_ENABLED: 'true' });
  assert.equal(r.status, 0, r.stderr);
  const chain = f.read()['ip6:nat:ADGUARD_REDIRECT_DNS6'];
  assert.equal(chain[0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
  assert(chain.includes('-p udp --dport 53 -j DNAT --to-destination [::1]:5591'), JSON.stringify(chain));
  assert(chain.includes('-p tcp --dport 53 -j DNAT --to-destination [::1]:5591'), JSON.stringify(chain));
  // IPv4 keeps using REDIRECT to the local listener port.
  const v4 = f.read()['nat:ADGUARD_REDIRECT_DNS'];
  assert(v4.some(x => x.includes('-p udp --dport 53 -j REDIRECT --to-ports 5591')), JSON.stringify(v4));
  assert.equal(v4[0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
});

test('IPv6 block mode exempts the resolver before rejecting port 53', t => {
  const f = fixture(t);
  const r = f.run('enable', { TEST_IPV6_ENABLED: 'true', TEST_IPV6_BLOCK: 'true' });
  assert.equal(r.status, 0, r.stderr);
  const chain = f.read()['ip6:filter:ADGUARD_BLOCK_DNS'];
  assert.equal(chain[0], '-m owner --uid-owner root --gid-owner net_raw -j RETURN');
  assert(chain.includes('-p udp --dport 53 -j REJECT --reject-with icmp6-port-unreachable'), JSON.stringify(chain));
  assert(chain.includes('-p tcp --dport 53 -j REJECT --reject-with tcp-reset'), JSON.stringify(chain));
});

test('per-app TPROXY capability no longer depends on ip rule dport support', t => {
  const f = fixture(t);
  // The ip stub fails every `ip rule` call: Android's iproute2 cannot add
  // dport rules, so the probe must not rely on that syntax at all.
  const r = f.run('enable', { TEST_PER_APP_TPROXY: 'on', ABP_DEV_TUN: f.tun() });
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  assert.deepEqual(state['nat:OUTPUT'], []);
  assert.equal(state['nat:ADGUARD_REDIRECT_DNS'], undefined);
  assert.deepEqual(state['mangle:PREROUTING'], ['-j ADGUARD_TPROXY_DNS']);
  const chain = state['mangle:ADGUARD_TPROXY_DNS'];
  assert(!chain.some(rule => rule.includes('-m owner')));
  assert(chain.includes('-i lo -p udp --dport 53 -j TPROXY --on-ip 127.0.0.1 --on-port 5592 --tproxy-mark 0x10000000/0x10000000'));
  assert(chain.includes('-i lo -p tcp --dport 53 -j TPROXY --on-ip 127.0.0.1 --on-port 5592 --tproxy-mark 0x10000000/0x10000000'));
});

test('per-app TPROXY falls back to REDIRECT when the fail-open TUN is missing', t => {
  const f = fixture(t);
  const r = f.run('enable', { TEST_PER_APP_TPROXY: 'on', ABP_DEV_TUN: '/nonexistent/tun' });
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  assert.equal(state['nat:OUTPUT'].filter(x => x === jump).length, 1);
  assert.equal(state['mangle:ADGUARD_TPROXY_DNS'], undefined);
  assert.deepEqual(state['mangle:PREROUTING'], []);
});
