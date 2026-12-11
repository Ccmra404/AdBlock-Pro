import test from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';
const shPath = value => shellPath(value).replace(/^\/([a-z])\//, '/mnt/$1/');
const runtimeSettings = readFileSync(new URL('../settings.conf', import.meta.url), 'utf8');

function fixture(t, options = {}) {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const busyboxPath = root.paths.Magisk;
  let busybox = readFileSync(busyboxPath, 'utf8');
  busybox = busybox.replace('flock) shift; [ "$1" != -n ] || shift; shift; exec "$@" ;;', 'flock) shift; exec /usr/bin/flock "$@" ;;');
  writeFileSync(busyboxPath, busybox);
  writeFileSync(root.compatFile, readFileSync(root.compatFile, 'utf8').replaceAll('/c/', '/mnt/c/'));
  const agh = path.join(root.dir, 'agh'), state = path.join(root.dir, 'state');
  const download = path.join(root.dir, 'Download/AdBlock Pro');
  const put = (file, text) => { mkdirSync(path.dirname(file), { recursive: true }); writeFileSync(file, text); };
  for (const dir of ['dns-cache', 'bin/userfilters', 'scripts', 'ai/jobs']) mkdirSync(path.join(agh, dir), { recursive: true });
  mkdirSync(path.join(state, 'ai/jobs'), { recursive: true });
  put(path.join(state, 'blacklist.txt'), 'old.example\n');
  put(path.join(state, 'autostart'), 'on\n');
  put(path.join(state, 'sources-pending-replace.tsv'), 'https://old.example/list.txt\thttps://new.example/list.txt\n');
  put(path.join(state, 'ai/config.json'), '{"key":"old-secret"}\n');
  put(path.join(state, 'ai/jobs/running/result.json'), '{"status":"running"}\n');
  put(path.join(state, 'ai/worker.lock'), '');
  put(path.join(agh, 'settings.conf'), runtimeSettings);
  put(path.join(agh, 'admin.auth'), 'admin:old-hash\n');
  put(path.join(agh, 'abp-dns.json'), '{"version":1,"compatible":true}\n');
  put(path.join(agh, 'dns-cache/filter-42.txt'), 'cache\n');
  put(path.join(agh, 'bin/userfilters/user.txt'), '||old.example^\n');
  put(path.join(root.dir, 'tool.sh'), `#!/bin/sh\nif [ "$1" = stop ] && [ "${options.holdStop ? '1' : '0'}" = 1 ]; then touch "$ABP_STOP_READY"; while [ ! -e "$ABP_RELEASE_STOP" ]; do sleep 0.05; done; fi\necho "$1" >> "$ABP_TRACE"\n[ "$1" != start ] || [ "${options.startFailure ? '1' : '0'}" = 0 ]\n`);
  put(path.join(agh, 'bin/abp-dns'), `#!/bin/sh\ncheck=0 migrate=0 config= out=\nwhile [ "$#" -gt 0 ]; do case "$1" in -check-config) check=1; shift ;; -migrate-legacy) migrate=1; shift ;; -config) config=$2; shift 2 ;; -cache-out) out=$2; shift 2 ;; -cache-dir|-legacy-yaml|-legacy-cache|-listen|-control-listen) shift 2 ;; *) shift ;; esac; done\nif [ "$migrate" = 1 ]; then mkdir -p "$out" && printf '{"version":1,"compatible":true}\\n' > "$config" && printf 'migrated cache\\n' > "$out/filter-42.txt" && exit 0; fi\n[ "$check" = 1 ] || exit 0\nprintf checked > "$config.checked"\ngrep -Eq '"compatible":[[:space:]]*true' "$config" || exit 1\n`);
  put(path.join(agh, 'bin/adblock-bootstrap'), `#!/bin/sh\n[ "$1" = backup-check ] && [ -f "$2" ] || exit 2\nlist=$(tar -tzf "$2") || exit 4\nif printf '%s\\n' "$list" | grep -Fxq 'dns-core/abp-dns.json'; then\n  printf '%s\\n' "$list" | grep -Fxq 'dns-core/admin.auth' || exit 5\n  printf '%s\\n' "$list" | grep -Fxq 'dns-core/settings.conf' || exit 6\nelse\n  printf '%s\\n' "$list" | grep -Fxq 'adguard-home/admin.auth' || exit 5\n  printf '%s\\n' "$list" | grep -Fxq 'adguard-home/settings.conf' || exit 6\n  printf '%s\\n' "$list" | grep -Fxq 'adguard-home/bin/AdGuardHome.yaml' || exit 7\nfi\n`);
  const trace = path.join(root.dir, 'trace');
  const compat = path.join(root.dir, 'scripts/compat.sh');
  const script = path.join(root.dir, 'config-backup.sh');
  const contents = readFileSync(new URL('../scripts/config-backup.sh', import.meta.url), 'utf8');
  put(script, options.running ? contents.replace('  service_running && was_running=1', '  was_running=1') : contents);
  const env = { ...root.env('Magisk'), ABP_AGH_DIR: shPath(agh), ABP_STATE_DIR: shPath(state), ABP_TOOL: shPath(path.join(root.dir, 'tool.sh')),
    ABP_BOOTSTRAP: shPath(path.join(agh, 'bin/adblock-bootstrap')), ABP_COMPAT: shPath(compat), ABP_DOWNLOAD_DIR: shPath(download), ABP_TRACE: shPath(trace) };
  chmodSync(path.join(root.dir, 'tool.sh'), 0o755); chmodSync(path.join(agh, 'bin/abp-dns'), 0o755); chmodSync(path.join(agh, 'bin/adblock-bootstrap'), 0o755);
  const run = args => spawnSync('bash', [shPath(script), ...args], { encoding: 'utf8', timeout: 15000, env });
  return { root, agh, state, download, trace, env, run, put };
}

function installToolStart(f) {
  const tool = path.join(f.root.dir, 'real-tool.sh');
  let source = readFileSync(new URL('../scripts/tool.sh', import.meta.url), 'utf8')
    .replaceAll('/data/adb/adblockpro', shPath(f.agh))
    .replaceAll('/data/adb/bindhosts_personal', shPath(f.state))
    .replaceAll('/sys/fs/cgroup/cgroup.procs', shPath(path.join(f.root.dir, 'cgroup.procs')));
  f.put(path.join(f.agh, 'settings.conf'), '');
  f.put(path.join(f.agh, 'scripts/base.sh'), 'abp_mkdir_p() { mkdir -p "$@"; }\n');
  f.put(tool, source);
  chmodSync(tool, 0o755);
  const mod = path.join(f.root.dir, 'module'); mkdirSync(mod, { recursive: true });
  f.put(path.join(mod, 'disable'), '');
  return { tool, env: withWslEnv({ ...f.env, BB: shPath(f.root.paths.Magisk), MOD_PATH: shPath(mod), ABP_STOP_READY: shPath(path.join(f.root.dir, 'stop-ready')),
    ABP_RELEASE_STOP: shPath(path.join(f.root.dir, 'release-stop')) }) };
}

function withWslEnv(env) {
  const names = ['ABP_AGH_DIR', 'ABP_STATE_DIR', 'ABP_TOOL', 'ABP_BOOTSTRAP', 'ABP_COMPAT', 'ABP_DOWNLOAD_DIR', 'ABP_TRACE',
    'ABP_STOP_READY', 'ABP_RELEASE_STOP', 'MOD_PATH', 'BB'];
  env.WSLENV = [...new Set([...(env.WSLENV || '').split(':').filter(Boolean), ...names.map(name => `${name}/p`)])].join(':');
  return env;
}

test('exports settings and offline rules without DNS histories, captures, sessions or locks', t => {
  const f = fixture(t);
  f.put(path.join(f.agh, 'bin/data/querylog.json'), 'query history\n');
  f.put(path.join(f.agh, 'bin/data/sessions.db'), 'browser sessions\n');
  f.put(path.join(f.agh, 'bin/data/stats.db'), 'query statistics\n');
  f.put(path.join(f.state, 'observations/123.result'), 'observation results\n');
  f.put(path.join(f.state, 'debug/diagnose.log'), 'local diagnostics\n');
  const result = f.run(['backup']);
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const files = readdirSync(f.download);
  assert.equal(files.length, 1);
  const archive = path.join(f.download, files[0]);
  assert.match(files[0], /^AdBlock-Pro-config-\d{8}-\d{6}\.tar\.gz$/);
  assert.equal(statSync(archive).mode & 0o777, 0o600);
  const listed = spawnSync('tar', ['-tzf', shPath(archive)], { encoding: 'utf8' });
  assert.equal(listed.status, 0, listed.stderr);
  assert.match(listed.stdout, /module-state\/ai\/config.json/);
  assert.match(listed.stdout, /module-state\/sources-pending-replace.tsv/);
  assert.match(listed.stdout, /dns-core\/admin.auth/);
  assert.match(listed.stdout, /dns-core\/abp-dns\.json/);
  assert.match(listed.stdout, /dns-cache\/filter-42\.txt/);
  assert.doesNotMatch(listed.stdout, /worker\.lock|ai\/jobs|webui-jobs|runtime\.lock|querylog|sessions\.db|stats\.db|\/observations\/|\/debug\//);
});

test('restores only a safe archive name, validates compatibility before stopping DNS, and preserves AI worker state', t => {
  const f = fixture(t);
  const name = 'AdBlock-Pro-config-20261129-123456.tar.gz';
  const input = path.join(f.root.dir, 'archive');
  const source = path.join(f.root.dir, 'source');
  for (const dir of ['module-state/ai', 'dns-core/dns-cache', 'dns-core/bin/userfilters']) mkdirSync(path.join(source, dir), { recursive: true });
  f.put(path.join(source, 'module-state/autostart'), 'off\n');
  f.put(path.join(source, 'module-state/blacklist.txt'), 'new.example\n');
  f.put(path.join(source, 'module-state/sources-pending-replace.tsv'), 'https://before.example/list.txt\thttps://after.example/list.txt\n');
  f.put(path.join(source, 'module-state/ai/config.json'), '{"key":"new-secret"}\n');
  f.put(path.join(source, 'dns-core/settings.conf'), runtimeSettings.replace('boot_network_wait=20', 'boot_network_wait=25 # seconds'));
  f.put(path.join(source, 'dns-core/admin.auth'), 'admin:new-hash\n');
  f.put(path.join(source, 'dns-core/abp-dns.json'), '{"version":1,"compatible":true}\n');
  f.put(path.join(source, 'dns-core/dns-cache/filter-42.txt'), 'new cache\n');
  f.put(path.join(source, 'dns-core/querylog.json'), 'foreign queries\n');
  f.put(path.join(source, 'dns-core/sessions.db'), 'foreign sessions\n');
  f.put(path.join(source, 'module-state/observations/foreign.result'), 'foreign capture\n');
  f.put(path.join(f.agh, 'querylog.json'), 'local queries\n');
  f.put(path.join(f.state, 'observations/local.result'), 'local capture\n');
  f.put(path.join(source, 'dns-core/bin/userfilters/user.txt'), '||new.example^\n');
  assert.equal(spawnSync('tar', ['-czf', shPath(input), '-C', shPath(source), 'module-state', 'dns-core']).status, 0);
  mkdirSync(f.download, { recursive: true });
  const publicCopy = path.join(f.download, name);
  writeFileSync(publicCopy, readFileSync(input));
  const invalid = f.run(['restore', '../' + name]);
  assert.notEqual(invalid.status, 0);
  assert.equal(existsSync(f.trace), false);
  const restored = f.run(['restore', name]);
  assert.equal(restored.status, 0, restored.stderr + restored.stdout);
  assert.equal(readFileSync(path.join(f.agh, 'admin.auth'), 'utf8'), 'admin:new-hash\n');
  assert.match(readFileSync(path.join(f.agh, 'settings.conf'), 'utf8'), /^boot_network_wait=25$/m);
  assert.equal(readFileSync(path.join(f.state, 'blacklist.txt'), 'utf8'), 'new.example\n');
  assert.equal(readFileSync(path.join(f.state, 'sources-pending-replace.tsv'), 'utf8'), 'https://before.example/list.txt\thttps://after.example/list.txt\n');
  assert.equal(readFileSync(path.join(f.state, 'ai/config.json'), 'utf8'), '{"key":"new-secret"}\n');
  assert.equal(existsSync(path.join(f.state, 'ai/worker.lock')), true);
  assert.equal(existsSync(path.join(f.state, 'ai/jobs/running/result.json')), true);
  assert.equal(readFileSync(path.join(f.agh, 'dns-cache/filter-42.txt'), 'utf8'), 'new cache\n');
  assert.equal(readFileSync(path.join(f.agh, 'querylog.json'), 'utf8'), 'local queries\n');
  assert.equal(existsSync(path.join(f.agh, 'sessions.db')), false);
  assert.equal(existsSync(path.join(f.state, 'observations/foreign.result')), false);
  assert.equal(readFileSync(path.join(f.state, 'observations/local.result'), 'utf8'), 'local capture\n');
  assert.deepEqual(readFileSync(f.trace, 'utf8').trim().split('\n'), ['stop']);
});

test('rejects a core-incompatible archive without stopping DNS or changing installed settings', t => {
  const f = fixture(t);
  const name = 'AdBlock-Pro-config-20261129-123456.tar.gz';
  const source = path.join(f.root.dir, 'source');
  for (const dir of ['module-state', 'dns-core/dns-cache', 'dns-core/bin/userfilters']) mkdirSync(path.join(source, dir), { recursive: true });
  for (const [file, value] of Object.entries({ 'module-state/autostart': 'on\n', 'dns-core/settings.conf': runtimeSettings, 'dns-core/admin.auth': 'admin:new\n', 'dns-core/abp-dns.json': '{"version":1,"compatible":false}\n' })) f.put(path.join(source, file), value);
  assert.equal(spawnSync('tar', ['-czf', shPath(path.join(f.root.dir, 'archive')), '-C', shPath(source), 'module-state', 'dns-core']).status, 0);
  mkdirSync(f.download, { recursive: true }); writeFileSync(path.join(f.download, name), readFileSync(path.join(f.root.dir, 'archive')));
  const result = f.run(['restore', name]);
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /不兼容/);
  assert.equal(existsSync(f.trace), false);
  assert.equal(readFileSync(path.join(f.agh, 'admin.auth'), 'utf8'), 'admin:old-hash\n');
});

test('migrates an older AdGuard Home backup into an abp-dns configuration on restore', t => {
  const f = fixture(t);
  const name = 'AdBlock-Pro-config-20261129-123456.tar.gz';
  const source = path.join(f.root.dir, 'source');
  for (const dir of ['module-state', 'adguard-home/bin/userfilters']) mkdirSync(path.join(source, dir), { recursive: true });
  for (const [file, value] of Object.entries({ 'module-state/autostart': 'on\n', 'adguard-home/settings.conf': runtimeSettings,
    'adguard-home/admin.auth': 'admin:legacy\n', 'adguard-home/bin/AdGuardHome.yaml': 'filters:\n  - enabled: true\n    url: https://legacy.example/ads.txt\n    name: Legacy\n    id: 42\n',
    'adguard-home/bin/userfilters/user.txt': '||legacy.example^\n' })) f.put(path.join(source, file), value);
  assert.equal(spawnSync('tar', ['-czf', path.join(f.root.dir, 'archive'), '-C', source, 'module-state', 'adguard-home']).status, 0);
  mkdirSync(f.download, { recursive: true }); writeFileSync(path.join(f.download, name), readFileSync(path.join(f.root.dir, 'archive')));
  const result = f.run(['restore', name]);
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(readFileSync(path.join(f.agh, 'admin.auth'), 'utf8'), 'admin:legacy\n');
  assert.match(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), /"compatible":true/);
  assert.equal(readFileSync(path.join(f.agh, 'dns-cache/filter-42.txt'), 'utf8'), 'migrated cache\n');
  assert.equal(readFileSync(path.join(f.agh, 'bin/userfilters/user.txt'), 'utf8'), '||legacy.example^\n');
});

