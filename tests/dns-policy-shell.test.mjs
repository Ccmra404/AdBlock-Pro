import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { shellPath } from './shell-fixture.mjs';

const bind = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const start = bind.indexOf('dns_policy_json=');
const end = bind.indexOf('observe_restore()', start);
const functions = bind.slice(start, end);
const initialJson = `{
  "version": 1,
  "dns": {
    "listen_udp": "127.0.0.1:5591",
    "upstream_dns": [
      "223.5.5.5:53"
    ],
    "upstream_mode": "load_balance",
    "block_mode": "ip",
    "cache_size": 4096
  },
  "querylog": {
    "enabled": false
  }
}
`;
function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), 'abp-policy-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const agh = path.join(dir, 'agh');
  mkdirSync(path.join(agh, 'bin'), { recursive: true });
  mkdirSync(path.join(agh, 'scripts'), { recursive: true });
  const bb = path.join(dir, 'bb');
  writeFileSync(bb, '#!/bin/sh\nexec "$@"\n');
  chmodSync(bb, 0o755);
  const tool = path.join(agh, 'scripts/tool.sh');
  writeFileSync(tool, `#!/bin/bash\nprintf '%s\\n' "$1" >> '${shellPath(path.join(dir, 'tool.log'))}'\nif [ "$1" = start ] && [ -f '${shellPath(path.join(dir, 'fail-start'))}' ]; then rm -f '${shellPath(path.join(dir, 'fail-start'))}'; exit 1; fi\nexit 0\n`);
  chmodSync(tool, 0o755);
  const engine = path.join(agh, 'bin/abp-dns');
  writeFileSync(engine, `#!/bin/bash\n[ "$1" = -check-config ] || exit 0\ngrep -Eq '"block_mode"[[:space:]]*:[[:space:]]*"(ip|nxdomain|refused)"' "$3"\n`);
  chmodSync(engine, 0o755);
  writeFileSync(path.join(agh, 'abp-dns.json'), initialJson);
  writeFileSync(path.join(agh, 'settings.conf'), 'block_dot_853=off\nredir_port=5591\n');
  const script = path.join(dir, 'policy.sh');
  writeFileSync(script, `#!/bin/bash\nAGH='${shellPath(agh)}'\nSTATE='${shellPath(path.join(dir, 'state'))}'\nBB='${shellPath(bb)}'\nRUNNING='${shellPath(path.join(dir, 'running'))}'\nis_our_process() { [ -n "$1" ] && [ -f "$RUNNING" ]; }\n${functions}\ncase "$1" in\n  info) read_dns_policy; print_dns_policy ;;\n  apply) shift; apply_dns_policy "$@" ;;\nesac\n`);
  chmodSync(script, 0o755);
  const run = (args, envExtra) => spawnSync('bash', [shellPath(script), ...args], {
    encoding: 'utf8',
    env: envExtra ? { ...process.env, ...envExtra } : process.env,
  });
  return {
    dir,
    agh,
    run: (...args) => run(args),
    runWithEnv: (envExtra, ...args) => run(args, envExtra),
    toolLog: path.join(dir, 'tool.log'),
    running: path.join(dir, 'running'),
    failStart: path.join(dir, 'fail-start'),
  };
}
const readJson = f => JSON.parse(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'));
const readSettings = f => readFileSync(path.join(f.agh, 'settings.conf'), 'utf8');

test('policy info reports defaults and reads existing keys', t => {
  const f = fixture(t);
  let r = f.run('info');
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /^available=1$/m);
  assert.match(r.stdout, /^block_mode=ip$/m);
  assert.match(r.stdout, /^optimistic_cache=on$/m);
  assert.match(r.stdout, /^block_doh_canary=off$/m);
  assert.match(r.stdout, /^block_dot_853=off$/m);
  writeFileSync(path.join(f.agh, 'abp-dns.json'), JSON.stringify({ dns: { block_mode: 'refused', optimistic_cache: false, block_doh_canary: true } }, null, 2));
  writeFileSync(path.join(f.agh, 'settings.conf'), 'block_dot_853=on\n');
  r = f.run('info');
  assert.match(r.stdout, /^block_mode=refused$/m);
  assert.match(r.stdout, /^optimistic_cache=off$/m);
  assert.match(r.stdout, /^block_doh_canary=on$/m);
  assert.match(r.stdout, /^block_dot_853=on$/m);
});

