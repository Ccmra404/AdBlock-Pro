import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

function harness() {
  const pending = [], handlers = {};
  const panel = { innerHTML: '' };
  const toast = { textContent: '', hidden: true };
  const summary = { textContent: '' };
  const input = { value: '' };
  const context = vm.createContext({
    document: {
      documentElement: {}, body: {},
      addEventListener(name, fn) { handlers[name] = fn; },
      querySelector(selector) {
        if (selector === '#trusted-wifi-panel') return panel;
        if (selector === '[data-action="trusted-wifi-open"] small') return summary;
        if (selector === '#trusted-wifi-input') return input;
        if (selector === '#toast') return toast;
        return null;
      },
      querySelectorAll() { return []; },
    },
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    window: {},
    exec(command) { return new Promise(resolve => pending.push({ command, resolve })); },
    setTimeout, clearTimeout, setInterval() { return 1; }, requestAnimationFrame() {}, cancelAnimationFrame() {},
  });
  vm.runInContext(source, context);
  const api = vm.runInContext(
    '({ state, managePage, trustedWifiMarkup, trustedWifiSummary, parseTrustedWifiList, renderTrustedWifi, loadTrustedWifi, addTrustedWifi, addTrustedWifiFromInput, addCurrentTrustedWifi, removeTrustedWifi, saveTrustedWifi })', context);
  return { context, pending, handlers, panel, toast, summary, input, ...api };
}
const flush = () => new Promise(resolve => setImmediate(resolve));
const listOf = value => Array.from(value);

async function openPanel(h, saved = 'Home,Office', current = 'Home') {
  h.state.trustedWifiOpen = true;
  const read = h.loadTrustedWifi(true);
  assert.match(h.pending[0].command, /bindhosts\.sh --get-trusted-wifi$/);
  h.pending.shift().resolve({ errno: 0, stdout: `${saved}\n` });
  await flush();
  const currentRequest = h.pending.shift();
  assert.match(currentRequest.command, /bindhosts\.sh --current-wifi-ssid$/);
  currentRequest.resolve(current === null ? { errno: 1, stderr: 'disconnected' } : { errno: 0, stdout: `${current}\n` });
  await read;
}

test('Settings shows one compact trusted Wi-Fi sub-entry row and never inlines the SSID list', () => {
  const h = harness();
  h.state.trustedWifiLoaded = true;
  h.state.trustedWifiList = ['Home', 'Office'];
  const html = h.managePage();
  assert.equal((html.match(/data-action="trusted-wifi-open"/g) || []).length, 1);
  assert.match(html, /信任 Wi-Fi/);
  assert.match(html, /已添加 2 个 Wi-Fi · 命中时自动暂停接管/);
  assert.match(html, /id="trusted-wifi-panel"><\/div>/);
  assert.doesNotMatch(html, /Home/);
  assert.doesNotMatch(html, /Office/);
  assert.doesNotMatch(html, /data-action="trusted-wifi-remove"/);
  assert.doesNotMatch(html, /data-action="trusted-wifi-add"/);
  assert.match(source, /case 'trusted-wifi-open'/);

  h.state.trustedWifiList = [];
  assert.match(h.managePage(), /未配置/);
});

test('closing a pending trusted Wi-Fi read invalidates it and a reopen starts fresh', async () => {
  const h = harness();
  vm.runInContext('render = () => {};', h.context);
  h.state.trustedWifiOpen = true;
  const first = h.loadTrustedWifi(true);
  const firstList = h.pending.shift();
  assert.match(firstList.command, /--get-trusted-wifi$/);
  assert.equal(h.state.trustedWifiLoading, true);

  await h.handlers.click({ target: { closest(selector) {
    return selector === '[data-action], [data-filter]' ? { dataset: { action: 'trusted-wifi-close' } } : null;
  } } });
  assert.equal(h.state.trustedWifiOpen, false);
  assert.equal(h.state.trustedWifiLoading, false);

  h.state.trustedWifiOpen = true;
  const second = h.loadTrustedWifi(true);
  const secondList = h.pending.shift();
  firstList.resolve({ errno: 0, stdout: 'Old\n' });
  await first;
  assert.deepEqual(Array.from(h.state.trustedWifiList), [], 'late old list is ignored');

  secondList.resolve({ errno: 0, stdout: 'New\n' });
  await flush();
  const current = h.pending.shift();
  assert.match(current.command, /--current-wifi-ssid$/);
  current.resolve({ errno: 0, stdout: 'NewCurrent\n' });
  await second;
  assert.deepEqual(Array.from(h.state.trustedWifiList), ['New']);
  assert.equal(h.state.trustedWifiCurrent, 'NewCurrent');
});

test('the trusted Wi-Fi action sits among switch rows in one grouped list', () => {
  const h = harness();
  const html = h.managePage();
  const start = html.indexOf('<div class="rows m3-group">');
  const end = html.indexOf('</section>', start);
  const group = html.slice(start, end);
  assert.match(group, /class="rowitem"/);
  assert.match(group, /data-action="trusted-wifi-open"/);
});

test('opening the sub-page reads the saved list and the current SSID without location permission', async () => {
  const h = harness();
  await openPanel(h);
  assert.match(h.panel.innerHTML, /当前 Wi-Fi/);
  assert.match(h.panel.innerHTML, /Home/);
  assert.match(h.panel.innerHTML, /Office/);
  assert.match(h.panel.innerHTML, /data-action="trusted-wifi-add-current"[^>]*disabled/, 'already-saved SSID cannot be added twice');
  assert.match(h.panel.innerHTML, /添加当前 Wi-Fi/);
  assert.match(h.panel.innerHTML, /data-action="trusted-wifi-remove" data-ssid="Office"/);
  assert.match(h.panel.innerHTML, /id="trusted-wifi-input"/);
  assert.equal(h.summary.textContent, '已添加 2 个 Wi-Fi · 命中时自动暂停接管');
  assert.equal(h.state.trustedWifiLoaded, true);
});

