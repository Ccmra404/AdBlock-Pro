import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

class Fragment {
  constructor() { this.children = []; this.parent = null; }
  get firstChild() { return this.children[0] || null; }
  appendChild(node) {
    if (node instanceof Fragment) {
      while (node.firstChild) this.appendChild(node.firstChild);
      return node;
    }
    if (node.parent) {
      const list = node.parent.children;
      list.splice(list.indexOf(node), 1);
    }
    this.children.push(node);
    node.parent = this;
    return node;
  }
}

function setup() {
  const pending = [], frames = [], timers = [];
  const host = new Fragment();
  const document = {
    documentElement: { dataset: {} }, body: {},
    querySelector(selector) { return selector === '#page-content' ? host : null; },
    querySelectorAll() { return []; },
    createDocumentFragment() { return new Fragment(); },
    addEventListener() {},
  };
  const context = vm.createContext({
    document, window: {},
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    requestAnimationFrame(callback) { frames.push(callback); return frames.length; },
    cancelAnimationFrame() {},
    setTimeout(callback) { timers.push(callback); return timers.length; },
    clearTimeout() {},
    setInterval() {},
    exec(command) { return new Promise(resolve => pending.push({ command, resolve })); },
  });
  vm.runInContext(source, context);
  const state = vm.runInContext('state', context);
  return {
    host, context, state, pending, frames, timers,
    go(page) { context.nextPage = page; vm.runInContext('navigate(nextPage)', context); },
    flushScheduled() {
      while (frames.length) frames.shift()();
      while (timers.length) timers.shift()();
    },
    setCached(page, fragment) {
      context.fixtureFragment = fragment;
      context.fixturePage = page;
      vm.runInContext('pageFragments.set(fixturePage, fixtureFragment)', context);
    },
  };
}

test('returning to rules restores original DOM instead of rebuilding it', () => {
  const h = setup();
  h.state.page = 'lists';
  const listNode = { name: 'lists' };
  const ruleNode = { name: 'rules', userInput: 'not lost' };
  const ruleFragment = new Fragment();
  ruleFragment.appendChild(ruleNode);
  h.host.appendChild(listNode);
  h.setCached('rules', ruleFragment);

  h.go('rules');
  assert.equal(h.host.firstChild, ruleNode);
  assert.equal(h.host.firstChild.userInput, 'not lost');
  assert.equal(h.state.page, 'rules');
  h.go('lists');
  assert.equal(h.host.firstChild, listNode);
  h.go('rules');
  assert.equal(h.host.firstChild, ruleNode, 'DOM identity and form state are retained');
});

test('navigation does not call KernelSU before the first rendered frame', () => {
  const h = setup();
  h.state.page = 'lists';
  h.host.appendChild({ name: 'lists' });
  const rules = new Fragment();
  rules.appendChild({ name: 'rules' });
  h.setCached('rules', rules);
  h.go('rules');
  assert.equal(h.pending.length, 0);
  assert.equal(h.frames.length, 1);
  h.frames.shift()();
  assert.equal(h.pending.length, 0);
  h.timers.shift()();
  assert.equal(h.pending.length, 1);
  assert.match(h.pending[0].command, /config list-sources(?:\s|$)/);
});

test('rapid navigation cancels the previous tab native load', () => {
  const h = setup();
  h.state.page = 'lists';
  h.host.appendChild({ name: 'lists' });
  const rules = new Fragment();
  rules.appendChild({ name: 'rules' });
  h.setCached('rules', rules);
  h.go('rules');
  h.go('lists');
  h.flushScheduled();
  assert.equal(h.pending.filter(x => x.command.includes('list-sources')).length, 0);
});


test('cached logs paint data fetched in the background even before TTL expires', () => {
  const h = setup();
  h.state.page = 'home';
  const cached = new Fragment(); cached.appendChild({ name: 'logs' });
  h.setCached('logs', cached);
  vm.runInContext('let logPaints = 0; renderLogList = () => { logPaints++; };', h.context);
  h.state.logsLoaded = true; h.state.logsLoadedAt = Date.now();
  h.state.logs = ['new background entry'];
  h.go('logs');
  assert.equal(vm.runInContext('logPaints', h.context), 1);
  h.flushScheduled();
  assert.equal(h.pending.length, 0, 'cache repaint does not require another native request');
});

test('full state changes invalidate detached pages but navigation retains them', () => {
  const h = setup();
  h.setCached('rules', new Fragment());
  vm.runInContext('layout = () => {}; render(true);', h.context);
  assert.equal(vm.runInContext('pageFragments.size', h.context), 1);
  vm.runInContext('render();', h.context);
  assert.equal(vm.runInContext('pageFragments.size', h.context), 0);
});

