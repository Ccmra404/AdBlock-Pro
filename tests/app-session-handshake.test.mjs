import test from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import { execFileSync, spawnSync } from 'node:child_process';
import { chmodSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const APP_SESSION_SCRIPT = new URL('../scripts/app-session.sh', import.meta.url).pathname;
const TOOL_SCRIPT = readFileSync(new URL('../scripts/tool.sh', import.meta.url), 'utf8');
const CUSTOMIZE_SCRIPT = readFileSync(new URL('../customize.sh', import.meta.url), 'utf8');

function withUnixSocket(fn) {
  return new Promise((resolve, reject) => {
    const dir = mkdtempSync(join(tmpdir(), 'abp-app-session-'));
    const sockPath = join(dir, 'abp-dns.sock');
    const server = net.createServer();
    server.listen(sockPath, async () => {
      try {
        await fn(dir, sockPath);
        resolve();
      } catch (err) {
        reject(err);
      } finally {
        server.close();
        rmSync(dir, { recursive: true, force: true });
      }
    });
    server.on('error', (err) => {
      rmSync(dir, { recursive: true, force: true });
      reject(err);
    });
  });
}

function makeFakeCurl(dir, logFile, responseBody = '{"port":41234,"token":"deadbeef"}', exitCode = 0) {
  const curlPath = join(dir, 'curl');
  writeFileSync(
    curlPath,
    `#!/bin/sh
printf '%s\\n' "$@" > ${JSON.stringify(logFile)}
${responseBody ? `printf '%s\\n' ${JSON.stringify(responseBody)}` : ''}
exit ${exitCode}
`,
    { mode: 0o755 },
  );
  chmodSync(curlPath, 0o755);
  return curlPath;
}

test('app-session.sh sends POST /api/v1/app/session over UDS for valid app UIDs', async () => {
  await withUnixSocket((dir, sockPath) => {
    const logFile = join(dir, 'curl.args');
    const curlPath = makeFakeCurl(dir, logFile);

    for (const [input, expectedUid] of [['10234', '10234'], ['1010234', '1010234'], ['0010500', '10500']]) {
      const res = spawnSync('sh', [APP_SESSION_SCRIPT, input], {
        env: { ...process.env, AGH_DIR: dir, ABP_CONTROL_SOCK: sockPath, ABP_CURL: curlPath },
        encoding: 'utf8',
      });
      assert.equal(res.status, 0, `expected success for uid=${input}: ${res.stderr}`);
      assert.equal(res.stdout.trim(), '{"port":41234,"token":"deadbeef"}');
      const args = readFileSync(logFile, 'utf8').trim().split('\n');
      assert.ok(args.includes('--unix-socket'));
      assert.ok(args.includes(sockPath));
      assert.ok(args.includes('--noproxy'));
      assert.ok(args.includes('POST'));
      assert.ok(args.includes(`{"uid":${expectedUid}}`));
      assert.ok(args.includes('http://localhost/api/v1/app/session'));
    }
  });
});

test('app-session.sh rejects invalid, out-of-range, and injection UIDs before invoking curl', async () => {
  await withUnixSocket((dir, sockPath) => {
    const logFile = join(dir, 'curl.args');
    const curlPath = makeFakeCurl(dir, logFile);

    const invalidArgs = [
      [],
      [''],
      ['0'],
      ['1000'],
      ['2000'],
      ['9999'],
      ['20000'],
      ['99000'],
      ['1000000000'],
      ['-10234'],
      ['10234;id'],
      ['10234', 'extra'],
      ['abc'],
    ];
    for (const argv of invalidArgs) {
      const res = spawnSync('sh', [APP_SESSION_SCRIPT, ...argv], {
        env: { ...process.env, AGH_DIR: dir, ABP_CONTROL_SOCK: sockPath, ABP_CURL: curlPath },
        encoding: 'utf8',
      });
      assert.notEqual(res.status, 0, `expected failure for argv=${JSON.stringify(argv)}`);
      assert.equal(res.stdout.trim(), '');
      assert.throws(() => statSync(logFile), 'curl must never be invoked for invalid UIDs');
    }
  });
});

test('app-session.sh fails cleanly when socket is missing or curl fails', async () => {
  await withUnixSocket((dir, sockPath) => {
    const logFile = join(dir, 'curl.args');
    const curlPath = makeFakeCurl(dir, logFile, '', 22);

    const missingSock = spawnSync('sh', [APP_SESSION_SCRIPT, '10234'], {
      env: { ...process.env, AGH_DIR: dir, ABP_CONTROL_SOCK: join(dir, 'missing.sock'), ABP_CURL: curlPath },
      encoding: 'utf8',
    });
    assert.notEqual(missingSock.status, 0);
    assert.match(missingSock.stderr, /control socket is unavailable/);

    const curlErr = spawnSync('sh', [APP_SESSION_SCRIPT, '10234'], {
      env: { ...process.env, AGH_DIR: dir, ABP_CONTROL_SOCK: sockPath, ABP_CURL: curlPath },
      encoding: 'utf8',
    });
    assert.equal(curlErr.status, 22);
  });
});

test('tool.sh passes -app-listen and -app-signers only when app-signers.conf is non-empty', () => {
  assert.match(TOOL_SCRIPT, /app_control_enabled\(\) \{\s+\[ -s "\$AGH_DIR\/app-signers\.conf" \]\s+\}/);
  assert.match(TOOL_SCRIPT, /if app_control_enabled; then\s+set -- "\$@" -app-listen 127\.0\.0\.1:0 -app-signers "\$AGH_DIR\/app-signers\.conf"/);
});

test('customize.sh update_app_signers seeds official signer, merges bundled APK signer, preserves custom lines, and chmods 600', () => {
  const match = CUSTOMIZE_SCRIPT.match(/update_app_signers\(\) \{[\s\S]*?\n\}/);
  assert.ok(match, 'update_app_signers() must exist in customize.sh');

  const dir = mkdtempSync(join(tmpdir(), 'abp-signers-'));
  try {
    const dataDir = join(dir, 'data');
    const modDir = join(dir, 'mod');
    execFileSync('mkdir', ['-p', dataDir, modDir]);

    const fakeCore = join(dir, 'abp-dns');
    const customBundledFp = 'sha256:' + 'a'.repeat(64);
    const existingCustomFp = 'sha256:' + 'b'.repeat(64);
    writeFileSync(fakeCore, `#!/bin/sh\necho ${customBundledFp}\n`, { mode: 0o755 });
    chmodSync(fakeCore, 0o755);
    writeFileSync(join(modDir, 'AdBlock-Pro.apk'), 'dummy-apk');
    writeFileSync(join(dataDir, 'app-signers.conf'), `# user custom\n${existingCustomFp}\n`);

    const snippet = `
DATA_DIR=${JSON.stringify(dataDir)}
MODPATH=${JSON.stringify(modDir)}
installed_core=${JSON.stringify(fakeCore)}
BB=busybox
if ! command -v busybox >/dev/null 2>&1; then
  BB=$(mktemp)
  printf '#!/bin/sh\\nexec "$@"\\n' > "$BB"
  chmod 755 "$BB"
fi
${match[0]}
update_app_signers
update_app_signers
`;
    const res = spawnSync('sh', ['-c', snippet], { encoding: 'utf8' });
    assert.equal(res.status, 0, res.stderr);

    const confPath = join(dataDir, 'app-signers.conf');
    const lines = readFileSync(confPath, 'utf8').trim().split('\n');
    assert.ok(lines.includes('# user custom'), 'preserves user comments');
    assert.ok(lines.includes(existingCustomFp), 'preserves user custom fingerprint');
    assert.ok(lines.includes('sha256:06d616e8ad3f54bbc0ae840ceec67e24c7b322e4f87033ba05e656e9ca7fa000'), 'seeds official Release signer');
    assert.ok(lines.includes(customBundledFp), 'merges dynamically extracted APK signer');
    assert.equal(lines.filter((l) => l === customBundledFp).length, 1, 'deduplicates across repeated runs');
    assert.equal(statSync(confPath).mode & 0o777, 0o600, 'app-signers.conf must be mode 0600');
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
