import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8').replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);/, '\n');
const initial = () => ({ config: { upstream_dns: ['223.5.5.5','119.29.29.29'], bootstrap_dns: [], fallback_dns: ['114.114.114.114'], upstream_mode: 'parallel' }, revision: 'a'.repeat(64), editable: true, backup_available: true });
function harness() {
  const pending = [], handlers = {}, panel = { innerHTML: '', scrollIntoView() { this.scrolled = true; } };
  const context = vm.createContext({ TextEncoder, btoa: s => Buffer.from(s, 'binary').toString('base64'),
    document: { documentElement: {}, body: {}, addEventListener(n, fn) { handlers[n] = fn; }, querySelector(s) { return s === '#dns-settings-panel' ? panel : null; }, querySelectorAll() { return []; } },
    localStorage: {getItem(){return null;},setItem(){},removeItem(){}}, window: {},
    exec: command => new Promise(resolve => pending.push({ command, resolve })), setTimeout, clearTimeout, setInterval(){return 1;}, requestAnimationFrame(){}, cancelAnimationFrame(){} });
  vm.runInContext(source, context);
  const api = vm.runInContext('({state,loadDNS,fillDNSPreset,testDNS,saveDNS,clearDNSCache,dnsSettingsMarkup,dnsEditPayload,managePage})', context);
  const click = action => handlers.click({ target: { closest(selector) {
    return selector === '[data-action], [data-filter]' ? { dataset: { action } } : null;
  } } });
  return {context,pending,handlers,panel,click,...api};
}
async function load(h, info = initial()) {
  h.state.dnsOpen = true;
  const read = h.loadDNS(); h.pending.shift().resolve({errno:0,stdout:JSON.stringify(info)}); await read;
}
test('the settings entry reads current DNS only when opened and can be collapsed', async () => {
  const h = harness(), settings = h.managePage();
  assert.match(settings, /data-action="dns-settings"[^>]*>[\s\S]*?DNS 上游设置/);
  assert.doesNotMatch(settings, /127\.0\.0\.1:3000/);
  assert.equal(h.pending.length, 0);
  const open = h.click('dns-settings');
  const read = h.pending.shift();
  assert.match(read.command, / dns-info$/);
  read.resolve({errno:0,stdout:JSON.stringify(initial())});
  await open;
  assert.deepEqual(JSON.parse(JSON.stringify(h.state.dnsDraft)), initial().config);
  assert.match(h.panel.innerHTML, /DNS 上游设置/); assert.match(h.panel.innerHTML, /当前查询模式及备用 DNS/); assert.match(h.panel.innerHTML, /\[\/域名\/\]地址/);
  assert.equal(h.panel.scrolled, true);
  h.state.dnsDraft.upstream_dns = ['private.example']; assert.deepEqual(Array.from(h.state.dnsInfo.config.upstream_dns), initial().config.upstream_dns);
  await h.click('dns-close');
  assert.equal(h.panel.innerHTML, '');
  assert.equal(h.pending.length, 0);
});
test('closing a pending DNS read invalidates it and a reopen starts fresh', async () => {
  const h = harness();
  vm.runInContext('render = () => {};', h.context);
  h.state.dnsOpen = true;
  const first = h.loadDNS();
  const firstRequest = h.pending.shift();
  await h.click('dns-settings');
  assert.equal(h.state.dnsOpen, false);
  assert.equal(h.state.dnsBusy, false);
  firstRequest.resolve({ errno: 0, stdout: JSON.stringify(initial()) });
  await first;
  assert.equal(h.state.dnsInfo, null, 'late old DNS read is ignored');

  h.state.dnsOpen = true;
  const second = h.loadDNS();
  const secondRequest = h.pending.shift();
  const next = initial();
  next.config.upstream_mode = 'parallel';
  secondRequest.resolve({ errno: 0, stdout: JSON.stringify(next) });
  await second;
  assert.equal(h.state.dnsInfo.config.upstream_mode, 'parallel');
});

