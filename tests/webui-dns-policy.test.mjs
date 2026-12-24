import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8').replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);/, '\n');
const policy = (overrides = {}) => [
  'available=1',
  'block_mode=ip',
  'optimistic_cache=on',
  'block_doh_canary=off',
  'block_dot_853=off',
  'aaaa_policy=off',
  'block_doh=off',
  ...Object.entries(overrides).map(([key, value]) => `${key}=${value}`),
].join('\n');
function harness() {
  const pending = [], handlers = {};
  const panel = { innerHTML: '', scrollIntoView() { this.scrolled = true; } };
  const toast = { textContent: '', hidden: true };
  const policyTrigger = { attrs: {}, setAttribute(name, value) { this.attrs[name] = value; } };
  const context = vm.createContext({
    TextEncoder, btoa: s => Buffer.from(s, 'binary').toString('base64'),
    document: {
      documentElement: {}, body: {},
      addEventListener(n, fn) { handlers[n] = fn; },
      querySelector(s) { return s === '#dns-policy-panel' ? panel : s === '#toast' ? toast : s === '[data-action="dns-policy-open"]' ? policyTrigger : null; },
      querySelectorAll(s) { return s === '[data-action="dns-policy-open"]' ? [policyTrigger] : []; },
    },
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    window: {},
    exec: command => new Promise(resolve => pending.push({ command, resolve })),
    setTimeout, clearTimeout, setInterval() { return 1; }, requestAnimationFrame() {}, cancelAnimationFrame() {},
  });
  vm.runInContext(source, context);
  const api = vm.runInContext('({state,loadDNSPolicy,renderDNSPolicy,dnsPolicyMarkup,dnsPolicyPayload,parseDNSPolicy,submitDNSPolicy,managePage})', context);
  const change = input => handlers.change({ target: input });
  const click = action => handlers.click({ target: { closest(selector) {
    return selector === '[data-action], [data-filter]' ? { dataset: { action } } : null;
  } } });
  return { context, pending, handlers, panel, toast, policyTrigger, change, click, ...api };
}
async function load(h, info = policy()) {
  h.state.dnsPolicyOpen = true;
  const read = h.loadDNSPolicy();
  h.pending.shift().resolve({ errno: 0, stdout: info });
  await read;
}
const toggleInput = (name, checked) => ({
  matches: selector => selector === '[data-toggle]',
  dataset: { toggle: name }, checked, disabled: false, closest: () => null,
});

test('Settings expose all six DNS policy controls directly in App order without nested collapse', () => {
  const h = harness();
  h.state.dnsPolicyOpen = true;
  const settings = h.managePage();
  assert.match(settings, /拦截与缓存策略/);
  assert.match(settings, /data-action="dns-policy-open"/);
  assert.match(settings, /拦截返回模式/);
  assert.match(settings, /data-policy-field="block_mode"/);
  assert.match(settings, /0\.0\.0\.0/);
  assert.match(settings, /NXDOMAIN/);
  assert.match(settings, /REFUSED/);
  assert.match(settings, /data-ipv6-mode/);
  assert.match(settings, /IPv6 DNS 双栈接管/);
  assert.match(settings, /data-toggle="policy-optimistic" checked/);
  assert.match(settings, /乐观缓存/);
  assert.doesNotMatch(settings, /<details class="more-help dns-policy-bypass"/);
  assert.match(settings, /data-toggle="policy-canary"/);
  assert.match(settings, /拦截 DoH Canary \/ DDR/);
  assert.match(settings, /data-toggle="policy-block-dot"/);
  assert.match(settings, /阻断 DoT 853 端口/);
  assert.match(settings, /data-toggle="httpdns"/);
  assert.match(settings, /HTTPDNS 快速降级/);
  assert.match(settings, /<div id="dns-policy-panel"><section class="panel settings-subpage dns-policy-page">/);
});

