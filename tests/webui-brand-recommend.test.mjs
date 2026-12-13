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
    ...vm.runInContext('({state,parseCatalogJson,subscriptionAddMarkup,sortCatalogItems,catalogDeviceBrand,catalogBrandMatches})', context),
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

test('catalog cards keep the title, description and add action without any net-new preview UI', () => {
  const h = harness();
  h.state.catalog = h.parseCatalogJson(catalogRaw);
  h.state.subscriptionAddMode = 'catalog';
  const markup = h.subscriptionAddMarkup();
  assert.doesNotMatch(markup, /catalog-preview|catalog-netnew|预览净增|净增/);
  assert.ok(addIndex(markup, 'native-xiaomi') >= 0, 'the add button remains');
  assert.match(markup, /小米 \/ Redmi \/ POCO 设备遥测/);
  assert.match(markup, /HaGeZi 维护的小米设备与系统内置遥测拦截规则/);
  assert.equal((markup.match(/data-action="catalog-add"/g) || []).length,
    h.state.catalog.items.filter(item => item.special !== 'shared').length,
    'every non-shared catalog row offers exactly one add action');
});

test('webroot keeps zero fetch() and XMLHttpRequest usage', () => {
  const dir = new URL('../webroot/', import.meta.url);
  for (const name of readdirSync(dir)) {
    const text = readFileSync(new URL(name, dir), 'utf8');
    assert.doesNotMatch(text, /\bfetch\s*\(/, `${name} must not call fetch()`);
    assert.doesNotMatch(text, /XMLHttpRequest/, `${name} must not use XMLHttpRequest`);
  }
});
