import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

// --reset-stats is a thin wrapper around the native POST endpoint; the fixture
// only needs a module tree, credentials and a recording curl.
function fixture(t) {
  const root = rootFixture(t);
  root.addBusybox('Magisk');
  const dir = root.dir;
  const agh = path.join(dir, 'agh'), state = path.join(dir, 'state'), mod = path.join(dir, 'mod');
  for (const folder of [path.join(agh, 'bin'), path.join(agh, 'bin', 'userfilters'), path.join(agh, 'scripts'), state, path.join(mod, 'scripts')]) {
    mkdirSync(folder, { recursive: true });
  }
  writeFileSync(path.join(mod, 'scripts', 'compat.sh'), readFileSync(root.compatFile, 'utf8'));
  writeFileSync(path.join(agh, 'admin.auth'), 'admin:password\n');

  const calls = path.join(dir, 'curl-calls');
  writeFileSync(calls, '');
  const curl = path.join(agh, 'bin', 'curl');
  writeFileSync(curl, `#!/bin/sh
printf '%s\\n' "$*" >> '${shellPath(calls)}'
exit "\${CURL_EXIT:-0}"
`);
  chmodSync(curl, 0o755);

  const source = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8')
    .replaceAll('/data/adb/adblockpro', shellPath(agh))
    .replaceAll('/data/adb/bindhosts_personal', shellPath(state));
  const script = path.join(mod, 'bindhosts.sh');
  writeFileSync(script, source);

  function run(...args) {
    const env = args.length && typeof args.at(-1) === 'object' ? args.pop() : {};
    return spawnSync('bash', [shellPath(script), ...args], {
      encoding: 'utf8', timeout: 20000,
      env: { ...root.env('Magisk'), PATH: dir + path.delimiter + process.env.PATH, CURL: shellPath(curl), ...env },
    });
  }
  return { run, calls: () => readFileSync(calls, 'utf8') };
}

test('--reset-stats posts to the native API and reports success', t => {
  const f = fixture(t);
  const result = f.run('--reset-stats');
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /\[\+\] 统计数据已重置。/);
  const call = f.calls();
  assert.match(call, /-X POST/);
  assert.match(call, /--data-binary \{\}/);
  assert.match(call, /--max-time 5/);
  assert.match(call, /--user admin:password/);
  assert.match(call, /http:\/\/127\.0\.0\.1:3000\/api\/v1\/stats-reset/);
});

test('--reset-stats fails loudly when the local API is unavailable', t => {
  const f = fixture(t);
  const result = f.run('--reset-stats', { CURL_EXIT: '22' });
  assert.equal(result.status, 1, result.stderr);
  assert.match(result.stderr, /统计数据重置失败/);
  assert.doesNotMatch(result.stdout, /统计数据已重置/);
});
