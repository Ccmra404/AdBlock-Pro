import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, chmodSync, mkdtempSync, mkdirSync, rmSync, copyFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';

// Per-app DNS TPROXY: policy routing + mangle TPROXY when the kernel supports
// it, with a smooth fallback to the stable nat REDIRECT chain otherwise.

const original = readFileSync(new URL('../scripts/iptables.sh', import.meta.url), 'utf8');
const iptablesMock = [
  '#!/usr/bin/env node',
  "const fs = require('node:fs');",
  "const file = process.env.FIREWALL_TEST_STATE;",
  "const data = JSON.parse(fs.readFileSync(file, 'utf8'));",
  "const ipv6 = /[\\\\/]ip6tables$/.test(process.argv[1]);",
  "if (process.env.FAIL_IP6_NAT === '1' && ipv6 && process.argv.slice(2).join(' ').includes('-t nat')) { console.error(\"ip6tables: can't initialize ip6tables table `nat': Table does not exist (do you need to insmod?)\"); process.exit(3); }",
  "let args = process.argv.slice(2);",
  "if (args[0] === '--version') { console.log('iptables v1.8.10 (nf_tables)'); process.exit(0); }",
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
  "  if (Object.keys(data).filter(sameFamily).some(k => data[k].some(line => line === '-j ' + chain))) fail();",
  "  delete data[key]; ok();",
  "}",
  "if (action === '-A' || action === '-I') {",
  "  if (!data[key]) fail();",
  "  if (process.env.FAIL_TPROXY === '1' && rule.includes('-j TPROXY')) fail();",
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

const ipMock = [
  '#!/usr/bin/env node',
  "const fs = require('node:fs');",
  "const stateFile = process.env.IP_TEST_STATE;",
  "const logFile = process.env.IP_TEST_LOG;",
  "const data = JSON.parse(fs.readFileSync(stateFile, 'utf8'));",
  "let args = process.argv.slice(2);",
  "fs.appendFileSync(logFile, args.join(' ') + '\\n');",
  "if (args[0] === '-4' || args[0] === '-6') args = args.slice(1);",
  "const save = () => fs.writeFileSync(stateFile, JSON.stringify(data));",
  "const value = flag => args[args.indexOf(flag) + 1];",
  "if (args[0] === 'route' && args[1] === 'show') {",
  "  const table = args.includes('table') ? value('table') : '';",
  "  for (const r of data.routes) {",
  "    const norm = r.replace(/^route (?:replace|add) /, '');",
  "    if (!table || table === 'all' || r.includes('table ' + table)) console.log(norm);",
  "  }",
  "  process.exit(0);",
  "}",
  "if (args[0] === 'rule' && args[1] === 'add') {",
  "  if (process.env.FAIL_IP_RULE === '1') process.exit(1);",
  "  data.rules.push({ priority: value('priority'), args: args.join(' ') });",
  "  save(); process.exit(0);",
  "}",
  "if (args[0] === 'rule' && args[1] === 'del') {",
  "  if (process.env.FAIL_IP_RULE_DEL === '1') process.exit(1);",
  "  const priority = value('priority');",
  "  const table = args.includes('table') ? value('table') : (args.includes('lookup') ? value('lookup') : null);",
  "  const i = data.rules.findIndex(r => r.priority === priority && (!table || r.args.includes('lookup ' + table) || r.args.includes('table ' + table)));",
  "  if (i < 0) process.exit(1);",
  "  data.rules.splice(i, 1); save(); process.exit(0);",
  "}",
  "if (args[0] === 'route' && (args[1] === 'replace' || args[1] === 'add')) {",
  "  if (process.env.FAIL_IP_ROUTE === '1') process.exit(1);",
  "  data.routes.push(args.join(' ')); save(); process.exit(0);",
  "}",
  "if (args[0] === 'route' && args[1] === 'del') {",
  "  const table = value('table');",
  "  const dest = args[2] === 'local' ? args[3] : '';",
  "  const i = data.routes.findIndex(r => r.includes('table ' + table) && (!dest || r.includes('local ' + dest + ' ')));",
  "  if (i < 0) process.exit(1);",
  "  data.routes.splice(i, 1); save(); process.exit(0);",
  "}",
  "process.exit(0);",
].join('\n') + '\n';

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-tproxy-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const config = {
    'nat:OUTPUT': [], 'nat:PREROUTING': [],
    'filter:OUTPUT': [], 'filter:PREROUTING': [],
    'mangle:OUTPUT': [], 'mangle:PREROUTING': [],
    'ip6:nat:OUTPUT': [], 'ip6:filter:OUTPUT': [],
    'ip6:nat:PREROUTING': [], 'ip6:filter:PREROUTING': [],
  };
  const firewallState = path.join(dir, 'firewall.json');
  const ipState = path.join(dir, 'ip.json');
  const ipLog = path.join(dir, 'ip.log');
  writeFileSync(firewallState, JSON.stringify(config));
  writeFileSync(ipState, JSON.stringify({ rules: [], routes: [] }));
  writeFileSync(ipLog, '');
  const executable = path.join(dir, 'iptables');
  writeFileSync(executable, iptablesMock);
  chmodSync(executable, 0o755);
  const ip6 = path.join(dir, 'ip6tables');
  copyFileSync(executable, ip6);
  chmodSync(ip6, 0o755);
  const ip = path.join(dir, 'ip');
  writeFileSync(ip, ipMock);
  chmodSync(ip, 0o755);
  const excluded = path.join(dir, 'app-exclusions.txt');
  const helper = path.join(dir, 'app-filter');
  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\nexec "$@"\n');
  chmodSync(busybox, 0o755);
  writeFileSync(helper, '#!/bin/sh\n[ "$1" = uids ] || exit 2\nprintf "%s" "$TEST_APP_UIDS"\n');
  chmodSync(helper, 0o755);
  const stateDir = path.join(dir, 'state');
  mkdirSync(stateDir, { recursive: true });
  const proc = path.join(dir, 'proc');
  mkdirSync(path.join(proc, 'net'), { recursive: true });
  writeFileSync(path.join(proc, 'net/udp6'), '');
  const logFile = path.join(dir, 'firewall.log');
  writeFileSync(logFile, '');
  const tun = path.join(dir, 'tun');
  writeFileSync(tun, '');
  function makeBinary(name, body) {
    const file = path.join(dir, name);
    writeFileSync(file, body);
    chmodSync(file, 0o755);
    return shellPath(file);
  }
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
    'ignore_dest_list="${TEST_IGNORE_DEST:-}"',
    'ignore_src_list="${TEST_IGNORE_SRC:-}"',
    'log() { printf "%s\\n" "$1" >> "$FIREWALL_LOG"; }',
    original.replace(/^#![^\n]*\n/, '')
      .replace(/^\. \/data\/adb\/adblockpro\/(?:settings.conf|scripts\/base.sh)\r?$/gm, ''),
  ].join('\n'));
  function run(command, extraEnv = {}) {
    return spawnSync(process.env.ABP_FIREWALL_TEST_SHELL || 'bash', [shellPath(wrapper), command], {
      encoding: 'utf8',
      env: { ...process.env, PATH: dir + path.delimiter + process.env.PATH,
        FIREWALL_TEST_STATE: firewallState, IP_TEST_STATE: ipState, IP_TEST_LOG: ipLog,
        FIREWALL_LOG: logFile, BB: shellPath(busybox), ABP_APP_FILTER: shellPath(helper),
        ABP_APP_EXCLUSIONS: shellPath(excluded), ABP_STATE_DIR: shellPath(stateDir),
        ABP_PROC_DIR: shellPath(proc), ABP_DEV_TUN: shellPath(tun),
        ABP_BOOTSTRAP_BIN: path.join(dir, 'absent-bootstrap'),
        ...extraEnv },
    });
  }
  return {
    run,
    dir,
    proc,
    firewallState,
    makeBinary,
    exclude: () => writeFileSync(excluded, '0:com.example.excluded\n'),
    read: () => JSON.parse(readFileSync(firewallState, 'utf8')),
    writeFirewall: state => writeFileSync(firewallState, JSON.stringify(state)),
    ipState: () => JSON.parse(readFileSync(ipState, 'utf8')),
    writeIp: state => writeFileSync(ipState, JSON.stringify(state)),
    ipLog: () => readFileSync(ipLog, 'utf8'),
    log: () => readFileSync(logFile, 'utf8'),
  };
}

