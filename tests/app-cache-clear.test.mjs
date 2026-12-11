import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, readFileSync, writeFileSync, chmodSync, existsSync, readdirSync, renameSync, symlinkSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

// App data paths are rewritten into the fixture so only cache directories can
// ever match: files, databases and preferences must survive a run.
function fixture(t, { amFails = false } = {}) {
  const root = rootFixture(t);
  root.addBusybox('Magisk');
  const dir = root.dir;
  const agh = path.join(dir, 'agh'), state = path.join(dir, 'state'), mod = path.join(dir, 'mod');
  const user = path.join(dir, 'user'), sdcard = path.join(dir, 'sdcard');
  const appData = path.join(user, 'com.example.app');
  const external = path.join(sdcard, 'com.example.app');
  for (const folder of [path.join(agh, 'scripts'), path.join(agh, 'bin'), state, path.join(mod, 'scripts'),
    path.join(appData, 'cache', 'nested'), path.join(appData, 'code_cache'), path.join(appData, 'files'),
    path.join(appData, 'databases'), path.join(appData, 'shared_prefs'),
    path.join(external, 'cache'), path.join(external, 'files')]) {
    mkdirSync(folder, { recursive: true });
  }
  writeFileSync(path.join(mod, 'scripts', 'compat.sh'), readFileSync(root.compatFile, 'utf8'));
  writeFileSync(path.join(appData, 'cache', 'thumbnail.tmp'), 'cache');
  writeFileSync(path.join(appData, 'cache', '.hidden-label'), 'cache');
  writeFileSync(path.join(appData, 'cache', '..hidden-dot'), 'cache');
  writeFileSync(path.join(appData, 'cache', 'nested', 'asset'), 'cache');
  writeFileSync(path.join(appData, 'code_cache', 'dex'), 'cache');
  writeFileSync(path.join(appData, 'files', 'login.db'), 'keep');
  writeFileSync(path.join(appData, 'databases', 'messages.db'), 'keep');
  writeFileSync(path.join(appData, 'shared_prefs', 'settings.xml'), 'keep');
  writeFileSync(path.join(external, 'cache', 'image'), 'cache');
  writeFileSync(path.join(external, 'files', 'download'), 'keep');

  const source = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8')
    .replaceAll('/data/adb/adblockpro', shellPath(agh))
    .replaceAll('/data/adb/bindhosts_personal', shellPath(state))
    .replaceAll('/data/user/0', shellPath(user))
    .replaceAll('/sdcard/Android/data', shellPath(sdcard));
  const script = path.join(mod, 'bindhosts.sh');
  writeFileSync(script, source);

  const amLog = path.join(dir, 'am-calls');
  writeFileSync(amLog, '');
  writeFileSync(path.join(dir, 'am'), '#!/bin/sh\nprintf \'%s\\n\' "$*" >> \'' + shellPath(amLog) + '\'\n'
    + `exit ${amFails ? 1 : 0}\n`);
  chmodSync(path.join(dir, 'am'), 0o755);

  function run(...args) {
    return spawnSync('bash', [shellPath(script), ...args], { encoding: 'utf8', timeout: 20000,
      env: { ...root.env('Magisk'), PATH: dir + path.delimiter + process.env.PATH } });
  }
  return { run, appData, external, cacheEntries: () => readdirSync(path.join(appData, 'cache')), amCalls: () => readFileSync(amLog, 'utf8') };
}

test('clear-app-cache removes only cache directories and force-stops the app', t => {
  const f = fixture(t);
  const result = f.run('--clear-app-cache', 'com.example.app');
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(f.cacheEntries(), []);
  assert.equal(existsSync(path.join(f.appData, 'code_cache', 'dex')), false);
  assert.equal(existsSync(path.join(f.external, 'cache', 'image')), false);
  for (const keep of ['files/login.db', 'databases/messages.db', 'shared_prefs/settings.xml']) {
    assert(existsSync(path.join(f.appData, keep)), keep + ' must survive');
  }
  assert(existsSync(path.join(f.external, 'files/download')), 'external files must survive');
  assert.equal(f.amCalls(), 'force-stop --user 0 com.example.app\n');
  assert.match(result.stdout, /缓存/);
});

for (const name of ['android', 'com.android.systemui', 'com.example.app/../other', '../escape', 'com..app',
  '1com.example', 'com.example.app;id', '', 'com.example.app/cache']) {
  test('clear-app-cache rejects an unusable package name: ' + JSON.stringify(name), t => {
    const f = fixture(t);
    const result = f.run('--clear-app-cache', name);
    assert.notEqual(result.status, 0);
    assert.equal(f.amCalls(), '');
    assert(existsSync(path.join(f.appData, 'cache', 'thumbnail.tmp')), 'no cache may be cleared');
  });
}

test('a symlinked cache directory is skipped instead of followed', t => {
  const f = fixture(t);
  const outside = path.join(path.dirname(f.appData), 'outside-cache');
  mkdirSync(outside, { recursive: true });
  writeFileSync(path.join(outside, 'keep.tmp'), 'keep');
  const linked = path.join(f.appData, 'code_cache');
  spawnSync('rm', ['-rf', linked]);
  symlinkSync(outside, linked);
  const result = f.run('--clear-app-cache', 'com.example.app');
  assert.equal(result.status, 0, result.stderr);
  assert(existsSync(path.join(outside, 'keep.tmp')), 'a symlinked cache target must be untouched');
  assert.match(result.stdout, /跳过/);
  assert.equal(f.amCalls(), 'force-stop --user 0 com.example.app\n');
});

test('a symlinked app data directory is skipped instead of followed', t => {
  const f = fixture(t);
  const real = path.join(path.dirname(f.appData), 'real-app-data');
  renameSync(f.appData, real);
  symlinkSync(real, f.appData);
  const result = f.run('--clear-app-cache', 'com.example.app');
  assert.equal(result.status, 0, result.stderr);
  assert(existsSync(path.join(real, 'cache', 'thumbnail.tmp')), 'a linked app cache must be untouched');
  assert(existsSync(path.join(real, 'code_cache', 'dex')), 'a linked code cache must be untouched');
  assert.match(result.stdout, /跳过/);
  assert.equal(f.amCalls(), 'force-stop --user 0 com.example.app\n');
});

test('a missing cache still force-stops and reports it honestly', t => {
  const f = fixture(t);
  spawnSync('rm', ['-rf', path.join(f.appData, 'cache'), path.join(f.appData, 'code_cache'), path.join(f.external, 'cache')]);
  const result = f.run('--clear-app-cache', 'com.example.app');
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /仅执行了强制停止/);
  assert.equal(f.amCalls(), 'force-stop --user 0 com.example.app\n');
});

test('a failed force-stop reports failure after clearing the cache', t => {
  const f = fixture(t, { amFails: true });
  const result = f.run('--clear-app-cache', 'com.example.app');
  assert.notEqual(result.status, 0);
  assert.deepEqual(f.cacheEntries(), []);
  assert.match(result.stderr, /强制停止应用失败/);
});