test('presets only edit the draft and keep current fallback and mode', async () => {
  const h = harness(); await load(h); h.fillDNSPreset('doh');
  assert.deepEqual(Array.from(h.state.dnsDraft.upstream_dns), ['https://dns.alidns.com/dns-query','https://doh.pub/dns-query']);
  assert.deepEqual(Array.from(h.state.dnsDraft.fallback_dns), ['114.114.114.114']); assert.equal(h.state.dnsDraft.upstream_mode, 'parallel');
  assert.deepEqual(Array.from(h.state.dnsInfo.config.upstream_dns), initial().config.upstream_dns); assert.equal(h.pending.length, 0);
});
test('testing sends only draft/revision and never starts a configuration write', async () => {
  const h = harness(); await load(h); h.fillDNSPreset('plain');
  const check = h.testDNS(); await h.testDNS(); assert.equal(h.pending.length, 1);
  assert.equal(h.state.dnsLoading, true);
  assert.equal(h.state.dnsBusy, false);
  const call = h.pending.shift(); assert.match(call.command, / dns-test /);
  const encoded = call.command.match(/'([^']+)'$/)[1], payload = JSON.parse(Buffer.from(encoded, 'base64').toString());
  assert.equal(payload.revision, initial().revision); assert.deepEqual(payload.config, JSON.parse(JSON.stringify(h.state.dnsDraft)));
  call.resolve({errno:0,stdout:JSON.stringify([{server:'223.5.5.5',ok:true}])}); await check;
  assert.match(h.state.dnsMessage, /尚未更改/); assert.equal(h.state.dnsLoading, false); assert.equal(h.state.dnsBusy, false); assert.equal(h.pending.length, 0);
});
test('failed or malformed tests do not show a passing result or retain previous results', async () => {
  const h = harness(); await load(h);
  for (const result of [{errno:1,stderr:'<offline>'},{errno:0,stdout:'[]'},{errno:0,stdout:'{"ok":true}'},{errno:0,stdout:'[{"server":"x","ok":"true"}]'}]) {
    h.state.dnsResults = [{server:'old',ok:true}]; const check = h.testDNS(); h.pending.shift().resolve(result); await check;
    assert.equal(h.state.dnsResults.length, 0); assert.ok(h.state.dnsError); assert.equal(h.state.dnsBusy, false);
    assert.doesNotMatch(h.panel.innerHTML, /<offline>/);
  }
});
test('saving requires confirmation then uses the background DNS job with an exact revision', async () => {
  const h = harness(); await load(h);
  vm.runInContext('confirm = (title,body,label,run) => { state.confirmRun = run; }; startJob = async (action,payload) => { state.started = {action,payload}; };',h.context);
  await h.saveDNS(); assert.equal(h.state.started, undefined); assert.equal(h.pending.length, 0);
  await h.state.confirmRun(); assert.equal(h.state.started.action, '--dns-save');
  const payload = JSON.parse(Buffer.from(h.state.started.payload,'base64').toString()); assert.equal(payload.revision, initial().revision);
});
test('restore uses only the loaded revision even when the unsaved draft is empty', async () => {
  const h = harness(); await load(h); h.state.dnsDraft.upstream_dns = [];
  vm.runInContext('confirm = (title,body,label,run) => { state.confirmRun = run; }; startJob = async (action,payload) => { state.started = {action,payload}; };',h.context);
  await h.saveDNS(true); await h.state.confirmRun(); assert.equal(h.state.started.action, '--dns-restore');
  assert.deepEqual(JSON.parse(Buffer.from(h.state.started.payload,'base64').toString()),{revision:initial().revision});
});
test('a failed refresh keeps the draft but discards stale write authority', async () => {
  const h = harness(); await load(h); h.state.dnsDraft.upstream_dns = ['1.1.1.1'];
  const refresh = h.loadDNS(); h.pending.shift().resolve({errno:1,stderr:'connection failed'}); await refresh;
  assert.equal(h.state.dnsInfo, null); assert.deepEqual(Array.from(h.state.dnsDraft.upstream_dns),['1.1.1.1']);
  assert.throws(()=>h.dnsEditPayload(), /请先读取/); assert.match(h.panel.innerHTML, /fieldset disabled/);
});
test('advanced configs are read-only and all dynamic fields are escaped', async () => {
  const h = harness(), info = initial(); info.editable = false; info.config.upstream_dns = ['</textarea><script>bad</script>'];
  await load(h,info); h.fillDNSPreset('doh');
  assert.deepEqual(Array.from(h.state.dnsDraft.upstream_dns),info.config.upstream_dns); assert.match(h.panel.innerHTML,/当前使用高级 DNS 配置/);
  assert.doesNotMatch(h.panel.innerHTML,/<script>/); assert.throws(()=>h.dnsEditPayload());
});
test('editing an address clears the obsolete test result without rewriting the form', async () => {
  const h = harness(); await load(h); h.state.dnsResults = [{server:'old',ok:true}]; const html=h.panel.innerHTML;
  h.handlers.input({target:{dataset:{dnsField:'upstream_dns'},value:'1.1.1.1\n8.8.8.8',matches:s=>s==='[data-dns-field]'}});
  assert.deepEqual(Array.from(h.state.dnsDraft.upstream_dns),['1.1.1.1','8.8.8.8']); assert.equal(h.state.dnsResults.length,0); assert.equal(h.panel.innerHTML,html);
});
test('DNS panel shows the upstream cache size and a clear-cache action', async () => {
  const h = harness(); await load(h);
  h.state.status = { dns_cache_entries: '12' };
  const markup = h.dnsSettingsMarkup();
  assert.match(markup, /DNS 缓存条目/);
  assert.match(markup, /当前上游响应缓存 12 条/);
  assert.match(markup, /data-action="dns-cache-clear"/);
  h.state.status = {};
  assert.match(h.dnsSettingsMarkup(), /当前上游响应缓存 — 条/);
});
test('clearing the DNS cache runs the shell action, refreshes status and toasts', async () => {
  const h = harness(); await load(h);
  h.state.status = { dns_cache_entries: '5' };
  const toast = { textContent: '', hidden: true };
  h.context.document.querySelector = selector => selector === '#toast' ? toast : selector === '#dns-settings-panel' ? h.panel : null;
  const clearing = h.clearDNSCache();
  const clear = h.pending.shift();
  assert.match(clear.command, /--clear-cache$/);
  clear.resolve({ errno: 0, stdout: '[+] DNS 缓存已清理。' });
  await new Promise(setImmediate);
  const status = h.pending.shift();
  assert.match(status.command, /--status$/);
  status.resolve({ errno: 0, stdout: 'state=active\ndns_filter_json={}\ndns_core_running=1\ndns_health=active\ndns_cache_entries=0\n' });
  await clearing;
  assert.equal(h.state.dnsBusy, false);
  assert.match(h.state.dnsMessage, /DNS 缓存已清理/);
  assert.match(toast.textContent, /DNS 缓存已清理/);
});
test('closing the DNS panel during cache cleanup keeps the operation lock', async () => {
  const h = harness(); await load(h);
  vm.runInContext('render = () => {};', h.context);
  const toast = { textContent: '', hidden: true };
  h.context.document.querySelector = selector => selector === '#toast' ? toast : selector === '#dns-settings-panel' ? h.panel : null;
  const clearing = h.clearDNSCache();
  const clear = h.pending.shift();
  assert.match(clear.command, /--clear-cache$/);
  assert.equal(h.state.dnsBusy, true);

  await h.click('dns-settings');
  assert.equal(h.state.dnsOpen, false);
  assert.equal(h.state.dnsLoading, false);
  assert.equal(h.state.dnsBusy, true, 'cache cleanup lock survives closing the panel');

  await h.click('dns-settings');
  assert.equal(h.state.dnsOpen, true);
  assert.match(h.panel.innerHTML, /DNS 上游设置/);
  assert.match(h.panel.innerHTML, /data-action="dns-cache-clear" disabled/);
  assert.equal(h.pending.length, 0, 'a reopen must not start a read while cache cleanup is running');
  h.clearDNSCache();
  assert.equal(h.pending.length, 0, 'a second cache cleanup must not start');

  clear.resolve({ errno: 0, stdout: '[+] DNS 缓存已清理。' });
  await new Promise(setImmediate);
  const status = h.pending.shift();
  assert.match(status.command, /--status$/);
  status.resolve({ errno: 0, stdout: 'state=active\ndns_filter_json={}\ndns_core_running=1\ndns_health=active\ndns_cache_entries=0\n' });
  await clearing;
  assert.equal(h.state.dnsBusy, false);
  assert.doesNotMatch(h.panel.innerHTML, /data-action="dns-cache-clear" disabled/);
});
test('closing during a DNS test invalidates the old result and a reopen loads fresh state', async () => {
  const h = harness(); await load(h);
  vm.runInContext('render = () => {};', h.context);
  const testing = h.testDNS();
  const testRequest = h.pending.shift();
  assert.match(testRequest.command, / dns-test /);
  assert.equal(h.state.dnsLoading, true);

  await h.click('dns-settings');
  assert.equal(h.state.dnsOpen, false);
  assert.equal(h.state.dnsLoading, false);

  const reopening = h.click('dns-settings');
  const fresh = h.pending.shift();
  assert.match(fresh.command, / dns-info$/);
  testRequest.resolve({ errno: 0, stdout: JSON.stringify([{ server: 'old.example', ok: true }]) });
  await testing;
  assert.equal(h.state.dnsResults.length, 0, 'late old test result is ignored');

  fresh.resolve({ errno: 0, stdout: JSON.stringify(initial()) });
  await reopening;
  assert.equal(h.state.dnsInfo.config.upstream_mode, 'parallel');
  assert.equal(h.state.dnsLoading, false);
});
