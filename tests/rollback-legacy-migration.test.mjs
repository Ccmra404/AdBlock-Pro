import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync, existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { shellPath } from './shell-fixture.mjs';

// The rollback path must rebuild abp-dns.json from a legacy snapshot that only
// contains AdGuardHome.yaml, and must never touch the live configuration when
// that migration fails.
const bindhosts = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const helperSource = bindhosts.slice(
  bindhosts.indexOf('migrate_restored_snapshot() {'),
  bindhosts.indexOf('\nupdate_failed() {'),
);

function fixture(t, { snapshot }) {
  const root = mkdtempSync(path.join(tmpdir(), 'abp-rollback-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const agh = path.join(root, 'agh'), state = path.join(root, 'state'), history = path.join(root, 'history');
  for (const dir of [path.join(agh, 'bin'), path.join(agh, 'scripts'), state, history]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(agh, 'abp-dns.json'), '{"version":1,"live":true}\n');
  writeFileSync(path.join(agh, 'scripts/tool.sh'), '#!/bin/sh\nprintf "%s\\n" "$1" >> "$TOOL_CALLS"\n');
  chmodSync(path.join(agh, 'scripts/tool.sh'), 0o755);
  const migrateCalls = path.join(root, 'migrate-calls.txt');
  const toolCalls = path.join(root, 'tool-calls.txt');
  const historyLog = path.join(root, 'history.log');
  const engine = path.join(agh, 'bin/abp-dns');
  writeFileSync(engine, `#!/bin/sh
printf '%s\\n' "$*" >> "$MIGRATE_CALLS"
[ "\${MIGRATE_FAIL:-0}" != 1 ] || { echo 'migration failed' >&2; exit 1; }
target=''
previous=''
for argument in "$@"; do
  [ "$previous" != -config ] || target=$argument
  previous=$argument
done
printf '{"version":1,"migrated":true}\\n' > "$target"
`);
  chmodSync(engine, 0o755);

  const stage = path.join(root, 'stage');
  mkdirSync(stage, { recursive: true });
  for (const [name, body] of Object.entries(snapshot)) {
    const file = path.join(stage, name);
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, body);
  }
  const key = '20260101010101-42';
  const tar = spawnSync('tar', ['-czf', path.join(history, key + '.tar.gz'), '-C', stage, '.'], { encoding: 'utf8' });
  assert.equal(tar.status, 0, tar.stderr);

  const script = path.join(root, 'restore.sh');
  writeFileSync(script, `#!/bin/sh
AGH=${shellPath(agh)}
STATE=${shellPath(state)}
HISTORY=${shellPath(history)}
redir_port=5591
abp_mkdir_p() { mkdir -p "$@"; }
abp_append_history() { printf '%s\\n' "$3" >> ${shellPath(historyLog)}; }
${helperSource}
restore_snapshot "$1"
`);

  function run(env = {}) {
    return spawnSync('bash', [script, key], {
      encoding: 'utf8', timeout: 20000,
      env: { ...process.env, MIGRATE_CALLS: migrateCalls, TOOL_CALLS: toolCalls, ...env },
    });
  }
  const read = file => (existsSync(file) ? readFileSync(file, 'utf8') : '');
  return { run, key, agh, migrateCalls: () => read(migrateCalls), toolCalls: () => read(toolCalls), historyLog: () => read(historyLog) };
}

test('a legacy yaml-only snapshot is migrated before the resolver restarts', t => {
  const f = fixture(t, { snapshot: {
    'AdGuardHome.yaml': 'dns:\n  upstream_dns:\n    - 1.1.1.1\nfilters: []\n',
    'bin/data/filters/42.txt': '||ads.example^\n',
  } });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr);
  assert.match(f.migrateCalls(), /-migrate-legacy/);
  assert.match(f.migrateCalls(), /-legacy-yaml .*\/AdGuardHome\.yaml/);
  assert.match(f.migrateCalls(), /-legacy-cache .*\/bin\/data\/filters/);
  assert.match(f.migrateCalls(), /-seed-defaults/);
  assert.match(f.migrateCalls(), /-config .*\/\.restore\.[0-9]+\/abp-dns\.json/);
  assert.match(f.migrateCalls(), /-listen 127\.0\.0\.1:5591/);
  assert.equal(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), '{"version":1,"migrated":true}\n');
  // The resolver is stopped and started around the copy, never before it.
  assert.deepEqual(f.toolCalls().trim().split('\n'), ['stop', 'start']);
});

test('an existing abp-dns.json snapshot is restored without a migration', t => {
  const f = fixture(t, { snapshot: { 'abp-dns.json': '{"version":1,"snapshot":true}\n' } });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr);
  assert.equal(f.migrateCalls(), '');
  assert.equal(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), '{"version":1,"snapshot":true}\n');
  assert.deepEqual(f.toolCalls().trim().split('\n'), ['stop', 'start']);
});

test('a snapshot without any configuration aborts before stopping the resolver', t => {
  const f = fixture(t, { snapshot: { 'state/auto-update': 'on\n' } });
  const result = f.run();
  assert.equal(result.status, 1);
  assert.match(result.stderr, /abp-dns/);
  assert.equal(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), '{"version":1,"live":true}\n');
  assert.equal(f.toolCalls(), '');
});

test('a failed legacy migration aborts and keeps the live configuration', t => {
  const f = fixture(t, { snapshot: { 'AdGuardHome.yaml': 'dns:\n  upstream_dns:\n    - 1.1.1.1\n' } });
  const result = f.run({ MIGRATE_FAIL: '1' });
  assert.equal(result.status, 1);
  assert.equal(readFileSync(path.join(f.agh, 'abp-dns.json'), 'utf8'), '{"version":1,"live":true}\n');
  assert.equal(f.toolCalls(), '');
});
