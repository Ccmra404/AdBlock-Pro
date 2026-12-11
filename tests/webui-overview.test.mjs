import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);[\s\S]*$/, '\n');

function setup() {
  const handlers = {};
  const sheetDomain = { textContent: '' };
  const sheetActions = [{ dataset: {} }, { dataset: {} }, { dataset: {} }];
  const sheetClasses = new Set();
  const sheetLayer = {
    hidden: true,
    classList: {
      add(name) { sheetClasses.add(name); },
      remove(name) { sheetClasses.delete(name); },
      contains(name) { return sheetClasses.has(name); },
    },
    querySelector(selector) { return selector === '.sheet-domain' ? sheetDomain : null; },
    querySelectorAll(selector) { return selector === '[data-top-action]' ? sheetActions : []; },
  };
  const bodyClasses = new Set();
  const toastNode = { hidden: true, textContent: '' };
  const modal = {
    open: false, innerHTML: '', callback: null,
    showModal() { this.open = true; },
    close() { this.open = false; },
    querySelector() { return { focus() {} }; },
  };
  const document = {
    documentElement: { dataset: {} },
    body: { classList: { add(n) { bodyClasses.add(n); }, remove(n) { bodyClasses.delete(n); } } },
    activeElement: null,
    addEventListener(type, handler) { handlers[type] = handler; },
    querySelector(selector) {
      if (selector === '#toast') return toastNode;
      if (selector === '#top-sheet') return sheetLayer;
      if (selector === '#modal') return modal;
      return null;
    },
    querySelectorAll() { return []; },
  };
  const context = vm.createContext({
    document, window: {}, localStorage: { getItem() { return null; } },
    setTimeout(callback) { callback(); return 1; }, clearTimeout() {},
    requestAnimationFrame(callback) { callback(); return 1; }, cancelAnimationFrame() {},
    exec() { throw new Error('No shell request expected'); },
  });
  vm.runInContext(source, context);
  const api = vm.runInContext('({ state })', context);
  return { context, state: api.state, handlers, modal, toastNode, sheetLayer, sheetDomain, sheetActions, sheetClasses, bodyClasses };
}

const stats = (blocked, queried) => ({
  state: 'active', dns_core_running: '1', dns_listener: '1', dns_takeover: 'on', dns_redirect: '1',
  filtering_enabled: 'true', dns_stats_json: { num_dns_queries: 1000, num_blocked_filtering: 250, top_blocked_domains: blocked, top_queried_domains: queried },
});

test('rankedDomains sorts, de-duplicates and reads the selected ranking', () => {
  const h = setup();
  h.state.status = stats(
    [{ domain: 'b.example', count: 3 }, { domain: 'a.example', count: 9 }, { domain: 'a.example', count: 9 }, { domain: '', count: 4 }, { domain: 'c.example', count: -1 }],
    [{ domain: 'q.example', count: 7 }],
  );
  const blocked = vm.runInContext('rankedDomains(state.status.dns_stats_json, "blocked")', h.context);
  assert.deepEqual(Array.from(blocked, item => item.domain), ['a.example', 'b.example']);
  const queried = vm.runInContext('rankedDomains(state.status.dns_stats_json, "queried")', h.context);
  assert.deepEqual(Array.from(queried, item => item.domain), ['q.example']);
  const h2 = setup();
  assert.equal(vm.runInContext('rankedDomains(null, "blocked").length', h2.context), 0);
});

test('blockedRate needs a positive query total and caps at 100%', () => {
  const h = setup();
  assert.equal(vm.runInContext('blockedRate({ num_dns_queries: 0, num_blocked_filtering: 1 })', h.context), null);
  assert.equal(vm.runInContext('blockedRate({ num_blocked_filtering: 1 })', h.context), null);
  assert.equal(vm.runInContext('blockedRate({ num_dns_queries: 200, num_blocked_filtering: 50 })', h.context), 25);
  assert.equal(vm.runInContext('blockedRate({ num_dns_queries: 10, num_blocked_filtering: 50 })', h.context), 100);
});

