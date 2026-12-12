import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, chmodSync } from 'node:fs';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { rootFixture, shellPath } from './shell-fixture.mjs';

const catalog = JSON.parse(readFileSync(new URL('../rules/catalog.json', import.meta.url), 'utf8'));
const brandPattern = /^[a-z0-9][a-z0-9-]*$/;
const branded = catalog.items.filter(item => Array.isArray(item.brands));

function brandItems(brand) {
  return branded.filter(item => item.brands.includes(brand));
}

test('bundled catalog keeps its schema and tags OEM telemetry entries with normalized brands', () => {
  assert.equal(catalog.schemaVersion, 1);
  assert.ok(Number.isInteger(catalog.revision) && catalog.revision > 0);
  assert.ok(Array.isArray(catalog.items) && catalog.items.length > 0 && catalog.items.length <= 64);
  const ids = new Set();
  const urls = new Set();
  const seenBrands = new Set();
  for (const item of catalog.items) {
    for (const field of ['name', 'category', 'description', 'format', 'source']) {
      assert.equal(typeof item[field], 'string', `${item.id}: ${field}`);
      assert.ok(item[field].trim().length > 0, `${item.id}: ${field}`);
    }
    assert.match(item.id, /^[a-z0-9][a-z0-9-]{0,31}$/);
    assert.ok(!ids.has(item.id), `duplicate id: ${item.id}`);
    ids.add(item.id);
    assert.equal(typeof item.url, 'string');
    assert.ok(!urls.has(item.url), `duplicate url: ${item.url}`);
    urls.add(item.url);
    if (item.brands === undefined) continue;
    assert.ok(Array.isArray(item.brands) && item.brands.length > 0, `${item.id}: brands`);
    for (const brand of item.brands) {
      assert.equal(brand, brand.toLowerCase(), `${item.id}: ${brand}`);
      assert.match(brand, brandPattern, `${item.id}: ${brand}`);
      assert.ok(!seenBrands.has(brand), `brand reused across entries: ${brand}`);
      seenBrands.add(brand);
    }
  }
  assert.equal(branded.length, 5);
  const expectedUrls = {
    'native-xiaomi': 'https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.xiaomi.txt',
    'native-oppo': 'https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.oppo-realme.txt',
    'native-vivo': 'https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.vivo.txt',
    'native-samsung': 'https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.samsung.txt',
    'native-huawei': 'https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/native.huawei.txt',
  };
  for (const [id, url] of Object.entries(expectedUrls)) {
    assert.equal(catalog.items.find(item => item.id === id)?.url, url);
  }
});

test('device brand matching selects the OEM telemetry recommendation', () => {
  const expected = {
    xiaomi: 'native-xiaomi', redmi: 'native-xiaomi', poco: 'native-xiaomi', mi: 'native-xiaomi',
    oppo: 'native-oppo', realme: 'native-oppo', oneplus: 'native-oppo',
    vivo: 'native-vivo', iqoo: 'native-vivo',
    samsung: 'native-samsung',
    huawei: 'native-huawei', honor: 'native-huawei',
  };
  for (const [brand, id] of Object.entries(expected)) {
    const matches = brandItems(brand);
    assert.equal(matches.length, 1, `${brand}: ${matches.map(item => item.id)}`);
    assert.equal(matches[0].id, id);
    assert.ok(matches[0].category);
  }
  assert.equal(brandItems('unknownbrand').length, 0);
});

function fixture(t) {
  const root = rootFixture(t);
  root.addBusybox('Magisk');
  const module = path.join(root.dir, 'module');
  const agh = path.join(root.dir, 'agh');
  const state = path.join(root.dir, 'state');
  const filters = path.join(agh, 'bin', 'userfilters');
  for (const dir of [path.join(module, 'scripts'), path.join(module, 'rules'), filters, state]) mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(module, 'scripts', 'compat.sh'), readFileSync(root.compatFile, 'utf8'));
  writeFileSync(path.join(module, 'rules', 'catalog.json'), readFileSync(new URL('../rules/catalog.json', import.meta.url), 'utf8'));
  const script = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8')
    .replace('AGH=/data/adb/adblockpro', `AGH=${shellPath(agh)}`)
    .replace('STATE=/data/adb/bindhosts_personal', `STATE=${shellPath(state)}`);
  const entry = path.join(module, 'bindhosts.sh');
  writeFileSync(entry, script);

  const getprop = path.join(root.dir, 'getprop');
  writeFileSync(getprop, `#!/bin/sh
case "$1" in
  ro.product.brand) printf '%s\\n' "\${FAKE_BRAND-Redmi}" ;;
  ro.product.manufacturer) printf '%s\\n' "\${FAKE_MANUFACTURER-Xiaomi}" ;;
esac
exit 0
`);
  chmodSync(getprop, 0o755);

  const cachePath = url => path.join(filters, 'adblock-pro-source-' + createHash('sha256').update(url).digest('hex') + '.txt');
  const run = (args, extraEnv = {}) => spawnSync('bash', [shellPath(entry), ...args], {
    encoding: 'utf8',
    timeout: 15000,
    env: {
      ...root.env('Magisk'),
      PATH: root.dir + path.delimiter + process.env.PATH,
      ...extraEnv,
    },
  });
  return { root, module, agh, state, filters, cachePath, run };
}