test('theme accent presets fall back safely and apply to the document root', () => {
  const h = setup();
  vm.runInContext('state.accent = normalizeAccent("legacy-purple"); applyTheme();', h.context);
  assert.equal(h.state.accent, 'purple');
  assert.equal(h.context.document.documentElement.dataset.accent, 'purple');
  vm.runInContext('setAccent("bogus");', h.context);
  assert.equal(h.state.accent, 'purple');
  vm.runInContext('setAccent("green");', h.context);
  assert.equal(h.state.accent, 'green');
  assert.equal(h.context.document.documentElement.dataset.accent, 'green');
  const html = vm.runInContext('managePage()', h.context);
  assert.match(html, /data-appearance-trigger="accent"[^>]*>[\s\S]*?主题色[\s\S]*?data-appearance-value="accent">绿色</);
  vm.runInContext('openAppearanceMenu("accent");', h.context);
  const menu = vm.runInContext('appearanceMenuMarkup()', h.context);
  assert.equal((menu.match(/data-appearance-option="accent"/g) || []).length, 4);
  assert.match(menu, /aria-selected="true"[^>]*data-appearance-option="accent" data-value="green"/);
});

test('the overview observation shortcut opens local lists even after viewing shared rules', () => {
  const h = setup();
  h.state.rulesView = 'shared';
  const shared = new Fragment();
  shared.appendChild({ name: 'shared' });
  h.setCached('lists', shared);
  vm.runInContext('let shownView; let focused = false; let scrolled = false; render = () => { shownView = state.rulesView; };', h.context);
  const find = h.context.document.querySelector;
  h.context.document.querySelector = selector => selector === '#domain-observation'
    ? { focus() { vm.runInContext('focused = true', h.context); }, scrollIntoView() { vm.runInContext('scrolled = true', h.context); } }
    : find(selector);

  vm.runInContext('openObservationFromHome()', h.context);

  assert.equal(h.state.page, 'lists');
  assert.equal(vm.runInContext('shownView', h.context), 'local');
  assert.equal(vm.runInContext('focused && scrolled', h.context), true);
  assert.equal(h.pending.length, 0, 'the shortcut does not start an observation');
});

test('cached logs skip redundant DOM rebuild when data and view state are unchanged', () => {
  const h = setup();
  h.state.page = 'home';
  h.state.logsLoaded = true;
  h.state.logsLoadedAt = Date.now();
  h.state.logs = ['1796500000000\tsuccess\t--update\t\tdone'];
  vm.runInContext('markLogsRendered();', h.context);
  const cached = new Fragment(); cached.appendChild({ name: 'logs' });
  h.setCached('logs', cached);
  vm.runInContext('let logPaints = 0; renderLogList = () => { logPaints++; };', h.context);
  h.go('logs');
  assert.equal(vm.runInContext('logPaints', h.context), 0, 'unchanged cached logs do not repaint');
});

test('restoring cached manage or rules pages syncs updated status into their controls', () => {
  const h = setup();
  h.state.page = 'home';
  const toggles = { takeover: { checked: true }, 'vpn-compat': { checked: true }, autostart: { checked: true }, 'auto-update': { checked: true } };
  const ruleCount = { textContent: '100' };
  const manage = new Fragment(); manage.appendChild({ name: 'manage' });
  const rules = new Fragment(); rules.appendChild({ name: 'rules' });
  h.setCached('manage', manage);
  h.setCached('rules', rules);
  vm.runInContext(`syncStatusView = () => {
    if (state.page === 'manage') toggles.takeover.checked = state.status?.dns_takeover === 'on';
    if (state.page === 'rules') ruleCount.textContent = String(state.status?.blocked || '0');
  };`, h.context);
  h.context.toggles = toggles;
  h.context.ruleCount = ruleCount;

  h.state.status = { dns_takeover: 'off', blocked: '25000' };
  h.go('manage');
  assert.equal(toggles.takeover.checked, false, 'cached manage reflects updated takeover state');
  h.go('rules');
  assert.equal(ruleCount.textContent, '25000', 'cached rules reflects updated rule count');
});

test('entering rules with unreadable filter status refreshes status immediately alongside list-sources', () => {
  const h = setup();
  h.state.page = 'home';
  h.state.status = { dns_core_running: '0', dns_health: 'stopped', dns_filter_json: {} };
  h.host.appendChild({ name: 'home' });
  const rules = new Fragment(); rules.appendChild({ name: 'rules' });
  h.setCached('rules', rules);
  h.go('rules');
  h.flushScheduled();
  assert.ok(h.pending.some(x => x.command.includes('list-sources')));
  assert.ok(h.pending.some(x => x.command.includes('--status')));
});

test('boot-time stopped status schedules bounded fast recovery and stops once core is readable', async () => {
  const h = setup();
  const first = vm.runInContext('refreshStatus(true)', h.context);
  h.pending.shift().resolve({ errno: 0, stdout: 'state=paused blocked=0 mode=balanced\nautostart=on\ndns_core_running=0\ndns_health=stopped\ndns_filter_json={}\n' });
  await first;
  assert.equal(h.timers.length, 1, 'schedules one fast recovery retry while core is starting');
  assert.equal(vm.runInContext('loadedRuleCount(state.status)', h.context), '—');

  h.timers.shift()();
  assert.equal(h.pending.length, 1);
  h.pending.shift().resolve({ errno: 0, stdout: 'state=bypassed blocked=12968 mode=balanced\nautostart=on\ndns_core_running=1\ndns_health=takeover_off\ndns_filter_json={"filters":[],"whitelist_filters":null}\n' });
  await new Promise(setImmediate);
  assert.equal(h.timers.length, 0, 'stops fast recovery once core and API are readable');
  assert.equal(vm.runInContext('loadedRuleCount(state.status)', h.context), '12,968');
});