test('home shows Top 5 with scaleX bars and switches the ranking source', () => {
  const h = setup();
  h.state.status = stats(
    ['a', 'b', 'c', 'd', 'e', 'f'].map((name, index) => ({ domain: `${name}.example`, count: 60 - index * 10 })),
    [{ domain: 'query-only.example', count: 5 }],
  );
  const blockedHtml = vm.runInContext('homePage()', h.context);
  assert.equal((blockedHtml.match(/data-action="top-open"/g) || []).length, 5);
  assert.match(blockedHtml, /transform:scaleX\(1\.000\)/);
  assert.match(blockedHtml, /data-domain="a\.example"/);
  assert.doesNotMatch(blockedHtml, /f\.example/);
  assert.match(blockedHtml, /data-action="top-more"/);
  assert.match(blockedHtml, /查看 Top 20/);
  assert.doesNotMatch(blockedHtml, /query-only\.example/);

  h.state.topMode = 'queried';
  const queriedHtml = vm.runInContext('homePage()', h.context);
  assert.match(queriedHtml, /data-domain="query-only\.example"/);
  assert.match(queriedHtml, /data-mode="queried"/);
  assert.doesNotMatch(queriedHtml, /a\.example/);
  assert.match(queriedHtml, /data-action="top-more" hidden/, 'Top 20 stays hidden when there are only five rows');
});

test('empty statistics render an empty state instead of a broken card', () => {
  const h = setup();
  const html = vm.runInContext('homePage()', h.context);
  assert.match(html, /class="rank-empty">暂无统计数据</);
  assert.match(html, /data-metric="rate">—</);
});

test('ranking markup escapes domains from the resolver statistics', () => {
  const h = setup();
  h.state.status = stats([{ domain: 'a"><svg onload=alert(1)', count: 2 }], []);
  const rendered = vm.runInContext('homePage()', h.context);
  assert.doesNotMatch(rendered, /<svg onload/);
  assert.match(rendered, /a&quot;&gt;&lt;svg onload=alert\(1\)/);
});

test('tapping a domain opens the action sheet with all three actions bound', () => {
  const h = setup();
  vm.runInContext('openTopSheet("ads.example")', h.context);
  assert.equal(h.sheetLayer.hidden, false);
  assert.equal(h.sheetClasses.has('open'), true);
  assert.equal(h.bodyClasses.has('sheet-open'), true);
  assert.equal(h.sheetDomain.textContent, 'ads.example');
  for (const button of h.sheetActions) assert.equal(button.dataset.domain, 'ads.example');
});

test('the sheet whitelist action confirms first and applies the domain', async () => {
  const h = setup();
  const calls = [];
  vm.runInContext('savePersonalDomain = async (action, value, kind) => { calls.push([action, value, kind]); };', Object.assign(h.context, { calls }));
  const button = { dataset: { action: 'top-allow', domain: 'ads.example' } };
  await h.handlers.click({ target: { closest: selector => selector === '[data-action], [data-filter]' ? button : null } });
  assert.match(h.modal.innerHTML, /ads\.example/);
  assert.match(h.modal.innerHTML, /确认放行/);
  await h.modal.callback();
  assert.equal(JSON.stringify(calls), JSON.stringify([['add-whitelist', 'ads.example', 'whitelist']]));
  assert.match(h.toastNode.textContent, /已放行 ads\.example/);
});

test('an invalid domain never reaches the whitelist command', async () => {
  const h = setup();
  const calls = [];
  vm.runInContext('savePersonalDomain = async () => { calls.push("called"); };', Object.assign(h.context, { calls }));
  const button = { dataset: { action: 'top-block', domain: 'not a domain' } };
  await h.handlers.click({ target: { closest: selector => selector === '[data-action], [data-filter]' ? button : null } });
  assert.equal(h.modal.innerHTML, '');
  assert.match(h.toastNode.textContent, /域名格式无效/);
  assert.equal(JSON.stringify(calls), '[]');
});

test('the scrim closes the sheet and releases the scroll lock', async () => {
  const h = setup();
  vm.runInContext('openTopSheet("ads.example")', h.context);
  const scrim = { dataset: { closeLayer: 'top-sheet' } };
  await h.handlers.click({ target: { closest: selector => selector === '[data-close-layer]' ? scrim : null } });
  assert.equal(h.sheetClasses.has('open'), false);
  assert.equal(h.sheetLayer.hidden, true);
  assert.equal(h.bodyClasses.has('sheet-open'), false);
  assert.equal(h.state.topSheet, '');
});