const redirectJump = '-j ADGUARD_REDIRECT_DNS';

test('per-app TPROXY installs the mangle chain and leaves policy rules to abp-dns', t => {
  const f = fixture(t);
  f.exclude();
  const probe = f.makeBinary('abp-dns', '#!/bin/sh\n[ "$1" = -probe-netlink-rule ] || exit 2\nexit 0\n');
  const r = f.run('enable', { TEST_PER_APP_TPROXY: 'on', TEST_APP_UIDS: '10123\n', ABP_DNS_BIN: probe });
  assert.equal(r.status, 0, r.stderr);

  const state = f.read();
  // No nat REDIRECT takeover once TPROXY owns port 53.
  assert.deepEqual(state['nat:OUTPUT'], []);
  assert.equal(state['nat:ADGUARD_REDIRECT_DNS'], undefined);
  assert.deepEqual(state['mangle:PREROUTING'], ['-j ADGUARD_TPROXY_DNS']);

  const chain = state['mangle:ADGUARD_TPROXY_DNS'];
  assert(!chain.some(rule => rule.includes('-m owner')), 'PREROUTING chain must not contain xt_owner rules');
  assert(chain.includes('-i lo -p udp --dport 53 -j TPROXY --on-ip 127.0.0.1 --on-port 5592 --tproxy-mark 0x10000000/0x10000000'));
  assert(chain.includes('-i lo -p tcp --dport 53 -j TPROXY --on-ip 127.0.0.1 --on-port 5592 --tproxy-mark 0x10000000/0x10000000'));

  const ip = f.ipState();
  // Android's iproute2 rejects `ip rule ... dport`; the core owns these rules.
  assert.deepEqual(ip.rules, [], 'the script must not install policy rules');
  assert(ip.routes.includes('route replace local 0.0.0.0/0 dev lo src 127.0.0.1 table 236'));
  assert(!f.ipLog().includes(' dport '), 'no iprule dport syntax may be used: ' + f.ipLog());
});