function previewOf(result) {
  assert.equal(result.status, 0, result.stderr);
  return JSON.parse(result.stdout.trim());
}

test('net-new preview deduplicates candidate rules against all active caches', t => {
  const f = fixture(t);
  const sourceUrl = 'https://example.org/active-list.txt';
  writeFileSync(f.cachePath(sourceUrl), [
    '! active source',
    '||ads.example.com^',
    '0.0.0.0 tracker.example.org',
    'listed.example.com',
  ].join('\n') + '\n');
  writeFileSync(path.join(f.state, 'sources-applied.txt'), sourceUrl + '\n');
  writeFileSync(path.join(f.filters, 'adblock-pro-user-rules.txt'), '! personal\n||personal.example.com^\n');

  const candidate = path.join(f.root.dir, 'candidate.txt');
  writeFileSync(candidate, [
    '! candidate header',
    '# host style comment',
    '',
    '||ads.example.com^',
    '||ads.example.com^',
    '||new.example.net^',
    '0.0.0.0 tracker.example.org',
    'personal.example.com',
    'fresh.example.io',
    'example.com^',
    '||allow.example.com^$third-party',
    'example.net##.ad-banner',
    '/^ad[0-9]+\\./',
    '||wild*.example.com^',
  ].join('\n') + '\n');

  const preview = previewOf(f.run(['--preview-net-new', shellPath(candidate)]));
  assert.deepEqual(preview, { total: 7, net_new: 4, duplicate: 3 });

  const repeat = previewOf(f.run(['--preview-net-new', shellPath(candidate)]));
  assert.deepEqual(repeat, preview);
});

test('net-new preview resolves a catalog id to its cached source', t => {
  const f = fixture(t);
  const activeUrl = 'https://example.org/other-active.txt';
  writeFileSync(f.cachePath(activeUrl), '||unrelated.example.com^\n');
  writeFileSync(path.join(f.state, 'sources-applied.txt'), activeUrl + '\n');
  const xiaomi = catalog.items.find(item => item.id === 'native-xiaomi');
  writeFileSync(f.cachePath(xiaomi.url), '||telemetry.mi.com^\n0.0.0.0 tracking.miui.com\n');
  const preview = previewOf(f.run(['--preview-net-new', 'native-xiaomi']));
  assert.deepEqual(preview, { total: 2, net_new: 2, duplicate: 0 });
});

test('net-new preview handles missing and oversized inputs without crashing', t => {
  const f = fixture(t);
  const missing = f.run(['--preview-net-new', shellPath(path.join(f.root.dir, 'missing.txt'))]);
  assert.notEqual(missing.status, 0);
  assert.deepEqual(JSON.parse(missing.stdout.trim()), { total: 0, net_new: 0, duplicate: 0 });

  const candidate = path.join(f.root.dir, 'large.txt');
  writeFileSync(candidate, '||too-large.example^\n');
  const oversized = f.run(['--preview-net-new', shellPath(candidate)], { ABP_PREVIEW_MAX_BYTES: '8' });
  assert.notEqual(oversized.status, 0);
  assert.deepEqual(JSON.parse(oversized.stdout.trim()), { total: 0, net_new: 0, duplicate: 0 });
});

test('device brand helper normalizes brand and manufacturer for catalog matching', t => {
  const f = fixture(t);
  const run = (brand, extra = {}) => f.run(['--device-brand'], { FAKE_BRAND: brand, ...extra });

  const redmi = run('Redmi');
  assert.equal(redmi.status, 0, redmi.stderr);
  assert.equal(redmi.stdout.trim(), 'redmi');
  assert.deepEqual(brandItems(redmi.stdout.trim()).map(item => item.id), ['native-xiaomi']);

  assert.equal(run('OPPO').stdout.trim(), 'oppo');
  assert.deepEqual(brandItems('oppo').map(item => item.id), ['native-oppo']);
  assert.equal(run('vivo').stdout.trim(), 'vivo');
  assert.equal(run('SAMSUNG').stdout.trim(), 'samsung');
  assert.deepEqual(brandItems('samsung').map(item => item.id), ['native-samsung']);

  const honor = run('', { FAKE_MANUFACTURER: 'HONOR' });
  assert.equal(honor.status, 0, honor.stderr);
  assert.equal(honor.stdout.trim(), 'honor');
  assert.deepEqual(brandItems('honor').map(item => item.id), ['native-huawei']);

  assert.equal(run('', { FAKE_MANUFACTURER: '' }).stdout.trim(), 'unknown');
});