test('a disconnected device disables the current Wi-Fi shortcut', async () => {
  const h = harness();
  await openPanel(h, 'Home', null);
  assert.equal(h.state.trustedWifiCurrent, '');
  assert.match(h.panel.innerHTML, /未连接 Wi-Fi/);
  assert.match(h.panel.innerHTML, /data-action="trusted-wifi-add-current"[^>]*disabled/);
});

test('adding the current Wi-Fi saves the comma-separated list and updates the Settings row', async () => {
  const h = harness();
  h.state.trustedWifiOpen = true;
  h.state.trustedWifiLoaded = true;
  h.state.trustedWifiList = ['Home'];
  h.state.trustedWifiCurrent = '咖啡店';
  const add = h.addCurrentTrustedWifi();
  const request = h.pending.shift();
  assert.match(request.command, /bindhosts\.sh --set-trusted-wifi 'Home,咖啡店'$/);
  request.resolve({ errno: 0, stdout: '[+] Trusted Wi-Fi list saved' });
  await add;
  assert.deepEqual(listOf(h.state.trustedWifiList), ['Home', '咖啡店']);
  assert.equal(h.summary.textContent, '已添加 2 个 Wi-Fi · 命中时自动暂停接管');
  assert.match(h.toast.textContent, /咖啡店/);
});

test('manual input adds a trimmed SSID and clears the draft', async () => {
  const h = harness();
  h.state.trustedWifiOpen = true;
  h.state.trustedWifiLoaded = true;
  h.state.trustedWifiList = [];
  h.input.value = '  Study  ';
  const add = h.addTrustedWifiFromInput();
  const request = h.pending.shift();
  assert.match(request.command, /bindhosts\.sh --set-trusted-wifi 'Study'$/);
  request.resolve({ errno: 0, stdout: '' });
  await add;
  assert.deepEqual(listOf(h.state.trustedWifiList), ['Study']);
  assert.equal(h.state.trustedWifiInput, '');
  assert.match(h.panel.innerHTML, /value=""/);
  assert.equal(h.summary.textContent, '已添加 1 个 Wi-Fi · 命中时自动暂停接管');
});

test('invalid, duplicate and missing SSIDs never reach the shell', async () => {
  const h = harness();
  h.state.trustedWifiLoaded = true;
  h.state.trustedWifiList = ['Home'];
  await h.addTrustedWifi('Bad,Name');
  assert.equal(h.pending.length, 0);
  assert.match(h.toast.textContent, /不能包含逗号/);
  await h.addTrustedWifi('Home');
  assert.equal(h.pending.length, 0);
  assert.match(h.toast.textContent, /已在信任列表/);
  await h.addTrustedWifi('   ');
  assert.equal(h.pending.length, 0);
  assert.match(h.toast.textContent, /请输入 Wi-Fi 名称/);
  assert.deepEqual(listOf(h.state.trustedWifiList), ['Home']);
});

test('removing a saved SSID saves the remaining list', async () => {
  const h = harness();
  h.state.trustedWifiLoaded = true;
  h.state.trustedWifiList = ['Home', 'Office'];
  h.state.trustedWifiCurrent = 'Office';
  const remove = h.removeTrustedWifi('Home');
  const request = h.pending.shift();
  assert.match(request.command, /bindhosts\.sh --set-trusted-wifi 'Office'$/);
  request.resolve({ errno: 0, stdout: '' });
  await remove;
  assert.deepEqual(listOf(h.state.trustedWifiList), ['Office']);
  assert.equal(h.summary.textContent, '已添加 1 个 Wi-Fi · 命中时自动暂停接管');
  assert.match(h.toast.textContent, /已移除/);
});

test('a failed save keeps the previous list and surfaces the error', async () => {
  const h = harness();
  h.state.trustedWifiLoaded = true;
  h.state.trustedWifiList = ['Home'];
  const add = h.addTrustedWifi('Cafe');
  h.pending.shift().resolve({ errno: 1, stderr: 'disk full' });
  await add;
  assert.deepEqual(listOf(h.state.trustedWifiList), ['Home']);
  assert.match(h.state.trustedWifiError, /disk full/);
  assert.match(h.state.trustedWifiError, /保持原状/);
  assert.match(h.toast.textContent, /disk full/);
});

test('saving is refused until the saved list has been read', async () => {
  const h = harness();
  h.state.trustedWifiLoaded = false;
  await h.addTrustedWifi('Home');
  assert.equal(h.pending.length, 0);
  assert.match(h.toast.textContent, /正在读取信任 Wi-Fi/);
});

test('webroot keeps zero fetch() and XMLHttpRequest usage', () => {
  const dir = new URL('../webroot/', import.meta.url);
  const files = readdirSync(dir).filter(name => /\.(?:js|mjs)$/.test(name));
  assert.ok(files.length > 0);
  for (const name of files) {
    const text = readFileSync(new URL(name, dir), 'utf8');
    assert.doesNotMatch(text, /\bfetch\s*\(|XMLHttpRequest/, `webroot/${name} must not use fetch/XMLHttpRequest`);
  }
});
