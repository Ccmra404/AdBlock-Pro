import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

function fixture(t) {
  const root = rootFixture(t); root.addBusybox('Magisk');
  const module = path.join(root.dir, 'module'), agh = path.join(root.dir, 'agh'), state = path.join(root.dir, 'state');
  mkdirSync(path.join(module, 'scripts'), { recursive: true });
  mkdirSync(agh, { recursive: true }); mkdirSync(state, { recursive: true });
  writeFileSync(path.join(module, 'scripts/compat.sh'), readFileSync(root.compatFile));
  const script = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8')
    .replace('DIR=/data/adb/bindhosts_personal', `DIR=${shellPath(state)}`);
  const entry = path.join(module, 'webui-config.sh');
  writeFileSync(entry, script);
  const run = (target, input) => spawnSync('bash', [shellPath(entry), 'import-personal', target], { input, encoding: 'utf8', timeout: 15000,
    env: { ...root.env('Magisk'), ABP_CONFIG_LOCKED: '1', ABP_AGH_DIR: shellPath(agh) } });
  const read = kind => readFileSync(path.join(state, `${kind}.txt`), 'utf8').split(/\r?\n/).filter(Boolean);
  return { run, read, state };
}

test('import-personal merges hosts, AdAway, bindhosts and plain domains while ignoring comments and invalid hosts', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.state, 'blacklist.txt'), 'existing.example\n');
  writeFileSync(path.join(f.state, 'whitelist.txt'), 'keep.example\n');
  const input = [
    '# comment', '! adblock comment',
    '0.0.0.0 ads.example.com', '127.0.0.1 tracker.example',
    'plain.example', '||blocked.example^', '@@||ok.example^',
    '0.0.0.0', '127.0.0.1', 'localhost', 'ip6-localhost', 'bad_domain', 'ADS.EXAMPLE.COM',
  ].join('\n');
  const result = f.run('block', input);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /imported=5 skipped=6/);
  assert.deepEqual(f.read('blacklist'), ['existing.example', 'ads.example.com', 'tracker.example', 'plain.example', 'blocked.example']);
  assert.deepEqual(f.read('whitelist'), ['keep.example', 'ok.example']);
});

test('import-personal respects the allow target, explicit rule markers and opposite-list conflicts', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.state, 'blacklist.txt'), 'conflict.example\n');
  writeFileSync(path.join(f.state, 'whitelist.txt'), '');
  const input = ['plain.example', '0.0.0.0 hosts.example', 'conflict.example', '||block.example^'].join('\n');
  const result = f.run('allow', input);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /imported=3 skipped=1/);
  assert.deepEqual(f.read('whitelist'), ['plain.example', 'hosts.example']);
  assert.deepEqual(f.read('blacklist'), ['conflict.example', 'block.example']);
});

test('import-personal deduplicates repeated imports and never writes comment lines', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.state, 'blacklist.txt'), '');
  writeFileSync(path.join(f.state, 'whitelist.txt'), '');
  const input = '# header\n0.0.0.0 ads.example\n||ads.example^\n@@||ok.example^\n';
  const first = f.run('block', input);
  assert.equal(first.status, 0, first.stderr);
  assert.match(first.stdout, /imported=2 skipped=1/);
  const second = f.run('block', input);
  assert.equal(second.status, 0, second.stderr);
  assert.match(second.stdout, /imported=0 skipped=3/);
  assert.deepEqual(f.read('blacklist'), ['ads.example']);
  assert.deepEqual(f.read('whitelist'), ['ok.example']);
});

test('import-personal rejects an invalid target without touching the lists', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.state, 'blacklist.txt'), 'ads.example\n');
  const result = f.run('other', 'more.example\n');
  assert.notEqual(result.status, 0);
  assert.equal(readFileSync(path.join(f.state, 'blacklist.txt'), 'utf8'), 'ads.example\n');
});

test('import-personal handles multi-domain hosts lines, inline comments, $important and skips unsupported modifiers fail-closed', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.state, 'blacklist.txt'), '');
  writeFileSync(path.join(f.state, 'whitelist.txt'), '');
  const input = [
    '0.0.0.0 multi-a.example multi-b.example # inline hosts comment',
    '127.0.0.1\ttabbed.example',
    '::1 v6.example',
    '255.255.255.255 v4.example',
    '192.168.1.10 router.example',
    '127.0.0.1 localhost.localdomain broadcasthost',
    '||important.example^$important',
    '@@||allowed.example^$important',
    '||denyallow.example^$denyallow=ok.example',
    '||dnstype.example^$dnstype=A',
    '||unsupported.example^$domain=foo.example',
    'bad_domain',
    'plain.example^',
  ].join('\r\n');
  const result = f.run('block', input);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /imported=8 skipped=7/);
  assert.deepEqual(f.read('blacklist'), ['multi-a.example', 'multi-b.example', 'tabbed.example', 'v6.example', 'v4.example', 'important.example', 'plain.example']);
  assert.deepEqual(f.read('whitelist'), ['allowed.example']);
});

test('import-personal honors exported TXT sections and explicit markers over the selected target', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.state, 'blacklist.txt'), '');
  writeFileSync(path.join(f.state, 'whitelist.txt'), '');
  const input = '[拦截名单]\nsection-block.example\n||forced-block.example^\n[放行名单]\nsection-allow.example\n@@||forced-allow.example^';
  const result = f.run('allow', input);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /imported=4 skipped=0/);
  assert.deepEqual(f.read('blacklist'), ['section-block.example', 'forced-block.example']);
  assert.deepEqual(f.read('whitelist'), ['section-allow.example', 'forced-allow.example']);
});

test('import-personal skips non-domain subscription rules fail-closed without rejecting the file', t => {
  const f = fixture(t);
  writeFileSync(path.join(f.state, 'blacklist.txt'), '');
  writeFileSync(path.join(f.state, 'whitelist.txt'), '');
  const input = [
    '||foo.example.com^$dnsrewrite=NOERROR;A;1.2.3.4',
    '@@||allowed.example^$dnsrewrite=NOERROR;A;1.2.3.4',
    '/ads/banner.js',
    '||kept.example^',
    'plain.example',
  ].join('\n');
  const result = f.run('block', input);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /imported=2 skipped=3/);
  assert.deepEqual(f.read('blacklist'), ['kept.example', 'plain.example']);
  assert.deepEqual(f.read('whitelist'), []);
});
