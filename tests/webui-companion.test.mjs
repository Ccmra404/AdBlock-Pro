import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

// Companion app detection/install talks to the Root bridge, whose exec()
// resolves { errno, stdout, stderr }. These tests pin the contract: a missing
// or odd-shaped answer must never look like "installed" or "install succeeded".
const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

function harness(execImpl) {
  const pending = [];
  const toastNode = { textContent: '', hidden: true };
  const context = vm.createContext({
    document: {
      documentElement: {},
      body: {},
      hidden: false,
      addEventListener() {},
      querySelector: selector => (selector === '#toast' ? toastNode : null),
      querySelectorAll: () => [],
    },
    localStorage: { getItem: () => null, setItem() {}, removeItem() {} },
    window: {},
    exec: execImpl || (command => new Promise(resolve => pending.push({ command, resolve }))),
    requestAnimationFrame: () => 1,
    cancelAnimationFrame() {},
    setTimeout: () => 1,
    clearTimeout() {},
    setInterval() {},
  });
  vm.runInContext(source, context);
  vm.runInContext('let renderCount = 0; render = () => { renderCount += 1; };', context);
  const api = vm.runInContext('({ state, detectCompanionApp, installCompanionApp, companionHomeBannerMarkup })', context);
  return {
    state: api.state,
    pending,
    toastText: () => toastNode.textContent,
    banner: () => api.companionHomeBannerMarkup(),
    detect: () => api.detectCompanionApp(),
    install: () => api.installCompanionApp(),
  };
}

const flush = async () => { for (let i = 0; i < 4; i += 1) await new Promise(setImmediate); };

test('detection reports an installed companion without showing the guide', async () => {
  const h = harness();
  const done = h.detect();
  h.pending.shift().resolve({ errno: 0, stdout: 'package:/data/app/~~aBc/com.ccmra.adblockpro-9/base.apk\n' });
  await done;
  assert.equal(h.state.companionInstalled, true);
  assert.equal(h.state.companionBundled, false);
  assert.equal(h.banner(), '');
});

test('detection reports "checked and absent" for a successful empty answer', async () => {
  const h = harness();
  const done = h.detect();
  h.pending.shift().resolve({ errno: 0, stdout: '', stderr: '' });
  await done;
  assert.equal(h.state.companionInstalled, false);
  assert.match(h.banner(), /独立伴侣 App/);
  assert.match(h.banner(), /获取 ↗/);
});

test('detection surfaces the bundled APK so the guide offers one-click install', async () => {
  const h = harness();
  const done = h.detect();
  h.pending.shift().resolve({ errno: 0, stdout: '__ABP_BUNDLED__\n' });
  await done;
  assert.equal(h.state.companionInstalled, false);
  assert.equal(h.state.companionBundled, true);
  assert.match(h.banner(), /一键安装/);
});

for (const [label, answer] of [
  ['a non-zero exit code', { errno: 1, stdout: 'pm: inaccessible', stderr: 'permission denied' }],
  ['a result without errno or stdout', {}],
  ['a non-string stdout', { errno: 0, stdout: { packages: [] } }],
  ['a non-numeric errno', { errno: 'unknown', stdout: 'package:x' }],
]) {
  test(`detection stays unknown instead of prompting on ${label}`, async () => {
    const h = harness();
    const done = h.detect();
    h.pending.shift().resolve(answer);
    await done;
    assert.equal(h.state.companionInstalled, null);
    assert.equal(h.banner(), '', 'a failed check must not nag the user');
    assert.ok(h.state.companionDetectError, 'the failure keeps a diagnosable reason');
  });
}

test('detection keeps the bridge failure diagnosable when exec rejects', async () => {
  const h = harness(() => Promise.reject(new Error('Root WebUI 接口不可用')));
  await h.detect();
  assert.equal(h.state.companionInstalled, null);
  assert.equal(h.banner(), '');
  assert.match(h.state.companionDetectError, /Root WebUI/);
});

test('install reports success only when the installer returns ok', async () => {
  const h = harness();
  const done = h.install();
  h.pending.shift().resolve({ errno: 0, stdout: 'installing...\n{"ok":true,"message":"伴侣 App 安装成功"}\n' });
  await done;
  assert.equal(h.state.companionInstalled, true);
  assert.match(h.toastText(), /伴侣 App 安装成功/);
  assert.equal(h.state.companionInstalling, false);
});

test('install never claims success on a non-zero installer exit code', async () => {
  const h = harness();
  const done = h.install();
  h.pending.shift().resolve({ errno: 1, stdout: '', stderr: 'pm install failed' });
  await done;
  assert.equal(h.state.companionInstalled, null);
  assert.match(h.toastText(), /安装失败：安装脚本退出码 1/);
});

test('install reports an unrecognised installer payload instead of success', async () => {
  const h = harness();
  const done = h.install();
  h.pending.shift().resolve({ errno: 0, stdout: 'no json here\n' });
  await done;
  assert.equal(h.state.companionInstalled, null);
  assert.match(h.toastText(), /没有返回可识别结果/);
});

test('install falls back to the download link when the bundle is missing', async () => {
  const h = harness();
  const done = h.install();
  h.pending.shift().resolve({ errno: 0, stdout: '{"ok":false,"error":"missing"}' });
  await flush();
  const launch = h.pending.shift();
  assert.match(launch.command, /android\.intent\.action\.VIEW/);
  launch.resolve({ errno: 0, stdout: '' });
  await done;
  assert.equal(h.state.companionInstalled, null, 'a missing bundle is not an installed app');
  assert.equal(h.state.companionBundled, false);
  assert.match(h.toastText(), /已尝试在浏览器打开伴侣 App 下载/);
});