test('re-enabling TPROXY across a soft reboot does not fall back to REDIRECT', t => {
  const f = fixture(t);
  const probe = f.makeBinary('abp-dns', '#!/bin/sh\nexit 0\n');
  let r = f.run('enable', { TEST_PER_APP_TPROXY: 'on', ABP_DNS_BIN: probe });
  assert.equal(r.status, 0, r.stderr);
  // Second enable with ADGUARD_TPROXY_DNS already present in mangle.
  r = f.run('enable', { TEST_PER_APP_TPROXY: 'on', ABP_DNS_BIN: probe });
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  assert.deepEqual(state['mangle:PREROUTING'], ['-j ADGUARD_TPROXY_DNS']);
  assert.equal(state['mangle:ADGUARD_TPROXY_PROBE'], undefined);
  assert.equal(state['nat:ADGUARD_REDIRECT_DNS'], undefined);
});

test('default mode still uses nat REDIRECT', t => {
  const f = fixture(t);
  const r = f.run('enable');
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  assert.equal(state['nat:OUTPUT'].filter(x => x === redirectJump).length, 1);
  assert.equal(state['mangle:ADGUARD_TPROXY_DNS'], undefined);
  assert.equal(f.ipState().rules.length, 0);
});

for (const [name, env] of [
  ['the netlink probe rejects dport rules', { ABP_DNS_BIN: 'binary' }],
  ['the TPROXY target is missing', { FAIL_TPROXY: '1' }],
]) {
  test('falls back to nat REDIRECT when ' + name, t => {
    const f = fixture(t);
    const extra = env.ABP_DNS_BIN === 'binary'
      ? { ABP_DNS_BIN: f.makeBinary('abp-dns', '#!/bin/sh\nexit 1\n') }
      : env;
    const r = f.run('enable', { TEST_PER_APP_TPROXY: 'on', ...extra });
    assert.equal(r.status, 0, r.stderr);
    const state = f.read();
    assert.equal(state['nat:OUTPUT'].filter(x => x === redirectJump).length, 1);
    assert.equal(state['mangle:ADGUARD_TPROXY_DNS'], undefined);
    assert.match(f.log(), /falling back|回退/);
    assert.deepEqual(f.ipState().rules, [], 'no policy rule may survive a failed probe');
    assert.deepEqual(f.ipState().routes, [], 'no proxy-table route may survive a failed probe');
  });
}

