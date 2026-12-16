import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const checker = fileURLToPath(new URL('../tools/verify_apk_webroot.py', import.meta.url));
const python = process.platform === 'win32' ? 'python' : 'python3';

const WEBROOT_FILES = {
  'index.html': '<!doctype html><title>fixture</title>',
  'app.js': 'console.log("fixture");\n',
  'style.css': 'body { margin: 0; }\n',
  'assets/icon.svg': '<svg xmlns="http://www.w3.org/2000/svg"/>\n',
};

function fixture(t, assets) {
  const root = mkdtempSync(path.join(tmpdir(), 'abp-apk-webroot-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));

  const webroot = path.join(root, 'webroot');
  mkdirSync(webroot, { recursive: true });
  for (const [name, data] of Object.entries(WEBROOT_FILES)) {
    const target = path.join(webroot, ...name.split('/'));
    mkdirSync(path.dirname(target), { recursive: true });
    writeFileSync(target, data);
  }

  const apk = path.join(root, 'app.apk');
  const entries = { 'AndroidManifest.xml': 'manifest', 'classes.dex': 'dex', ...assets };
  const result = spawnSync(python, ['-c', `import json, sys, zipfile
with zipfile.ZipFile(sys.argv[1], 'w') as archive:
    for name, text in json.loads(sys.argv[2]).items():
        archive.writestr(name, text)
`, apk, JSON.stringify(entries)], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr);

  return { apk, webroot };
}

function verify(apk, webroot) {
  return spawnSync(python, [checker, apk, webroot], { encoding: 'utf8' });
}

function matchingAssets(overrides = {}) {
  const assets = {};
  for (const [name, data] of Object.entries(WEBROOT_FILES)) {
    assets[`assets/${name}`] = data;
  }
  return { ...assets, ...overrides };
}

test('passes when APK assets match the recursive webroot file set byte for byte', t => {
  const { apk, webroot } = fixture(t, matchingAssets());
  const result = verify(apk, webroot);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /APK assets\/ matches webroot\//);
});

test('ignores AGP ART baseline profiles under assets/dexopt/ while still rejecting other extras', t => {
  const { apk, webroot } = fixture(t, matchingAssets({
    'assets/dexopt/baseline.prof': 'prof-bytes',
    'assets/dexopt/baseline.profm': 'profm-bytes',
  }));
  const result = verify(apk, webroot);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /APK assets\/ matches webroot\//);
});

test('fails when a webroot file is missing from APK assets', t => {
  const assets = matchingAssets();
  delete assets['assets/assets/icon.svg'];
  const { apk, webroot } = fixture(t, assets);
  const result = verify(apk, webroot);
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /missing from APK assets\/: assets\/icon\.svg/);
});

test('fails when APK assets contains an unexpected extra file', t => {
  const { apk, webroot } = fixture(t, matchingAssets({ 'assets/unknown.txt': 'extra' }));
  const result = verify(apk, webroot);
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /unexpected files in APK assets\/: unknown\.txt/);
});

test('fails when an APK asset has different bytes from webroot', t => {
  const { apk, webroot } = fixture(t, matchingAssets({ 'assets/app.js': 'console.log("tampered");\n' }));
  const result = verify(apk, webroot);
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /SHA-256 differs\): app\.js/);
});