test('a failed restore copy rolls back the original configuration', t => {
  const f = fixture(t);
  const exported = f.run(['backup']);
  assert.equal(exported.status, 0, exported.stderr);
  const name = readdirSync(f.download)[0];
  f.put(path.join(f.agh, 'admin.auth'), 'admin:current\n');
  f.put(path.join(f.state, 'blacklist.txt'), 'current.example\n');
  const bin = path.join(f.root.dir, 'fault-bin'); mkdirSync(bin);
  const cp = path.join(bin, 'cp');
  f.put(cp, '#!/bin/sh\ncase "$*" in */import/dns-core/admin.auth*) exit 1 ;; esac\nexec /bin/cp "$@"\n');
  chmodSync(cp, 0o755); f.env.PATH = bin + path.delimiter + f.env.PATH;
  const result = f.run(['restore', name]);
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /已回滚/);
  assert.equal(readFileSync(path.join(f.agh, 'admin.auth'), 'utf8'), 'admin:current\n');
  assert.equal(readFileSync(path.join(f.state, 'blacklist.txt'), 'utf8'), 'current.example\n');
});

test('does not export settings that cannot be restored', t => {
  const f = fixture(t);
  f.put(path.join(f.agh, 'settings.conf'), runtimeSettings + '\nunsupported_setting=true\n');
  const exported = f.run(['backup']);
  assert.equal(exported.status, 1, exported.stderr + exported.stdout);
  assert.match(exported.stderr, /运行设置.*无效/);
  assert.deepEqual(readdirSync(f.download), []);
});