test('a route that cannot be installed rolls the takeover back instead of black-holing DNS', t => {
  const f = fixture(t);
  const r = f.run('enable', { TEST_PER_APP_TPROXY: 'on', FAIL_IP_ROUTE: '1' });
  assert.notEqual(r.status, 0);
  const state = f.read();
  assert.deepEqual(state['nat:OUTPUT'], []);
  assert.equal(state['mangle:ADGUARD_TPROXY_DNS'], undefined);
  assert.deepEqual(f.ipState().routes, []);
});

test('per-app TPROXY works without /dev/net/tun and detects missing table 236 route or CLAT-only IPv4 defaults', t => {
  const f = fixture(t);
  const r = f.run('enable', { TEST_PER_APP_TPROXY: 'on', ABP_DEV_TUN: '/nonexistent/tun' });
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(f.read()['mangle:PREROUTING'], ['-j ADGUARD_TPROXY_DNS']);
  assert.equal(f.run('status').status, 0);

  // Android iproute2 formats `0.0.0.0/0` as `default` in `ip -4 route show table 236`.
  writeFileSync(path.join(f.dir, 'ip.json'), JSON.stringify({ ...f.ipState(), routes: ['local default dev lo scope host src 127.0.0.1 table 236'] }));
  assert.equal(f.run('status').status, 0);

  // If an external VPN wipes table 236 while leaving the mangle jump, status must not claim active takeover.
  writeFileSync(path.join(f.dir, 'ip.json'), JSON.stringify({ ...f.ipState(), routes: [] }));
  assert.equal(f.run('status').status, 1);

  // CLAT-only default routes (v4-*/clat*) must not count as a native IPv4 default route.
  writeFileSync(path.join(f.dir, 'ip.json'), JSON.stringify({ rules: [], routes: ['default dev v4-rmnet_data0 proto static'] }));
  const fwClat = f.run('enable', { TEST_ENABLE_IPV6_DNS: 'true', TEST_BLOCK_IPV6_DNS: 'false' });
  assert.equal(fwClat.status, 0, fwClat.stderr);
  assert.deepEqual(f.read()['ip6:filter:OUTPUT'], []);
});

// tool.sh: in `tproxy` mode the resolver must receive -tproxy-listen only when
// the kernel probe succeeds, so default `redirect` installs stay untouched.
const toolSource = readFileSync(new URL('../scripts/tool.sh', import.meta.url), 'utf8');
function tproxyOptions(t, options = {}) {
  const { mode = 'tproxy', probe = 0, exclude = '', port = '', helperUids = '' } = options;
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-tproxy-opt-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const bin = path.join(dir, 'bin');
  const scripts = path.join(dir, 'scripts');
  mkdirSync(bin);
  mkdirSync(scripts);
  const engine = path.join(bin, 'abp-dns');
  writeFileSync(engine, '#!/bin/sh\n[ "$1" = -probe-netlink-rule ] || exit 2\nexit ' + probe + '\n');
  chmodSync(engine, 0o755);
  const helper = path.join(scripts, 'app-filter.sh');
  writeFileSync(helper, '#!/bin/sh\n[ "$1" = uids ] || exit 2\nprintf "%s" "$HELPER_UIDS"\n');
  chmodSync(helper, 0o755);
  const busybox = path.join(dir, 'busybox');
  writeFileSync(busybox, '#!/bin/sh\nexec "$@"\n');
  chmodSync(busybox, 0o755);
  const start = toolSource.indexOf('tproxy_listen_options() {');
  const end = toolSource.indexOf('\n}\n', start) + 3;
  assert(start >= 0 && end > start, 'tproxy_listen_options moved');
  const script = path.join(dir, 'run.sh');
  writeFileSync(script, [
    '#!/usr/bin/env bash',
    `BIN_DIR='${shellPath(bin)}'`,
    `SCRIPT_DIR='${shellPath(scripts)}'`,
    `BB='${shellPath(busybox)}'`,
    `per_app_dns_mode='${mode}'`,
    `tproxy_port='${port}'`,
    `per_app_exclude_uids='${exclude}'`,
    toolSource.slice(start, end),
    'tproxy_listen_options',
  ].join('\n'));
  chmodSync(script, 0o755);
  const r = spawnSync('bash', [shellPath(script)], { encoding: 'utf8', env: { ...process.env, HELPER_UIDS: helperUids } });
  assert.equal(r.status, 0, r.stderr);
  return r.stdout.trim();
}

