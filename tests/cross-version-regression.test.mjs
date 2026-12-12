import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import {
  chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync,
  rmSync, statSync, writeFileSync,
} from 'node:fs';
import { createHash } from 'node:crypto';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { shellPath } from './shell-fixture.mjs';

// Cross-version contract between the legacy AdGuard Home (v0.15.0) runtime and
// the abp-dns JSON core. The tests build the real engine once and then drive
// the upgrade and rollback code paths that ship in customize.sh and
// bindhosts.sh, so a regression in either direction fails here.

const repo = fileURLToPath(new URL('..', import.meta.url));
const coreDir = path.join(repo, 'core/abp-dns');
const settingsPath = path.join(repo, 'settings.conf');
const bindhostsSource = readFileSync(path.join(repo, 'bindhosts.sh'), 'utf8');
const rollbackHelpers = bindhostsSource.slice(
  bindhostsSource.indexOf('migrate_restored_snapshot() {'),
  bindhostsSource.indexOf('\nupdate_failed() {'),
);

// A trimmed but realistic v0.15.0 AdGuardHome.yaml: default upstreams plus
// domain-specific routing and a DoH comment, bootstrap and fallback servers,
// rewrites, managed/default filters, a paused filter, a whitelist and user
// rules. Unmappable entries must be reported, never fatal.
const legacyYaml = `schema_version: 29
http:
  address: 127.0.0.1:3000
  session_ttl: 720h
users: []
dns:
  bind_hosts:
    - 127.0.0.1
  port: 5591
  upstream_dns:
    - 223.5.5.5
    - https://dns.alidns.com/dns-query
    - '[/corp.example/]10.0.0.1'
    - 1.1.1.1#cloudflare
  bootstrap_dns:
    - 8.8.8.8
    - 9.9.9.9
  fallback_dns: [119.29.29.29]
  upstream_mode: parallel
  rewrites:
    - domain: router.lan
      answer: 192.168.1.1
  blocking_mode: default
filters:
  - enabled: true
    url: https://adguardteam.github.io/HostlistsRegistry/assets/filter_1.txt
    name: AdGuard DNS filter
    id: 1
  - enabled: true
    url: /data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt
    name: AdBlock Pro Personal Rules
    id: 10001
  - enabled: false
    url: https://example.org/paused.txt
    name: Paused subscription
    id: 3
whitelist_filters:
  - enabled: true
    url: https://example.org/allow.txt
    name: Allow list
    id: 9
user_rules:
  - '||legacy-block.example^'
  - '@@||legacy-allow.example^'
filtering:
  protection_enabled: true
  filtering_enabled: true
querylog:
  enabled: true
  interval: 24h
`;

const settingsConf = `# AdBlock Pro v3 runtime settings
enable_iptables=true
block_ipv6_dns=false
enable_ipv6_dns=false
block_dot_853=off
redir_port=5591
startup_timeout=120
boot_start_delay=8
boot_network_wait=20
adg_user=root
adg_group=net_raw
ignore_dest_list=""
ignore_src_list=""
timezone="Asia/Shanghai"
readonly AGH_DIR="/data/adb/adblockpro"
readonly BIN_DIR="$AGH_DIR/bin"
readonly SCRIPT_DIR="$AGH_DIR/scripts"
readonly PID_FILE="$AGH_DIR/bin/agh.pid"
readonly MOD_PATH="/data/adb/modules/bindhosts_personal"
`;

const skip = (() => {
  if (process.platform === 'win32') return 'POSIX shell fixtures are not available on Windows';
  const version = spawnSync('go', ['version'], { encoding: 'utf8' });
  if (version.status !== 0) return 'building abp-dns requires a Go toolchain';
  const installed = /go(\d+)\.(\d+)/.exec(version.stdout);
  const required = /^go (\d+)\.(\d+)/m.exec(readFileSync(path.join(coreDir, 'go.mod'), 'utf8'));
  if (!installed || !required) return 'cannot determine the required Go version';
  const [installedMajor, installedMinor] = [Number(installed[1]), Number(installed[2])];
  const [requiredMajor, requiredMinor] = [Number(required[1]), Number(required[2])];
  if (installedMajor < requiredMajor || (installedMajor === requiredMajor && installedMinor < requiredMinor)) {
    return `Go ${installed[0]} is older than go.mod requires`;
  }
  return false;
})();

const buildDir = mkdtempSync(path.join(tmpdir(), 'abp-cross-version-engine-'));
const enginePath = path.join(buildDir, 'abp-dns');
let buildError = '';