test('rejects an unsupported runtime setting in an imported backup before stopping DNS', t => {
  const f = fixture(t);
  assert.equal(f.run(['backup']).status, 0);
  const name = readdirSync(f.download)[0];
  const source = path.join(f.root.dir, 'imported');
  mkdirSync(source);
  const archive = shPath(path.join(f.download, name));
  assert.equal(spawnSync('tar', ['-xzf', archive, '-C', shPath(source)]).status, 0);
  f.put(path.join(source, 'dns-core/settings.conf'), runtimeSettings + '\nunsupported_setting=true\n');
  assert.equal(spawnSync('tar', ['-czf', archive, '-C', shPath(source), 'module-state', 'dns-core']).status, 0);
  const result = f.run(['restore', name]);
  assert.equal(result.status, 1, result.stderr + result.stdout);
  assert.match(result.stderr, /运行设置.*无效/);
  assert.equal(existsSync(f.trace), false);
  assert.equal(readFileSync(path.join(f.agh, 'settings.conf'), 'utf8'), runtimeSettings);
});

test('a failed start stops the imported resolver and starts the original configuration', t => {
  const f = fixture(t, { running: true });
  f.put(path.join(f.agh, 'admin.auth'), 'admin:imported\n');
  assert.equal(f.run(['backup']).status, 0);
  f.put(path.join(f.agh, 'admin.auth'), 'admin:original\n');
  f.put(path.join(f.root.dir, 'tool.sh'), [
    '#!/bin/sh',
    'file="$ABP_STATE_DIR/runtime-request"',
    'current=$(cat "$file" 2>/dev/null)',
    '[ -z "$ABP_DNS_EXPECT_RUNTIME_REQUEST" ] || [ "$current" = "$ABP_DNS_EXPECT_RUNTIME_REQUEST" ] || exit 75',
    'printf "%s\\n" "$ABP_DNS_REQUEST_TOKEN" > "$file"',
    'echo "$1" >> "$ABP_TRACE"',
    '[ "$1" != start ] || ! grep -Fxq "admin:imported" "$ABP_AGH_DIR/admin.auth"',
  ].join('\n') + '\n');
  const restored = f.run(['restore', readdirSync(f.download)[0]]);
  assert.equal(restored.status, 1);
  assert.match(restored.stderr, /已回滚到原配置/);
  assert.equal(readFileSync(path.join(f.agh, 'admin.auth'), 'utf8'), 'admin:original\n');
  assert.deepEqual(readFileSync(f.trace, 'utf8').trim().split('\n'), ['stop', 'start', 'stop', 'start']);
});