test('tool.sh keeps redirect mode free of TPROXY flags', t => {
  assert.equal(tproxyOptions(t, { mode: 'redirect', helperUids: '10123\n' }), '');
});

test('tool.sh passes -tproxy-listen only after a successful kernel probe', t => {
  assert.equal(tproxyOptions(t, { mode: 'tproxy', probe: 0 }), '-tproxy-listen 127.0.0.1:5592');
  assert.equal(tproxyOptions(t, { mode: 'tproxy', probe: 1 }), '', 'failed probe must not announce a transparent port');
});

test('tool.sh forwards excluded UIDs and sanitizes them', t => {
  assert.equal(
    tproxyOptions(t, { mode: 'tproxy', port: '5599', exclude: '10123, 10124 ,bogus' }),
    '-tproxy-listen 127.0.0.1:5599 -tproxy-exclude-uids 10123,10124');
  assert.equal(
    tproxyOptions(t, { mode: 'tproxy', helperUids: '10001\n10002\n' }),
    '-tproxy-listen 127.0.0.1:5592 -tproxy-exclude-uids 10001,10002');
});

test('tool.sh falls back to the default port for invalid values', t => {
  assert.equal(tproxyOptions(t, { mode: 'tproxy', port: 'nodigits' }), '-tproxy-listen 127.0.0.1:5592');
});

test('disable removes the TPROXY chain, legacy policy rules and local route', t => {
  const f = fixture(t);
  f.exclude();
  assert.equal(f.run('enable', { TEST_PER_APP_TPROXY: 'on', TEST_APP_UIDS: '10123\n' }).status, 0);
  const ip = f.ipState();
  // Rules an older build installed with iproute2 must not survive an upgrade,
  // while Android netd system rules sharing priority 11000/12000 must stay intact.
  ip.rules.push({ priority: '11000', args: 'rule add priority 11000 uidrange 10123-10123 dport 53 lookup main' });
  ip.rules.push({ priority: '12000', args: 'rule add priority 12000 uidrange 10000-4294967294 dport 53 lookup 236' });
  ip.rules.push({ priority: '11000', args: 'from all iif lo oif rmnet_data4 uidrange 0-0 lookup rmnet_data4' });
  ip.rules.push({ priority: '12000', args: 'from all iif tun1 lookup local_network' });
  f.writeIp(ip);
  const r = f.run('disable');
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  assert.deepEqual(state['mangle:PREROUTING'], []);
  assert.equal(state['mangle:ADGUARD_TPROXY_DNS'], undefined);
  assert.deepEqual(f.ipState().rules, [
    { priority: '11000', args: 'from all iif lo oif rmnet_data4 uidrange 0-0 lookup rmnet_data4' },
    { priority: '12000', args: 'from all iif tun1 lookup local_network' },
  ]);
  assert.deepEqual(f.ipState().routes, []);
});

