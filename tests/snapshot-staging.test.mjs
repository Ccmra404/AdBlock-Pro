import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, existsSync, readdirSync, chmodSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

// save_snapshot() copies the rule cache into "$stage/bin/userfilters", so the
// staging tree must contain bin/ before the copy. On a fresh install it did
// not, cp failed, the function returned 1 and the whole rule update aborted
// ("无法保存更新前的规则快照"), leaving rules at the version bundled at install.
const source = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const saveSnapshot = source.slice(source.indexOf('save_snapshot() {'), source.indexOf('\nmigrate_restored_snapshot() {'));

function fixture(t, { userfilters = true, historyBlocked = false } = {}) {
  const root = rootFixture(t);
  root.addBusybox('Magisk');
  const agh = path.join(root.dir, 'agh');
  const state = path.join(root.dir, 'state');
  mkdirSync(path.join(agh, 'bin'), { recursive: true });
  mkdirSync(path.join(agh, 'dns-cache'), { recursive: true });
  mkdirSync(state, { recursive: true });
  writeFileSync(path.join(agh, 'abp-dns.json'), '{"filtering":{"enabled":true}}\n');
  writeFileSync(path.join(agh, 'dns-cache', 'entry.json'), '{}\n');
  if (userfilters) {
    mkdirSync(path.join(agh, 'bin', 'userfilters'), { recursive: true });
    writeFileSync(path.join(agh, 'bin', 'userfilters', 'adblock-pro-source-old.txt'), '||old.example^\n');
  }
  writeFileSync(path.join(state, 'blocking-mode'), 'balanced\n');
  const history = path.join(state, 'dns-history');
  if (historyBlocked) {
    // A regular file where the history directory belongs: creating the archive
    // can only fail, which must surface instead of being swallowed.
    writeFileSync(history, 'not a directory\n');
  }

  const script = path.join(root.dir, 'snapshot.sh');
  writeFileSync(script, [
    'set -eu',
    '. ./scripts/compat.sh',
    'AGH=./agh',
    'STATE=./state',
    'HISTORY="$STATE/dns-history"',
    'api() { printf "%s\\n" \'{"filters":[{"enabled":true,"rules_count":7}]}\'; }',
    'rules_count() { printf "%s\\n" 7; }',
    saveSnapshot,
    'save_snapshot',
    'printf "SNAPSHOT_OK\\n"',
  ].join('\n'));
  chmodSync(script, 0o755);

  const run = () => spawnSync('bash', [shellPath(script)], {
    cwd: root.dir, env: root.env('Magisk'), encoding: 'utf8', timeout: 30000,
  });
  return { root, agh, state, history, run };
}

function archivesOf(history) {
  if (!existsSync(history) || !readdirSync(history)) return [];
  return readdirSync(history).filter(name => name.endsWith('.tar.gz'));
}

test('snapshot staging creates bin/ and stores the rule cache', t => {
  const f = fixture(t);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.match(result.stdout, /SNAPSHOT_OK/);
  const archives = archivesOf(f.history);
  assert.equal(archives.length, 1, 'one archive: ' + archives.join(','));
  const listing = spawnSync('tar', ['-tzf', shellPath(path.join(f.history, archives[0]))], { encoding: 'utf8' });
  assert.equal(listing.status, 0, listing.stderr);
  assert.match(listing.stdout, /\.\/bin\/userfilters\/adblock-pro-source-old\.txt/, listing.stdout);
  assert.match(listing.stdout, /\.\/abp-dns\.json/);
  assert.match(listing.stdout, /\.\/state\/blocking-mode/);
  // The staging tree must not survive the snapshot.
  assert.deepEqual(readdirSync(f.history).filter(name => name.startsWith('.stage')), []);
});

test('snapshot staging still succeeds when there is no rule cache to copy', t => {
  const f = fixture(t, { userfilters: false });
  const result = f.run();
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const archives = archivesOf(f.history);
  assert.equal(archives.length, 1, 'one archive: ' + archives.join(','));
  const listing = spawnSync('tar', ['-tzf', shellPath(path.join(f.history, archives[0]))], { encoding: 'utf8' });
  assert.doesNotMatch(listing.stdout, /userfilters/, 'no empty userfilters directory is invented');
});

test('an unusable history path fails the snapshot instead of silently continuing', t => {
  const f = fixture(t, { historyBlocked: true });
  const result = f.run();
  assert.notEqual(result.status, 0, 'save_snapshot must report the failure');
  assert.doesNotMatch(result.stdout, /SNAPSHOT_OK/);
  assert.ok(result.stderr.length > 0, 'the failure is explained on stderr');
});

test('a failed snapshot leaves the rule cache untouched', t => {
  const f = fixture(t, { historyBlocked: true });
  const before = readFileSync(path.join(f.agh, 'bin', 'userfilters', 'adblock-pro-source-old.txt'), 'utf8');
  const result = f.run();
  assert.notEqual(result.status, 0);
  const after = readFileSync(path.join(f.agh, 'bin', 'userfilters', 'adblock-pro-source-old.txt'), 'utf8');
  assert.equal(after, before, 'the live rule cache must not be modified by a snapshot attempt');
});