test('restore gate rejects concurrent starts, permits its internal start, and unlocks after restore', async t => {
  const f = fixture(t, { holdStop: true });
  const real = installToolStart(f);
  const name = 'AdBlock-Pro-config-20261129-123456.tar.gz';
  const source = path.join(f.root.dir, 'source');
  for (const dir of ['module-state', 'dns-core/dns-cache', 'dns-core/bin/userfilters']) mkdirSync(path.join(source, dir), { recursive: true });
  for (const [file, value] of Object.entries({ 'module-state/autostart': 'on\n', 'dns-core/settings.conf': runtimeSettings,
    'dns-core/admin.auth': 'admin:new\n', 'dns-core/abp-dns.json': '{"version":1,"compatible":true}\n' })) f.put(path.join(source, file), value);
  assert.equal(spawnSync('tar', ['-czf', path.join(f.root.dir, 'archive'), '-C', source, 'module-state', 'dns-core']).status, 0);
  mkdirSync(f.download, { recursive: true }); writeFileSync(path.join(f.download, name), readFileSync(path.join(f.root.dir, 'archive')));

  const restore = spawn('bash', [shPath(path.join(f.root.dir, 'config-backup.sh')), 'restore', name], { env: withWslEnv({ ...f.env,
    ABP_STOP_READY: shPath(path.join(f.root.dir, 'stop-ready')), ABP_RELEASE_STOP: shPath(path.join(f.root.dir, 'release-stop')) }) });
  let restoreError = ''; restore.stderr.on('data', chunk => { restoreError += chunk; });
  t.after(() => { if (restore.exitCode === null) restore.kill(); });
  for (let i = 0; i < 200 && !existsSync(path.join(f.root.dir, 'stop-ready')); i++) await new Promise(resolve => setTimeout(resolve, 25));
  assert.equal(existsSync(path.join(f.root.dir, 'stop-ready')), true, `restore did not reach stop: ${restoreError}`);

  for (const action of ['start', 'toggle']) {
    const blocked = spawnSync('bash', [shPath(real.tool), action], { encoding: 'utf8', env: real.env });
    assert.notEqual(blocked.status, 0);
    assert.equal(existsSync(path.join(f.state, 'runtime-request')), false, 'blocked ' + action + ' published a DNS start request');
  }

  const gate = path.join(f.state, 'config-restore.lock');
  const token = readFileSync(gate, 'utf8').trim();
  const internal = spawnSync('bash', [shPath(real.tool), 'start'], { encoding: 'utf8', env: { ...real.env, ABP_CONFIG_RESTORE_TOKEN: token } });
  assert.doesNotMatch(internal.stderr, /恢复|维护/);

  writeFileSync(path.join(f.root.dir, 'release-stop'), '');
  const result = await new Promise(resolve => restore.on('close', (code, signal) => resolve({ code, signal })));
  assert.equal(result.code, 0, result.signal || 'restore failed');
  const after = spawnSync('bash', [shPath(real.tool), 'start'], { encoding: 'utf8', env: real.env });
  assert.doesNotMatch(after.stderr, /恢复|维护/);
  const acquired = spawnSync(f.root.paths.Magisk, ['flock', '-n', shPath(gate), '/bin/true'], { encoding: 'utf8' });
  assert.equal(acquired.status, 0, 'start or restore leaked the gate lock');
});

test('a conditional restore start preserves a newer stop request', t => {
  const f = fixture(t);
  const real = installToolStart(f);
  const request = path.join(f.state, 'runtime-request');
  writeFileSync(request, 'stop:newer-user-stop\n');
  const result = spawnSync('bash', [shPath(real.tool), 'start'], { encoding: 'utf8', env: {
    ...real.env, ABP_DNS_EXPECT_RUNTIME_REQUEST: 'stop:restore-owned' } });
  assert.equal(result.status, 75, result.stderr);
  assert.equal(readFileSync(request, 'utf8'), 'stop:newer-user-stop\n');
});