test('enable and disable prefer adblock-bootstrap net-reconcile and fall back cleanly', t => {
  const f = fixture(t);
  f.exclude();
  const argLog = path.join(f.dir, 'bootstrap.log');
  const helper = f.makeBinary(
    'adblock-bootstrap',
    `#!/bin/sh\nprintf '%s\\n' "$*" >> '${shellPath(argLog)}'\n[ "\${MOCK_BOOTSTRAP_RC:-0}" = 0 ] || printf 'mock fail\\n' >&2\nexit "\${MOCK_BOOTSTRAP_RC:-0}"\n`,
  );

  // redirect mode forwards ports, owner, multiple UIDs, and ignore lists.
  let r = f.run('enable', {
    ABP_BOOTSTRAP_BIN: helper,
    TEST_PER_APP_TPROXY: 'off',
    TEST_APP_UIDS: '10123\n10124\n',
    TEST_IGNORE_DEST: '10.0.0.0/8 192.168.0.0/16',
    TEST_IGNORE_SRC: '127.0.0.0/8',
  });
  assert.equal(r.status, 0, r.stderr);
  assert.match(f.log(), /Applied ADGUARD_REDIRECT_DNS DNS redirection/);

  // tproxy mode omits --exclude-uid and unused owner flags.
  r = f.run('enable', {
    ABP_BOOTSTRAP_BIN: helper,
    TEST_PER_APP_TPROXY: 'on',
    TEST_APP_UIDS: '10123\n',
  });
  assert.equal(r.status, 0, r.stderr);
  assert.match(f.log(), /Applied per-app TPROXY DNS takeover/);

  // When tproxy capability fails, enable routes to --mode redirect.
  r = f.run('enable', {
    ABP_BOOTSTRAP_BIN: helper,
    TEST_PER_APP_TPROXY: 'on',
    FAIL_TPROXY: '1',
    TEST_APP_UIDS: '10123\n',
  });
  assert.equal(r.status, 0, r.stderr);

  // disable calls net-reconcile off and still clears legacy table 100 route + ip rules.
  const ip = f.ipState();
  ip.rules.push({ priority: '11000', args: 'rule add priority 11000 lookup main' });
  ip.rules.push({ priority: '12000', args: 'rule add priority 12000 lookup 236' });
  ip.routes.push('route replace local 0.0.0.0/0 dev lo table 100');
  f.writeIp(ip);
  r = f.run('disable', { ABP_BOOTSTRAP_BIN: helper });
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(f.ipState().rules, []);
  assert.deepEqual(f.ipState().routes, []);

  const calls = readFileSync(argLog, 'utf8').trim().split('\n');
  const backboneCalls = calls.filter(c => /--mode (redirect|tproxy|off)\b/.test(c));
  assert.equal(
    backboneCalls[0],
    'net-reconcile --mode redirect --redir-port 5591 --adg-user root --adg-group net_raw --iptables-bin iptables --ip-bin ip --exclude-uid 10123 --exclude-uid 10124 --ignore-dest 10.0.0.0/8 --ignore-dest 192.168.0.0/16 --ignore-src 127.0.0.0/8',
  );
  assert.equal(
    backboneCalls[1],
    'net-reconcile --mode tproxy --tproxy-port 5592 --iptables-bin iptables --ip-bin ip',
  );
  assert.equal(
    backboneCalls[2],
    'net-reconcile --mode redirect --redir-port 5591 --adg-user root --adg-group net_raw --iptables-bin iptables --ip-bin ip --exclude-uid 10123',
  );
  assert.equal(
    backboneCalls[3],
    'net-reconcile --mode off --iptables-bin iptables --ip-bin ip',
  );

  // Older helper returning non-zero falls back to shell on redirect, tproxy, and disable.
  r = f.run('enable', {
    ABP_BOOTSTRAP_BIN: helper,
    MOCK_BOOTSTRAP_RC: '2',
    TEST_PER_APP_TPROXY: 'off',
    TEST_APP_UIDS: '10123\n',
  });
  assert.equal(r.status, 0, r.stderr);
  assert(f.read()['nat:OUTPUT'].includes(redirectJump));
  assert.match(f.log(), /net-reconcile redirect exited 2 \(mock fail\); falling back to shell/);

  r = f.run('enable', {
    ABP_BOOTSTRAP_BIN: helper,
    MOCK_BOOTSTRAP_RC: '2',
    TEST_PER_APP_TPROXY: 'on',
    TEST_APP_UIDS: '10123\n',
  });
  assert.equal(r.status, 0, r.stderr);
  assert(f.read()['mangle:PREROUTING'].includes('-j ADGUARD_TPROXY_DNS'));

  r = f.run('disable', { ABP_BOOTSTRAP_BIN: helper, MOCK_BOOTSTRAP_RC: '2' });
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(f.read()['mangle:PREROUTING'], []);
  assert.deepEqual(f.read()['nat:OUTPUT'], []);
});