test('saving inserts the missing policy keys and keeps the JSON valid', t => {
  const f = fixture(t);
  const r = f.run('apply', 'nxdomain', 'on', 'on', 'on');
  assert.equal(r.status, 0, r.stderr);
  const json = readJson(f);
  assert.equal(json.dns.block_mode, 'nxdomain');
  assert.equal(json.dns.optimistic_cache, true);
  assert.equal(json.dns.block_doh_canary, true);
  assert.equal(json.dns.cache_size, 4096);
  assert.equal(json.querylog.enabled, false);
  assert.match(readSettings(f), /^block_dot_853=on$/m);
  assert.match(readSettings(f), /^redir_port=5591$/m);
});

test('saving replaces existing keys without leaving trailing commas', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.agh, 'abp-dns.json'), `{
  "dns": {
    "upstream_dns": ["1.1.1.1:53"],
    "block_mode": "ip",
    "optimistic_cache": false,
    "block_doh_canary": false
  },
  "querylog": {"enabled": true}
}
`);
  const r = f.run('apply', 'refused', 'on', 'off', 'off');
  assert.equal(r.status, 0, r.stderr);
  const json = readJson(f);
  assert.equal(json.dns.block_mode, 'refused');
  assert.equal(json.dns.optimistic_cache, true);
  assert.equal(json.dns.block_doh_canary, false);
  assert.equal(json.querylog.enabled, true);
});

test('invalid values and invalid configs never modify either file', t => {
  const f = fixture(t);
  const jsonBefore = readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8');
  const settingsBefore = readSettings(f);
  let r = f.run('apply', 'bogus', 'on', 'off', 'off');
  assert.notEqual(r.status, 0);
  r = f.run('apply', 'ip', 'maybe', 'off', 'off');
  assert.notEqual(r.status, 0);
  assert.equal(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), jsonBefore);
  assert.equal(readSettings(f), settingsBefore);
  writeFileSync(path.join(f.agh, 'bin/abp-dns'), '#!/bin/sh\nexit 1\n');
  chmodSync(path.join(f.agh, 'bin/abp-dns'), 0o755);
  r = f.run('apply', 'ip', 'on', 'off', 'on');
  assert.notEqual(r.status, 0);
  assert.equal(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), jsonBefore);
  assert.equal(readSettings(f), settingsBefore);
});

test('a running resolver is stopped and started so the new policy takes effect', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.agh, 'bin/agh.pid'), '123\n');
  writeFileSync(f.running, '');
  const r = f.run('apply', 'ip', 'off', 'off', 'on');
  assert.equal(r.status, 0, r.stderr);
  assert.deepEqual(readFileSync(f.toolLog, 'utf8').trim().split(/\r?\n/), ['stop', 'start']);
  assert.equal(readJson(f).dns.optimistic_cache, false);
});

test('a failed restart restores the previous policy and tries the old configuration again', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.agh, 'bin/agh.pid'), '123\n');
  writeFileSync(f.running, '');
  writeFileSync(f.failStart, '');
  const jsonBefore = readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8');
  const settingsBefore = readSettings(f);
  const r = f.run('apply', 'refused', 'off', 'on', 'on');
  assert.notEqual(r.status, 0);
  assert.equal(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), jsonBefore);
  assert.equal(readSettings(f), settingsBefore);
  assert.deepEqual(readFileSync(f.toolLog, 'utf8').trim().split(/\r?\n/), ['stop', 'start', 'start']);
  assert.equal(existsSync(path.join(f.dir, 'state')), false);
});