before(() => {
  if (skip) return;
  const build = spawnSync('go', ['build', '-trimpath', '-o', enginePath, './cmd/abp-dns'], {
    cwd: coreDir, encoding: 'utf8', timeout: 180000,
  });
  if (build.status !== 0) buildError = (build.stderr || '') + (build.stdout || '');
});
after(() => rmSync(buildDir, { recursive: true, force: true }));

const read = file => readFileSync(file, 'utf8');
const sha256 = file => createHash('sha256').update(readFileSync(file)).digest('hex');
const mode = file => statSync(file).mode & 0o777;

// A data directory shaped like an in-place v0.15.0 -> v0.15.1 upgrade:
// bin/AdGuardHome.yaml, bin/data/filters/<id>.txt and settings.conf exist.
function upgradeFixture(t) {
  const root = mkdtempSync(path.join(tmpdir(), 'abp-cross-version-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const data = path.join(root, 'data');
  for (const dir of ['bin/data/filters', 'bin/userfilters', 'dns-cache']) {
    mkdirSync(path.join(data, dir), { recursive: true });
  }
  const yamlPath = path.join(data, 'bin/AdGuardHome.yaml');
  writeFileSync(yamlPath, legacyYaml);
  chmodSync(yamlPath, 0o444);
  writeFileSync(path.join(data, 'bin/data/filters/1.txt'), '||legacy-ads.example^\n');
  writeFileSync(path.join(data, 'admin.auth'), 'admin:fixture-only\n');
  const settings = path.join(data, 'settings.conf');
  writeFileSync(settings, settingsConf);
  const config = path.join(data, 'abp-dns.json');
  const status = path.join(data, 'migration-status.json');
  const run = () => spawnSync(enginePath, [
    '-migrate-legacy',
    '-legacy-yaml', yamlPath,
    '-legacy-cache', path.join(data, 'bin/data/filters'),
    '-seed-defaults',
    '-cache-dir', path.join(data, 'dns-cache'),
    '-cache-out', path.join(data, 'dns-cache'),
    '-config', config,
    '-listen', '127.0.0.1:5591',
    '-control-listen', '127.0.0.1:3000',
  ], { encoding: 'utf8', timeout: 60000 });
  return { root, data, yamlPath, settings, config, status, run };
}

test('a v0.15.0 AdGuardHome.yaml migrates into abp-dns.json and stays read-only', { skip }, t => {
  assert.equal(buildError, '');
  const f = upgradeFixture(t);
  const before = { yaml: sha256(f.yamlPath), mode: mode(f.yamlPath), mtime: statSync(f.yamlPath).mtimeMs,
    settings: read(f.settings) };

  const result = f.run();
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /configuration created/);

  // The legacy file is diagnostics material: never rewritten, never deleted,
  // and the migration works even when the file is genuinely read-only.
  assert.equal(existsSync(f.yamlPath), true, 'AdGuardHome.yaml was deleted');
  assert.equal(read(f.yamlPath), legacyYaml, 'AdGuardHome.yaml was rewritten');
  assert.equal(sha256(f.yamlPath), before.yaml);
  assert.equal(mode(f.yamlPath), 0o444);
  assert.equal(statSync(f.yamlPath).mtimeMs, before.mtime);
  assert.equal(read(f.settings), before.settings, 'settings.conf was rewritten by the migration');

  const cfg = JSON.parse(read(f.config));
  assert.equal(cfg.version, 1);
  assert.deepEqual(cfg.dns.upstream_dns, ['223.5.5.5', 'https://dns.alidns.com/dns-query']);
  assert.deepEqual(cfg.dns.bootstrap_dns, ['8.8.8.8', '9.9.9.9']);
  assert.deepEqual(cfg.dns.fallback_dns, ['119.29.29.29']);
  assert.equal(cfg.dns.upstream_mode, 'parallel');
  assert.equal(cfg.dns.listen_udp, '127.0.0.1:5591');
  assert.equal(cfg.control_listen, '127.0.0.1:3000');
  assert.equal(cfg.cache_dir, path.join(f.data, 'dns-cache'));
  assert.equal(cfg.filtering_enabled, true);
  assert.deepEqual(cfg.user_rules, ['||legacy-block.example^', '@@||legacy-allow.example^']);

  const blockURLs = cfg.filters.map(list => list.url);
  assert.equal(cfg.filters.length, 6, JSON.stringify(cfg.filters));
  assert.equal(blockURLs.filter(url => url === 'https://example.org/paused.txt').length, 1);
  assert.equal(cfg.filters.find(list => list.id === 1).enabled, true);
  assert.equal(cfg.filters.find(list => list.id === 3).enabled, false);
  assert.equal(cfg.filters.find(list => list.id === 10001).name, 'AdBlock Pro Personal Rules');
  assert.ok(cfg.filters.some(list => list.id === 10007), 'bundled default list missing');
  assert.equal(cfg.whitelist_filters.length, 1);
  assert.equal(cfg.whitelist_filters[0].id, 9);
  assert.equal(cfg.whitelist_filters[0].enabled, true);

  // Migrated rule caches land in the configured cache directory and keep their
  // list ids; unmatched defaults only contribute metadata.
  assert.equal(read(path.join(f.data, 'dns-cache/filter-1.txt')), '||legacy-ads.example^\n');

  // migration-status.json is a clean, private audit record. Every warning is
  // a legacy feature that was deliberately not mapped.
  const status = JSON.parse(read(f.status));
  assert.match(status.migrated_at, /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/);
  assert.equal(status.legacy_yaml, f.yamlPath);
  assert.equal(status.block_lists, 6);
  assert.equal(status.allow_lists, 1);
  assert.ok(Array.isArray(status.warnings));
  assert.ok(status.warnings.some(warning => /rewrites|重写/.test(warning)), status.warnings.join('\n'));
  assert.ok(status.warnings.some(warning => /blocking_mode/.test(warning)), status.warnings.join('\n'));
  assert.ok(status.warnings.some(warning => /分流上游/.test(warning)), status.warnings.join('\n'));
  assert.equal(mode(f.status), 0o600);
  assert.deepEqual(readdirSync(f.data).filter(name => name.startsWith('.migration-status-')), []);
});

test('re-running the migration keeps the existing abp-dns.json and status untouched', { skip }, t => {
  assert.equal(buildError, '');
  const f = upgradeFixture(t);
  assert.equal(f.run().status, 0, 'first migration failed');
  const first = { config: read(f.config), status: read(f.status), yaml: sha256(f.yamlPath) };

  const second = f.run();
  assert.equal(second.status, 0, second.stderr);
  assert.match(second.stdout, /already exists/);
  assert.equal(read(f.config), first.config);
  assert.equal(read(f.status), first.status);
  assert.equal(sha256(f.yamlPath), first.yaml);
});

test('--rollback-history re-migrates a yaml-only snapshot idempotently', { skip }, t => {
  assert.equal(buildError, '');
  assert.ok(rollbackHelpers.includes('restore_snapshot() {'), 'bindhosts rollback helpers moved');

  const root = mkdtempSync(path.join(tmpdir(), 'abp-cross-rollback-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const agh = path.join(root, 'agh'), state = path.join(root, 'state'), history = path.join(root, 'history');
  for (const dir of ['agh/bin', 'agh/scripts', 'agh/bin/userfilters', 'agh/dns-cache', 'state', 'history']) {
    mkdirSync(path.join(root, dir), { recursive: true });
  }
  // The live install already runs abp-dns and keeps the legacy YAML for
  // reference; a rollback must not resurrect that YAML, only the JSON config.
  writeFileSync(path.join(agh, 'abp-dns.json'), '{"version":1,"live":true}\n');
  writeFileSync(path.join(agh, 'bin/AdGuardHome.yaml'), legacyYaml);
  chmodSync(path.join(agh, 'bin/AdGuardHome.yaml'), 0o444);
  writeFileSync(path.join(agh, 'settings.conf'), settingsConf);
  writeFileSync(path.join(agh, 'admin.auth'), 'admin:fixture-only\n');
  const toolCalls = path.join(root, 'tool-calls.txt');
  const engineCalls = path.join(root, 'engine-calls.txt');
  const tool = path.join(agh, 'scripts/tool.sh');
  writeFileSync(tool, `#!/bin/sh\nprintf '%s\\n' "$1" >> '${shellPath(toolCalls)}'\n`);
  chmodSync(tool, 0o755);
  writeFileSync(path.join(agh, 'bin/abp-dns'), `#!/bin/sh
printf '%s\\n' "$*" >> '${shellPath(engineCalls)}'
exec '${shellPath(enginePath)}' "$@"
`);
  chmodSync(path.join(agh, 'bin/abp-dns'), 0o755);

  // A pre-abp-dns history snapshot: AdGuardHome.yaml only, no JSON config.
  const stage = path.join(root, 'stage');
  mkdirSync(path.join(stage, 'bin/data/filters'), { recursive: true });
  writeFileSync(path.join(stage, 'bin/AdGuardHome.yaml'), legacyYaml);
  writeFileSync(path.join(stage, 'bin/data/filters/1.txt'), '||legacy-ads.example^\n');
  const key = '20260101010101-42';
  const archive = path.join(history, key + '.tar.gz');
  const tar = spawnSync('tar', ['-czf', archive, '-C', stage, '.'], { encoding: 'utf8' });
  assert.equal(tar.status, 0, tar.stderr);
  const archiveHash = sha256(archive);
  const liveYamlHash = sha256(path.join(agh, 'bin/AdGuardHome.yaml'));

  const script = path.join(root, 'restore.sh');
  writeFileSync(script, `#!/bin/sh
AGH='${shellPath(agh)}'
STATE='${shellPath(state)}'
HISTORY='${shellPath(history)}'
redir_port=5591
abp_mkdir_p() { mkdir -p "$@"; }
abp_append_history() { :; }
${rollbackHelpers}
restore_snapshot "$1"
`);
  const run = () => spawnSync('bash', [shellPath(script), key], {
    encoding: 'utf8', timeout: 60000,
    env: { ...process.env, ENGINE_CALLS: shellPath(engineCalls) },
  });

  const first = run();
  assert.equal(first.status, 0, first.stderr);
  assert.deepEqual(read(toolCalls).trim().split('\n'), ['stop', 'start']);
  assert.equal(read(engineCalls).trim().split('\n').length, 1);
  assert.match(read(engineCalls), /-migrate-legacy/);
  assert.match(read(engineCalls), /\.restore\.[0-9]+\/abp-dns\.json/);
  const migrated = JSON.parse(read(path.join(agh, 'abp-dns.json')));
  assert.equal(migrated.version, 1);
  assert.deepEqual(migrated.dns.upstream_dns, ['223.5.5.5', 'https://dns.alidns.com/dns-query']);
  assert.ok(migrated.filters.some(list => list.id === 1));
  assert.deepEqual(migrated.user_rules, ['||legacy-block.example^', '@@||legacy-allow.example^']);
  assert.equal(sha256(archive), archiveHash, 'rollback mutated the history archive');
  assert.equal(sha256(path.join(agh, 'bin/AdGuardHome.yaml')), liveYamlHash, 'rollback rewrote the legacy YAML');

  // Rolling back to the same yaml-only snapshot again re-runs the migration
  // and must produce the same configuration, never "restore nothing".
  const second = run();
  assert.equal(second.status, 0, second.stderr);
  assert.deepEqual(read(toolCalls).trim().split('\n'), ['stop', 'start', 'stop', 'start']);
  assert.equal(read(engineCalls).trim().split('\n').length, 2);
  assert.equal(read(path.join(agh, 'abp-dns.json')), JSON.stringify(migrated, null, 2) + '\n');
  assert.equal(sha256(archive), archiveHash);
  assert.equal(sha256(path.join(agh, 'bin/AdGuardHome.yaml')), liveYamlHash);
  assert.equal(read(path.join(agh, 'settings.conf')), settingsConf);
});

test('settings.conf remains a legacy v0.15.0 shell file', { skip: process.platform === 'win32' ? 'POSIX shell required' : false }, () => {
  // The shipped file must stay byte-compatible with the v0.15.0 runtime: plain
  // "key=value" lines sourced by BusyBox ash plus sed-based reads, no CRLF and
  // no shell expansions added by later versions.
  const conf = read(settingsPath);
  for (const key of ['enable_iptables', 'block_ipv6_dns', 'enable_ipv6_dns', 'redir_port',
    'startup_timeout', 'adg_user', 'adg_group', 'timezone']) {
    assert.match(conf, new RegExp('^' + key + '=', 'm'), key + ' missing from settings.conf');
  }
  assert.doesNotMatch(conf, /\r/, 'settings.conf must stay LF-only');
  assert.doesNotMatch(conf, /`|\$\(/, 'settings.conf must not run command substitutions');

  const sourced = spawnSync('sh', ['-c',
    '. "$1" || exit 1; printf "%s|%s|%s|%s|%s" "$enable_iptables" "$block_ipv6_dns" "$enable_ipv6_dns" "$redir_port" "$startup_timeout"',
    'settings.conf', shellPath(settingsPath)], { encoding: 'utf8' });
  assert.equal(sourced.status, 0, sourced.stderr);
  assert.equal(sourced.stdout, 'true|false|false|5591|120');

  const port = spawnSync('sh', ['-c', 'sed -n \'s/^redir_port=//p\' "$1" | head -n 1', 'settings.conf',
    shellPath(settingsPath)], { encoding: 'utf8' });
  assert.equal(port.status, 0, port.stderr);
  assert.equal(port.stdout.trim(), '5591');
  assert.equal(spawnSync('sh', ['-n', shellPath(settingsPath)], { encoding: 'utf8' }).status, 0);
});
