import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8').replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);/, '\n');
const catalogRaw = readFileSync(new URL('../rules/catalog.json', import.meta.url), 'utf8');

function harness() {
  const pending = [], handlers = {}, storage = new Map();
  const context = vm.createContext({
    TextEncoder, btoa: s => Buffer.from(s, 'binary').toString('base64'),
    document: { documentElement: {}, body: {}, addEventListener(n, fn) { handlers[n] = fn; }, querySelector() { return null; }, querySelectorAll() { return []; } },
    localStorage: { getItem: k => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: k => storage.delete(k) },
    window: {},
    exec: command => new Promise(resolve => pending.push({ command, resolve })),
    setTimeout, clearTimeout, setInterval() { return 1; }, requestAnimationFrame() {}, cancelAnimationFrame() {},
  });
  vm.runInContext(source, context);
  return {
    context, pending, handlers,
    ...vm.runInContext('({state,parseCatalogJson,subscriptionAddMarkup,sortCatalogItems,catalogDeviceBrand,catalogBrandMatches,parseNetNewPreview,formatNetNewPreview,catalogPreviewMarkup,previewCatalogNetNew})', context),
  };
}

const addIndex = (markup, id) => markup.indexOf(`data-action="catalog-add" data-catalog-id="${id}"`);

test('a matching device brand floats its OEM telemetry rule to the top with the fit badge', () => {
  const h = harness();
  h.state.catalog = h.parseCatalogJson(catalogRaw);
  h.state.subscriptionAddMode = 'catalog';
  h.state.status = { device_brand: '  Redmi  ' };
  assert.equal(h.catalogDeviceBrand(), 'redmi');
  const markup = h.subscriptionAddMarkup();
  assert.ok(addIndex(markup, 'native-xiaomi') >= 0, 'the OEM rule is rendered');
  assert.ok(addIndex(markup, 'native-xiaomi') < addIndex(markup, '10007'), 'matched rule sorts above non-matching entries');
  assert.ok(addIndex(markup, 'native-xiaomi') < addIndex(markup, 'native-oppo'), 'matched rule sorts above other OEM rules');
  assert.equal((markup.match(/适配当前机型/g) || []).length, 1, 'only the matching OEM rule is highlighted');
  const rowStart = markup.lastIndexOf('<div class="catalog-row">', addIndex(markup, 'native-xiaomi'));
  const row = markup.slice(rowStart, addIndex(markup, 'native-xiaomi'));
  assert.match(row, /适配当前机型/);
});

test('an unknown or missing device brand never falsely highlights an OEM rule', () => {
  const h = harness();
  h.state.catalog = h.parseCatalogJson(catalogRaw);
  h.state.subscriptionAddMode = 'catalog';
  for (const status of [{ device_brand: 'unknown' }, { device_brand: '' }, {}, null]) {
    h.state.status = status;
    const markup = h.subscriptionAddMarkup();
    assert.doesNotMatch(markup, /适配当前机型/);
    assert.ok(addIndex(markup, '10007') < addIndex(markup, 'native-xiaomi'), 'unsorted catalog keeps its original order');
  }
  h.state.status = { device_brand: 'bad;cmd' };
  assert.equal(h.catalogDeviceBrand(), '');
});

test('net-new preview parses the helper JSON and renders one compact line', () => {
  const h = harness();
  const data = h.parseNetNewPreview('{"total":12,"net_new":5,"duplicate":7}\n[!] note on stderr');
  assert.deepEqual({ ...data }, { total: 12, net_new: 5, duplicate: 7 });
  const text = h.formatNetNewPreview(data);
  assert.equal(text, '共 12 条 · 预计净增 5 条（重复 7 条）');
  h.state.catalogPreview['native-xiaomi'] = { status: 'ok', text };
  const markup = h.catalogPreviewMarkup('native-xiaomi');
  assert.match(markup, /data-catalog-netnew="native-xiaomi"/);
  assert.match(markup, /共 12 条 · 预计净增 5 条（重复 7 条）/);
  assert.throws(() => h.parseNetNewPreview('not json'), /格式无效/);
  assert.throws(() => h.parseNetNewPreview('{"total":1,"net_new":-1,"duplicate":0}'), /格式无效/);
});

test('previewing a catalog item calls --preview-net-new and degrades without blocking add', async () => {
  const h = harness();
  const ok = h.previewCatalogNetNew('native-xiaomi');
  assert.match(h.pending[0].command, /bindhosts\.sh --preview-net-new native-xiaomi$/);
  assert.equal(h.state.catalogPreview['native-xiaomi'].status, 'loading');
  h.pending.shift().resolve({ errno: 0, stdout: '{"total":3,"net_new":2,"duplicate":1}' });
  await ok;
  assert.equal(h.state.catalogPreview['native-xiaomi'].status, 'ok');
  assert.equal(h.state.catalogPreview['native-xiaomi'].text, '共 3 条 · 预计净增 2 条（重复 1 条）');

  const zero = h.previewCatalogNetNew('native-xiaomi');
  h.pending.shift().resolve({ errno: 0, stdout: '{"total":0,"net_new":0,"duplicate":0}' });
  await zero;
  assert.equal(h.state.catalogPreview['native-xiaomi'].text, '共 0 条 · 预计净增 0 条（重复 0 条）');

  const offline = h.previewCatalogNetNew('native-xiaomi');
  h.pending.shift().resolve({ errno: 1, stdout: '', stderr: 'offline' });
  await offline;
  assert.equal(h.state.catalogPreview['native-xiaomi'].status, 'error');
  assert.match(h.state.catalogPreview['native-xiaomi'].text, /无法预览净增/);

  await h.previewCatalogNetNew('bad;cmd');
  assert.equal(h.pending.length, 0, 'invalid ids never reach the shell');
});

test('webroot keeps zero fetch() and XMLHttpRequest usage', () => {
  const dir = new URL('../webroot/', import.meta.url);
  for (const name of readdirSync(dir)) {
    const text = readFileSync(new URL(name, dir), 'utf8');
    assert.doesNotMatch(text, /\bfetch\s*\(/, `${name} must not call fetch()`);
    assert.doesNotMatch(text, /XMLHttpRequest/, `${name} must not use XMLHttpRequest`);
  }
});