test('GKI missing ip6table_nat uses IPv6 per-app TPROXY when listener and netlink probe succeed, and cleans up on disable', t => {
  const f = fixture(t);
  const fw = f.read();
  fw['ip6:mangle:OUTPUT'] = [];
  fw['ip6:mangle:PREROUTING'] = [];
  f.writeFirewall(fw);

  const probe = f.makeBinary('abp-dns', [
    '#!/bin/sh',
    'case "$1" in',
    '  -probe-netlink-rule) exit "${FAIL_NETLINK4:-0}" ;;',
    '  -probe-netlink-rule6) exit "${FAIL_NETLINK6:-0}" ;;',
    'esac',
    'exit 1',
  ].join('\n'));

  // 15D8 hex = 5592 (default tproxy_port).
  writeFileSync(path.join(f.proc, 'net/udp6'), [
    '  sl  local_address                         remote_address                        st',
    '   0: 00000000000000000000000001000000:15D8 00000000000000000000000000000000:0000 07',
    '',
  ].join('\n'));

  let r = f.run('enable', {
    ABP_DNS_BIN: probe,
    TEST_PER_APP_TPROXY: 'on',
    TEST_IPV6_ENABLED: 'true',
    TEST_IPV6_BLOCK: 'false',
    FAIL_IP6_NAT: '1',
  });
  assert.equal(r.status, 0, r.stderr);
  const state = f.read();
  assert(state['ip6:mangle:PREROUTING'].includes('-j ADGUARD_TPROXY_DNS6'));
  assert(state['ip6:mangle:ADGUARD_TPROXY_DNS6'].some(x => x.includes('-p udp --dport 53 -j TPROXY --on-ip ::1 --on-port 5592')));
  assert(state['ip6:mangle:ADGUARD_TPROXY_DNS6'].some(x => x.includes('-p tcp --dport 53 -j TPROXY --on-ip ::1 --on-port 5592')));
  assert.equal(state['ip6:filter:ADGUARD_BLOCK_DNS'], undefined);
  assert(f.ipState().routes.some(x => x.includes('local ::/0 dev lo table 236')));
  assert.equal(f.run('status').status, 0);
  const diag = f.run('diagnose-ipv6', { TEST_IPV6_ENABLED: 'true', FAIL_IP6_NAT: '1' });
  assert.match(diag.stdout, /diag_ipv6_nat_table=unsupported/);
  assert.match(diag.stdout, /diag_ipv6_tproxy=present/);

  r = f.run('disable', { ABP_DNS_BIN: probe, FAIL_IP6_NAT: '1' });
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(f.read()['ip6:mangle:PREROUTING'], []);
  assert.equal(f.read()['ip6:mangle:ADGUARD_TPROXY_DNS6'], undefined);
  assert.deepEqual(f.ipState().routes, []);

  // When -probe-netlink-rule6 fails without an IPv4 default route, IPv6 DNS stays untouched (fail-open).
  r = f.run('enable', {
    ABP_DNS_BIN: probe,
    TEST_PER_APP_TPROXY: 'on',
    TEST_IPV6_ENABLED: 'true',
    TEST_IPV6_BLOCK: 'false',
    FAIL_IP6_NAT: '1',
    FAIL_NETLINK6: '1',
  });
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(f.read()['ip6:mangle:PREROUTING'], []);
  assert.equal(f.read()['ip6:mangle:ADGUARD_TPROXY_DNS6'], undefined);
});
