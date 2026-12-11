import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8').replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);/, '\n');

function harness() {
  const handlers = {}, pending = [];
  const toastNode = { textContent: '', hidden: true };
  const modal = { innerHTML: '', open: false, callback: null, showModal() { this.open = true; }, close() { this.open = false; }, replaceChildren() { this.innerHTML = ''; } };
  const context = vm.createContext({
    TextEncoder, URL, btoa: s => Buffer.from(s).toString('base64'),
    document: { documentElement: {}, body: {}, addEventListener(n, fn) { handlers[n] = fn; },
      querySelector(s) { return s === '#modal' ? modal : s === '#toast' ? toastNode : null; },
      querySelectorAll() { return []; } },
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} }, window: {},
    exec: command => new Promise(resolve => pending.push({ command, resolve })),
    setTimeout, clearTimeout, setInterval() { return 1; }, requestAnimationFrame() {}, cancelAnimationFrame() {},
  });
  vm.runInContext(source, context);
  const api = vm.runInContext('({state, privateDnsBanner, homePage, applicationResults, resolveApplication})', context);
  function click(action) {
    return handlers.click({ target: { closest(selector) { return selector === '[data-action], [data-filter]' ? { dataset: { action } } : null; } } });
  }
  return { ...api, handlers, pending, modal, toastNode, click };
}

test('the Private DNS banner appears only for a real non-off mode', () => {
  const h = harness();
  assert.equal(h.privateDnsBanner({ private_dns_mode: 'off' }), '');
  assert.equal(h.privateDnsBanner({ private_dns_mode: 'unknown' }), '');
  assert.equal(h.privateDnsBanner({}), '');
  const auto = h.privateDnsBanner({ private_dns_mode: 'opportunistic' });
  assert.match(auto, /data-action="disable-private-dns"/);
  assert.match(auto, /一键关闭系统私人 DNS/);
  assert.match(auto, /自动模式/);
  assert.match(h.privateDnsBanner({ private_dns_mode: 'hostname' }), /指定了加密解析服务器/);
});

test('the overview renders the banner from the reported status', () => {
  const h = harness();
  h.state.status = { state: 'active', dns_core_running: '1', dns_listener: '1', dns_redirect: '1', dns_takeover: 'on', filtering_enabled: 'true', private_dns_mode: 'opportunistic' };
  assert.match(h.homePage(), /data-action="disable-private-dns"/);
  h.state.status.private_dns_mode = 'off';
  assert.doesNotMatch(h.homePage(), /data-action="disable-private-dns"/);
  h.state.status.private_dns_mode = 'unknown';
  assert.doesNotMatch(h.homePage(), /data-action="disable-private-dns"/);
});

test('the one-click button turns the system setting off and refreshes the status', async () => {
  const h = harness();
  h.state.page = 'manage';
  h.state.status = { private_dns_mode: 'opportunistic' };
  await h.click('disable-private-dns');
  const disable = h.pending.shift();
  assert.match(disable.command, /--disable-private-dns$/);
  disable.resolve({ errno: 0, stdout: '[+] 已关闭系统私人 DNS。' });
  await new Promise(resolve => setImmediate(resolve));
  const status = h.pending.shift();
  assert.match(status.command, /--status$/);
  status.resolve({ errno: 0, stdout: 'state=active blocked=0 mode=balanced\nprivate_dns_mode=off\n' });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(h.state.status.private_dns_mode, 'off');
  assert.match(h.toastNode.textContent, /已关闭系统私人 DNS/);
});

test('a rejected Private DNS change is reported instead of claimed as done', async () => {
  const h = harness();
  h.state.page = 'manage';
  await h.click('disable-private-dns');
  h.pending.shift().resolve({ errno: 1, stderr: '[!] 关闭系统私人 DNS 失败，请检查 Root 权限。' });
  await new Promise(resolve => setImmediate(resolve));
  assert.match(h.toastNode.textContent, /关闭系统私人 DNS 失败/);
  assert.equal(h.pending.length, 0, 'no status refresh is needed after a failure');
});

test('the cache-clear button only appears for a selected observation app', () => {
  const h = harness();
  h.state.apps = [{ label: '示例应用', packageName: 'com.example.app' }];
  h.state.appsLoaded = true;
  h.state.appQuery = '示例';
  h.resolveApplication();
  assert.match(h.applicationResults(), /data-action="clear-app-cache"/);
  h.state.selectedApp = null;
  assert.doesNotMatch(h.applicationResults(), /data-action="clear-app-cache"/);
});

test('clearing the selected app cache asks for confirmation and starts a job', async () => {
  const h = harness();
  h.state.apps = [{ label: '示例应用', packageName: 'com.example.app' }];
  h.state.appsLoaded = true;
  h.state.appQuery = '示例';
  h.resolveApplication();
  await h.click('clear-app-cache');
  assert.match(h.modal.innerHTML, /清理应用缓存并强制停止/);
  assert.match(h.modal.innerHTML, /不会删除登录状态、文件、数据库或偏好设置/);
  assert.equal(typeof h.modal.callback, 'function');
  h.modal.callback();
  const call = h.pending.shift();
  assert.match(call.command, / start \d+ clear-app-cache 'com\.example\.app'$/);
  call.resolve({ errno: 0, stdout: 'started' });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(h.state.job.action, 'clear-app-cache');
});