test('the DNS policy subpage uses the shared panel shell and close action', () => {
  const h = harness();
  const html = h.dnsPolicyMarkup();
  assert.match(html, /^<section class="panel settings-subpage dns-policy-page">/);
  assert.match(html, /<div class="panel-head"><div><h2 class="section-title">拦截与缓存策略<\/h2>/);
  assert.match(html, /data-action="dns-policy-close">收起<\/button>/);
  assert.doesNotMatch(html, /^<div class="settings-editor/);
});

test('settings entries collapse on a second click and the AI subpage has a close action', async () => {
  const h = harness();
  vm.runInContext('render = () => {};', h.context);
  for (const [action, key] of [
    ['dns-settings', 'dnsOpen'],
    ['trusted-wifi-open', 'trustedWifiOpen'],
    ['dns-policy-open', 'dnsPolicyOpen'],
    ['backup-open', 'backupOpen'],
  ]) {
    h.state[key] = true;
    await h.click(action);
    assert.equal(h.state[key], false, `${action} should collapse when already open`);
  }
  h.state.page = 'manage';
  h.state.aiSettingsOpen = true;
  await h.click('ai-settings');
  assert.equal(h.state.aiSettingsOpen, false, 'AI settings entry should collapse when already open');
  h.state.aiSettingsOpen = true;
  await h.click('ai-settings-close');
  assert.equal(h.state.aiSettingsOpen, false, 'AI close action should collapse the subpage');
});

test('closed settings entries reopen and load their panels', async () => {
  const h = harness();
  vm.runInContext('render = () => {}; loadDNS = async () => { state.dnsLoaded = true; }; loadTrustedWifi = async () => { state.wifiLoaded = true; }; loadDNSPolicy = async () => { state.policyLoaded = true; };', h.context);
  await h.click('dns-settings');
  assert.equal(h.state.dnsOpen, true);
  assert.equal(h.state.dnsLoaded, true);
  await h.click('trusted-wifi-open');
  assert.equal(h.state.trustedWifiOpen, true);
  assert.equal(h.state.wifiLoaded, true);
  await h.click('dns-policy-open');
  assert.equal(h.state.dnsPolicyOpen, true);
  assert.equal(h.state.policyLoaded, true);
  await h.click('backup-open');
  assert.equal(h.state.backupOpen, true);
});

test('opening one DNS panel closes its siblings', async () => {
  const h = harness();
  vm.runInContext('render = () => {}; loadDNS = async () => {}; loadDNSPolicy = async () => {}; loadAppFilter = async () => {}; loadApplications = async () => {};', h.context);
  h.state.appFilterOpen = true;
  h.state.dnsOpen = true;
  await h.click('dns-policy-open');
  assert.equal(h.state.dnsPolicyOpen, true);
  assert.equal(h.state.appFilterOpen, false);
  assert.equal(h.state.dnsOpen, false);

  h.state.dnsPolicyOpen = true;
  h.state.appFilterOpen = true;
  await h.click('dns-settings');
  assert.equal(h.state.dnsOpen, true);
  assert.equal(h.state.appFilterOpen, false);
  assert.equal(h.state.dnsPolicyOpen, false);

  h.state.dnsOpen = true;
  h.state.dnsPolicyOpen = true;
  await h.click('app-filter-open');
  assert.equal(h.state.appFilterOpen, true);
  assert.equal(h.state.dnsOpen, false);
  assert.equal(h.state.dnsPolicyOpen, false);
});

test('maintenance panels are mutually exclusive', async () => {
  const h = harness();
  vm.runInContext('render = () => {}; openAI = async () => { state.aiSettingsOpen = true; };', h.context);
  h.state.page = 'manage';
  h.state.aiSettingsOpen = true;
  await h.click('backup-open');
  assert.equal(h.state.backupOpen, true);
  assert.equal(h.state.aiSettingsOpen, false);

  h.state.backupOpen = true;
  h.state.aiSettingsOpen = false;
  await h.click('ai-settings');
  assert.equal(h.state.aiSettingsOpen, true);
  assert.equal(h.state.backupOpen, false);
});

test('renderDNSPolicy keeps the trigger aria-expanded in sync and clears a closed panel', () => {
  const h = harness();
  h.state.dnsPolicyOpen = true;
  h.renderDNSPolicy();
  assert.equal(h.policyTrigger.attrs['aria-expanded'], 'true');
  h.state.dnsPolicyOpen = false;
  h.panel.innerHTML = 'stale';
  h.renderDNSPolicy();
  assert.equal(h.policyTrigger.attrs['aria-expanded'], 'false');
  assert.equal(h.panel.innerHTML, '');
});

test('closing a pending policy read invalidates it and a reopen starts fresh', async () => {
  const h = harness();
  vm.runInContext('render = () => {};', h.context);
  h.state.dnsPolicyOpen = true;
  const first = h.loadDNSPolicy();
  const firstRequest = h.pending.shift();
  await h.click('dns-policy-close');
  assert.equal(h.state.dnsPolicyOpen, false);
  assert.equal(h.state.dnsPolicyBusy, false);
  assert.equal(h.policyTrigger.attrs['aria-expanded'], 'false');
  firstRequest.resolve({ errno: 0, stdout: policy({ block_mode: 'refused' }) });
  await first;
  assert.equal(h.state.dnsPolicyInfo, null, 'late old policy read is ignored');
  assert.equal(h.panel.innerHTML, '');

  h.state.dnsPolicyOpen = true;
  const second = h.loadDNSPolicy();
  const secondRequest = h.pending.shift();
  secondRequest.resolve({ errno: 0, stdout: policy({ block_mode: 'ip' }) });
  await second;
  assert.equal(h.state.dnsPolicyInfo.block_mode, 'ip');
  assert.equal(h.policyTrigger.attrs['aria-expanded'], 'true');
  assert.match(h.panel.innerHTML, /<option value="ip" selected>/);
});

test('switching to DNS settings while a policy read is pending invalidates and clears it', async () => {
  const h = harness();
  vm.runInContext('render = () => {}; loadDNS = async () => {};', h.context);
  h.state.dnsPolicyOpen = true;
  const read = h.loadDNSPolicy();
  const request = h.pending.shift();
  await h.click('dns-settings');
  assert.equal(h.state.dnsOpen, true);
  assert.equal(h.state.dnsPolicyOpen, false);
  assert.equal(h.state.dnsPolicyBusy, false);
  request.resolve({ errno: 0, stdout: policy({ block_mode: 'refused' }) });
  await read;
  assert.equal(h.state.dnsPolicyInfo, null);
  assert.equal(h.panel.innerHTML, '');
});

test('policy info is read from the DNS helper and rendered with its current values', async () => {
  const h = harness();
  h.state.dnsPolicyOpen = true;
  assert.match(h.dnsPolicyMarkup(), /拦截与缓存策略/);
  const read = h.loadDNSPolicy();
  const request = h.pending.shift();
  assert.match(request.command, / --dns-policy-info$/);
  request.resolve({ errno: 0, stdout: policy({ block_mode: 'refused', optimistic_cache: 'off', block_doh_canary: 'on', block_dot_853: 'on', block_doh: 'on' }) });
  await read;
  assert.equal(h.state.dnsPolicyInfo.available, true);
  assert.equal(h.state.dnsPolicyInfo.block_doh_supported, true);
  assert.equal(h.state.dnsPolicyDraft.block_mode, 'refused');
  assert.equal(h.state.dnsPolicyDraft.block_doh, 'on');
  assert.match(h.panel.innerHTML, /<option value="refused" selected>/);
  assert.doesNotMatch(h.panel.innerHTML, /data-toggle="policy-optimistic" checked/);
  assert.match(h.panel.innerHTML, /data-toggle="policy-canary" checked/);
  assert.match(h.panel.innerHTML, /data-toggle="policy-block-dot" checked/);
  assert.match(h.panel.innerHTML, /data-toggle="policy-block-doh" checked/);
  assert.match(h.panel.innerHTML, /阻断公共 DoH（443）/);
});

test('malformed policy output never enables the controls', async () => {
  const h = harness();
  h.state.dnsPolicyOpen = true;
  for (const output of ['', 'block_mode=ip', policy().replace('optimistic_cache=on', 'optimistic_cache=maybe'), policy().replace('available=1', 'available=2')]) {
    const read = h.loadDNSPolicy();
    h.pending.shift().resolve({ errno: 0, stdout: output });
    await read;
    assert.equal(h.state.dnsPolicyLoaded, false);
    assert.match(h.state.dnsPolicyError, /格式无效/);
    assert.match(h.panel.innerHTML, /fieldset class="dns-policy-fields" disabled/);
  }
});

test('an unavailable configuration is explained and cannot be submitted', async () => {
  const h = harness();
  await load(h, policy({ available: '0' }));
  assert.equal(h.state.dnsPolicyInfo.available, false);
  assert.match(h.panel.innerHTML, /无法读取 abp-dns\.json/);
  assert.match(h.panel.innerHTML, /fieldset class="dns-policy-fields" disabled/);
  assert.throws(() => h.dnsPolicyPayload(), /请先读取/);
});

test('policy payload carries the six supported values', async () => {
  const h = harness();
  assert.throws(() => h.dnsPolicyPayload(), /请先读取/);
  await load(h);
  assert.equal(h.dnsPolicyPayload(), 'ip:on:off:off:off:off');
  h.state.dnsPolicyDraft.block_mode = 'nxdomain';
  h.state.dnsPolicyDraft.optimistic_cache = 'off';
  h.state.dnsPolicyDraft.block_doh_canary = 'on';
  h.state.dnsPolicyDraft.block_dot_853 = 'on';
  h.state.dnsPolicyDraft.aaaa_policy = 'nodata_all';
  h.state.dnsPolicyDraft.block_doh = 'on';
  assert.equal(h.dnsPolicyPayload(), 'nxdomain:off:on:on:nodata_all:on');
});

test('DoT, DoH, AAAA and block-DoH toggles submit one DNS policy job built from the draft', async () => {
  const h = harness();
  await load(h);
  vm.runInContext('startJob = async (action, argument) => { state.started = { action, argument }; };', h.context);
  await h.change(toggleInput('policy-block-dot', true));
  assert.deepEqual({ ...h.state.started }, { action: '--dns-policy', argument: 'ip:on:off:on:off:off' });
  h.state.started = undefined;
  await h.change(toggleInput('policy-canary', true));
  assert.deepEqual({ ...h.state.started }, { action: '--dns-policy', argument: 'ip:on:on:on:off:off' });
  h.state.started = undefined;
  await h.change({ matches: selector => selector === '[data-policy-field]', dataset: { policyField: 'aaaa_policy' }, value: 'ipv4_preferred' });
  assert.deepEqual({ ...h.state.started }, { action: '--dns-policy', argument: 'ip:on:on:on:ipv4_preferred:off' });
  h.state.started = undefined;
  await h.change({ matches: selector => selector === '[data-policy-field]', dataset: { policyField: 'aaaa_policy' }, value: 'nodata_all' });
  assert.deepEqual({ ...h.state.started }, { action: '--dns-policy', argument: 'ip:on:on:on:nodata_all:off' });
  h.state.started = undefined;
  await h.change(toggleInput('policy-block-doh', true));
  assert.deepEqual({ ...h.state.started }, { action: '--dns-policy', argument: 'ip:on:on:on:nodata_all:on' });
  assert.match(h.toast.textContent, /已提交/);
});

test('the block mode select submits the same validated policy job', async () => {
  const h = harness();
  await load(h);
  vm.runInContext('startJob = async (action, argument) => { state.started = { action, argument }; };', h.context);
  await h.change({ matches: selector => selector === '[data-policy-field]', dataset: { policyField: 'block_mode' }, value: 'refused' });
  assert.deepEqual({ ...h.state.started }, { action: '--dns-policy', argument: 'refused:on:off:off:off:off' });
  await h.change({ matches: selector => selector === '[data-policy-field]', dataset: { policyField: 'block_mode' }, value: 'bogus' });
  assert.equal(h.state.dnsPolicyDraft.block_mode, 'refused');
});

test('a failed submission restores the previous toggle state', async () => {
  const h = harness();
  await load(h);
  vm.runInContext('startJob = async () => { throw new Error("已有后台任务正在运行"); };', h.context);
  const input = toggleInput('policy-optimistic', false);
  await h.change(input);
  assert.equal(h.state.dnsPolicyDraft.optimistic_cache, 'on');
  assert.equal(input.checked, true);
  assert.match(h.toast.textContent, /已有后台任务/);
});

test('older 4-field modules keep 4-part payloads without exposing aaaa or block_doh toggles', async () => {
  const h = harness();
  const pendingLoad = h.loadDNSPolicy();
  h.pending[0].resolve({
    errno: 0,
    stdout: 'available=1\nblock_mode=ip\noptimistic_cache=on\nblock_doh_canary=off\nblock_dot_853=off\n',
  });
  await pendingLoad;
  assert.equal(h.state.dnsPolicyInfo.aaaa_policy_supported, false);
  assert.equal(h.state.dnsPolicyInfo.block_doh_supported, false);
  h.state.dnsPolicyDraft.block_doh = 'on';
  assert.equal(h.dnsPolicyPayload(), 'ip:on:off:off');
  assert.doesNotMatch(h.dnsPolicyMarkup(), /data-policy-field="aaaa_policy"/);
  assert.doesNotMatch(h.dnsPolicyMarkup(), /data-toggle="policy-block-doh"/);
});

test('older 5-field modules keep 5-part payloads without exposing block_doh toggle', async () => {
  const h = harness();
  const pendingLoad = h.loadDNSPolicy();
  h.pending[0].resolve({
    errno: 0,
    stdout: 'available=1\nblock_mode=ip\noptimistic_cache=on\nblock_doh_canary=off\nblock_dot_853=off\naaaa_policy=nodata_all\n',
  });
  await pendingLoad;
  assert.equal(h.state.dnsPolicyInfo.aaaa_policy_supported, true);
  assert.equal(h.state.dnsPolicyInfo.block_doh_supported, false);
  h.state.dnsPolicyDraft.block_doh = 'on';
  assert.equal(h.dnsPolicyPayload(), 'ip:on:off:off:nodata_all');
  assert.match(h.dnsPolicyMarkup(), /data-policy-field="aaaa_policy"/);
  assert.doesNotMatch(h.dnsPolicyMarkup(), /data-toggle="policy-block-doh"/);
});

test('failed aaaa_policy select submission restores previous state and rejects invalid values', async () => {
  const h = harness();
  await load(h);
  vm.runInContext('startJob = async () => { throw new Error("保存失败"); };', h.context);
  await h.change({ matches: selector => selector === '[data-policy-field]', dataset: { policyField: 'aaaa_policy' }, value: 'ipv4_preferred' });
  assert.equal(h.state.dnsPolicyDraft.aaaa_policy, 'off');
  await h.change({ matches: selector => selector === '[data-policy-field]', dataset: { policyField: 'aaaa_policy' }, value: 'bogus' });
  assert.equal(h.state.dnsPolicyDraft.aaaa_policy, 'off');
});

test('failed policy-block-doh submission restores previous state', async () => {
  const h = harness();
  await load(h);
  vm.runInContext('startJob = async () => { throw new Error("保存失败"); };', h.context);
  const input = toggleInput('policy-block-doh', true);
  await h.change(input);
  assert.equal(h.state.dnsPolicyDraft.block_doh, 'off');
  assert.equal(input.checked, false);
});
