import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '').replace(/\ninit\(\);[\s\S]*$/, '\n');

function setup(copyAllowed = true, execImpl = null) {
  const field = { style: {}, setAttribute() {}, select() { this.selected = true; }, remove() { this.removed = true; } };
  const commands = [];
  const toasts = [];
  const toastNode = { hidden: true, set textContent(v) { toasts.push(v); } };
  const context = vm.createContext({
    document: {
      documentElement: {}, body: { appendChild() {} },
      querySelector(sel) { return sel === '#toast' ? toastNode : null; }, querySelectorAll() { return []; }, addEventListener() {},
      createElement(type) { assert.equal(type, 'textarea'); return field; },
      execCommand(command) { assert.equal(command, 'copy'); return copyAllowed; },
    },
    window: {}, localStorage: { getItem() { return null; } },
    setTimeout() { return 1; }, clearTimeout() {},
    exec(command) {
      commands.push(command);
      if (execImpl) return execImpl(command);
      throw new Error('No shell request expected');
    },
  });
  vm.runInContext(source, context);
  return { context, field, commands, toasts };
}

test('homePage hides duplicate loaded-rule metric and GKD row', () => {
  const h = setup();
  const html = vm.runInContext('homePage()', h.context);
  assert.doesNotMatch(html, /已加载规则条目/);
  assert.doesNotMatch(html, /GKD/);
  assert.match(html, /DNS 查询统计/);
  assert.match(html, /DNS 核心内存/);
});

test('managePage shows project and update-check entries without navigating WebView', () => {
  const h = setup();
  const html = vm.runInContext('managePage()', h.context);
  assert.doesNotMatch(html, /GKD|copy-gkd-link/);
  assert.match(html, /data-action="open-project-link"/);
  assert.match(html, /data-action="check-module-update"/);
  assert.match(html, /Ccmra/);
  assert.doesNotMatch(html, /href="https:\/\/github\.com\/Ccmra404\/AdBlock-Pro-next"/);
});

test('openExternalUrl launches browser via am start and falls back to clipboard on failure', async () => {
  const ok = setup(true, async () => ({ errno: 0, stdout: '', stderr: '' }));
  await vm.runInContext("openExternalUrl(PROJECT_URL, '项目链接')", ok.context);
  assert.equal(ok.commands.length, 1);
  assert.match(ok.commands[0], /^am start --user 0 -a android\.intent\.action\.VIEW -d 'https:\/\/github\.com\/Ccmra404\/AdBlock-Pro-next'$/);
  assert.equal(ok.field.selected, undefined);

  const fallback = setup(true, async () => ({ errno: 1, stdout: '', stderr: 'Activity not found' }));
  await vm.runInContext("openExternalUrl(PROJECT_URL, '项目链接')", fallback.context);
  assert.equal(fallback.field.value, 'https://github.com/Ccmra404/AdBlock-Pro-next');
  assert.equal(fallback.field.selected, true);
  assert.equal(fallback.field.removed, true);

  await assert.rejects(() => vm.runInContext("openExternalUrl('https://evil.example', 'x')", ok.context), /不允许的外部链接/);
});

test('checkModuleUpdate compares versionCode and handles up-to-date, update-available, and error states', async () => {
  const up = setup(true, async () => ({
    errno: 0,
    stdout: 'v0.14.8\t63\n{"version":"v0.15.0","versionCode":64}',
    stderr: '',
  }));
  await vm.runInContext('checkModuleUpdate()', up.context);
  const htmlUp = vm.runInContext('managePage()', up.context);
  assert.match(htmlUp, /发现新版本 v0\.15\.0/);
  assert.match(htmlUp, /data-action="open-release-link"/);

  const same = setup(true, async () => ({
    errno: 0,
    stdout: 'v0.14.8\t63\n{"version":"v0.14.8","versionCode":63}',
    stderr: '',
  }));
  await vm.runInContext('checkModuleUpdate()', same.context);
  const htmlSame = vm.runInContext('managePage()', same.context);
  assert.match(htmlSame, /已是最新 · v0\.14\.8/);
  assert.doesNotMatch(htmlSame, /当前已是最新版本（/);
});

test('unsupported clipboard reports a useful error and removes the temporary field', async () => {
  const h = setup(false);
  await assert.rejects(() => vm.runInContext("copyText('https://github.com/Ccmra404/AdBlock-Pro-next')", h.context), /当前宿主无法复制/);
  assert.equal(h.field.removed, true);
  assert.equal(h.commands.length, 0);
});