test('aaaa_policy defaults off, persists nodata_all, and is preserved by legacy 4-arg apply', t => {
  const f = fixture(t);
  let r = f.run('info');
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /^aaaa_policy=off$/m);

  r = f.run('apply', 'ip', 'on', 'off', 'off', 'nodata_all');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(readJson(f).dns.aaaa_policy, 'nodata_all');
  assert.match(f.run('info').stdout, /^aaaa_policy=nodata_all$/m);

  // Legacy 4-argument caller must not wipe an existing nodata_all value.
  r = f.run('apply', 'nxdomain', 'on', 'off', 'off');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(readJson(f).dns.block_mode, 'nxdomain');
  assert.equal(readJson(f).dns.aaaa_policy, 'nodata_all');

  // Invalid value must fail closed without mutating config.
  r = f.run('apply', 'ip', 'on', 'off', 'off', 'suppress_blocked');
  assert.notEqual(r.status, 0);
  assert.equal(readJson(f).dns.aaaa_policy, 'nodata_all');

  // ipv4_preferred persists and reads back cleanly.
  r = f.run('apply', 'ip', 'on', 'off', 'off', 'ipv4_preferred');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(readJson(f).dns.aaaa_policy, 'ipv4_preferred');
  assert.match(f.run('info').stdout, /^aaaa_policy=ipv4_preferred$/m);
});

test('bootstrap JSON helper handles minified abp-dns.json and fails closed on helper error', t => {
  const f = fixture(t);
  writeFileSync(
    path.join(f.agh, 'abp-dns.json'),
    '{"version":1,"dns":{"listen_udp":"127.0.0.1:5591","block_mode":"nxdomain","optimistic_cache":false,"block_doh_canary":true,"aaaa_policy":"nodata_all"},"other":{"block_mode":"refused"}}',
  );
  const helper = path.join(f.dir, 'mock-bootstrap');
  writeFileSync(
    helper,
    `#!/bin/bash
cmd="$1"; shift
case "$cmd" in
  dns-policy-read)
    printf 'block_mode=nxdomain\\noptimistic_cache=off\\nblock_doh_canary=on\\naaaa_policy=nodata_all\\n'
    ;;
  dns-policy-patch)
    [ -z "$FAIL_HELPER" ] || exit 1
    cat <<JSON
{
  "version": 1,
  "dns": {
    "listen_udp": "127.0.0.1:5591",
    "block_mode": "$1",
    "optimistic_cache": $2,
    "block_doh_canary": $3,
    "aaaa_policy": "$4"
  }
}
JSON
    ;;
  *) exit 2 ;;
esac
`,
  );
  chmodSync(helper, 0o755);

  const env = { BOOTSTRAP: shellPath(helper) };
  let r = f.runWithEnv(env, 'info');
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /^block_mode=nxdomain$/m);
  assert.match(r.stdout, /^optimistic_cache=off$/m);
  assert.match(r.stdout, /^block_doh_canary=on$/m);
  assert.match(r.stdout, /^aaaa_policy=nodata_all$/m);

  r = f.runWithEnv(env, 'apply', 'refused', 'on', 'off', 'on', 'off');
  assert.equal(r.status, 0, r.stderr);
  assert.equal(readJson(f).dns.block_mode, 'refused');
  assert.equal(readJson(f).dns.optimistic_cache, true);
  assert.equal(readJson(f).dns.block_doh_canary, false);
  assert.equal(readJson(f).dns.aaaa_policy, 'off');

  const before = readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8');
  r = f.runWithEnv({ ...env, FAIL_HELPER: '1' }, 'apply', 'ip', 'off', 'on', 'off', 'nodata_all');
  assert.notEqual(r.status, 0);
  assert.equal(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), before);
});
