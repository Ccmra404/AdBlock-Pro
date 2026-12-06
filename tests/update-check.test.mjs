import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, readdirSync, chmodSync } from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const original = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8');

function setup(t, curlScript) {
  const f = rootFixture(t);
  f.addBusybox('KernelSU');
  const modDir = path.join(f.dir, 'mod');
  const dataDir = path.join(f.dir, 'data');
  mkdirSync(path.join(modDir, 'scripts'), { recursive: true });
  mkdirSync(dataDir, { recursive: true });
  writeFileSync(path.join(modDir, 'scripts', 'compat.sh'), readFileSync(f.compatFile, 'utf8'));
  writeFileSync(path.join(modDir, 'module.prop'), 'id=bindhosts_personal\nversion=v0.14.8\nversionCode=63\nupdateJson=https://github.com/Ccmra404/AdBlock-Pro/releases/latest/download/update.json\n');
  const configScript = path.join(modDir, 'webui-config.sh');
  writeFileSync(configScript, original.replace('DIR=/data/adb/bindhosts_personal', `DIR=${shellPath(dataDir)}`));
  const curlPath = path.join(f.dir, 'fake-curl');
  writeFileSync(curlPath, curlScript);
  chmodSync(curlPath, 0o755);
  return { f, modDir, dataDir, configScript, curlPath };
}

test('check-update uses private DIR mktemp, official GitHub URL only, and cleans up on success and failure', t => {
  const ok = setup(t, `#!/bin/sh
out=""
url=""
while [ "$#" -gt 0 ]; do
  case "$1" in -o) out="$2"; shift 2 ;; http*) url="$1"; shift ;; *) shift ;; esac
done
printf '%s\\n' "$url" > "\${ABP_URL_LOG}"
printf '%s\\n' "$out" > "\${ABP_OUT_LOG}"
printf '{"version":"v0.15.0","versionCode":64}\\n' > "$out"
`);
  const urlLog = path.join(ok.f.dir, 'url.log');
  const outLog = path.join(ok.f.dir, 'out.log');
  const res = spawnSync('sh', [shellPath(ok.configScript), 'check-update'], {
    encoding: 'utf8',
    env: { ...ok.f.env('KernelSU'), CURL: shellPath(ok.curlPath), ABP_URL_LOG: shellPath(urlLog), ABP_OUT_LOG: shellPath(outLog) },
  });
  assert.equal(res.status, 0, res.stderr);
  assert.equal(readFileSync(urlLog, 'utf8').trim(), 'https://github.com/Ccmra404/AdBlock-Pro/releases/latest/download/update.json');
  const tmpUsed = readFileSync(outLog, 'utf8').trim();
  assert.equal(tmpUsed.startsWith(shellPath(ok.dataDir) + '/.abp-update.'), true);
  assert.equal(readdirSync(ok.dataDir).filter(x => x.startsWith('.abp-update.')).length, 0);
  assert.match(res.stdout, /^v0\.14\.8\t63\r?\n\{"version":"v0\.15\.0","versionCode":64\}/);

  const fail = setup(t, '#!/bin/sh\nexit 22\n');
  const resFail = spawnSync('sh', [shellPath(fail.configScript), 'check-update'], {
    encoding: 'utf8',
    env: { ...fail.f.env('KernelSU'), CURL: shellPath(fail.curlPath) },
  });
  assert.notEqual(resFail.status, 0);
  assert.equal(readdirSync(fail.dataDir).filter(x => x.startsWith('.abp-update.')).length, 0);
});

test('check-update fails cleanly when private directory cannot be created', t => {
  const f = rootFixture(t);
  f.addBusybox('KernelSU');
  const modDir = path.join(f.dir, 'mod');
  const blockedFile = path.join(f.dir, 'not-a-dir');
  mkdirSync(path.join(modDir, 'scripts'), { recursive: true });
  writeFileSync(blockedFile, 'occupied');
  writeFileSync(path.join(modDir, 'scripts', 'compat.sh'), readFileSync(f.compatFile, 'utf8'));
  writeFileSync(path.join(modDir, 'module.prop'), 'id=bindhosts_personal\nversion=v0.14.8\nversionCode=63\nupdateJson=https://github.com/Ccmra404/AdBlock-Pro/releases/latest/download/update.json\n');
  const configScript = path.join(modDir, 'webui-config.sh');
  writeFileSync(configScript, original.replace('DIR=/data/adb/bindhosts_personal', `DIR=${shellPath(blockedFile)}`));
  const curlPath = path.join(f.dir, 'fake-curl');
  writeFileSync(curlPath, '#!/bin/sh\nexit 0\n');
  chmodSync(curlPath, 0o755);
  const res = spawnSync('sh', [shellPath(configScript), 'check-update'], {
    encoding: 'utf8',
    env: { ...f.env('KernelSU'), CURL: shellPath(curlPath) },
  });
  assert.notEqual(res.status, 0);
});

test('aboutUpdateMarkup stacks copy and action button vertically across all states', () => {
  const app = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8');
  const css = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');
  const fnMatch = app.match(/function aboutUpdateMarkup\(\) \{[\s\S]*?\n\}/);
  assert.ok(fnMatch);
  const block = fnMatch[0];
  assert.equal((block.match(/class="notice[^"]*module-update-notice"/g) || []).length, 3);
  assert.equal((block.match(/class="module-update-copy"/g) || []).length, 3);
  assert.equal((block.match(/class="btn-row module-update-actions"/g) || []).length, 3);
  assert.match(css, /\.module-update-notice\{[^}]*flex-direction:column;align-items:stretch/);
  assert.match(css, /\.module-update-actions \.btn svg\{color:currentColor\}/);
  assert.match(css, /@media\(max-width:420px\)\{\.module-update-actions \.btn\{width:100%\}\}/);
  assert.match(css, /@media\(max-width:360px\)\{\.mobile-item span\{white-space:nowrap\}\}/);
});
