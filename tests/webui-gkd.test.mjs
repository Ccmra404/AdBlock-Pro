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
      documentElement: { dataset: {} }, body: { appendChild() {} },
      querySelector(sel) { return sel === '#toast' ? toastNode : null; }, querySelectorAll() { return []; }, addEventListener() {},
      createElement(type) { assert.equal(type, 'textarea'); return field; },
      execCommand(command) { assert.equal(command, 'copy'); return copyAllowed; },
    },
    window: {}, localStorage: { getItem() { return null; } },
    setTimeout() { return 1; }, clearTimeout() {}, requestAnimationFrame() {},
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
  assert.match(html, /ov-metric-label">查询</);
  assert.match(html, /ov-metric-label">拦截</);
  assert.match(html, /ov-metric-label">拦截率</);
  assert.doesNotMatch(html, /data-service-status/);
});

test('managePage shows project, Star prompt, and update-check entries without navigating WebView', () => {
  const h = setup();
  const html = vm.runInContext('managePage()', h.context);
  assert.doesNotMatch(html, /GKD|copy-gkd-link/);
  assert.match(html, /data-action="open-project-link"/);
  assert.match(html, /data-action="open-support-link"/);
  assert.match(html, /data-action="check-module-update"/);
  assert.match(html, /作者 Ccmra404/);
  assert.match(html, /喜欢这个项目？/);
  assert.match(html, /去 GitHub 点个 Star/);
  assert.match(html, /支持项目维护/);
  assert.doesNotMatch(html, /href="https:\/\/github\.com\/Ccmra404\/AdBlock-Pro"/);
});

test('openExternalUrl launches browser via am start and falls back to clipboard on failure', async () => {
  const ok = setup(true, async () => ({ errno: 0, stdout: '', stderr: '' }));
  await vm.runInContext("openExternalUrl(PROJECT_URL, '项目链接')", ok.context);
  assert.equal(ok.commands.length, 1);
  assert.match(ok.commands[0], /^am start --user 0 -a android\.intent\.action\.VIEW -d 'https:\/\/github\.com\/Ccmra404\/AdBlock-Pro'$/);
  assert.equal(ok.field.selected, undefined);

  await vm.runInContext("openExternalUrl(RELEASES_URL, 'Release 链接')", ok.context);
  assert.match(ok.commands[1], /^am start --user 0 -a android\.intent\.action\.VIEW -d 'https:\/\/github\.com\/Ccmra404\/AdBlock-Pro\/releases'$/);

  await vm.runInContext("openExternalUrl(SUPPORT_URL, '支持项目链接')", ok.context);
  assert.match(ok.commands[2], /^am start --user 0 -a android\.intent\.action\.VIEW -d 'https:\/\/adblockpro\.ccmra\.top\/support\/'$/);

  const fallback = setup(true, async () => ({ errno: 1, stdout: '', stderr: 'Activity not found' }));
  await vm.runInContext("openExternalUrl(PROJECT_URL, '项目链接')", fallback.context);
  assert.equal(fallback.field.value, 'https://github.com/Ccmra404/AdBlock-Pro');
  assert.equal(fallback.field.selected, true);
  assert.equal(fallback.field.removed, true);

  await assert.rejects(() => vm.runInContext("openExternalUrl('https://evil.example', 'x')", ok.context), /不允许的外部链接/);
});

test('checkModuleUpdate compares versionCode strictly, preserves cached drafts across navigation, and handles errors', async () => {
  let resolveExec;
  const h = setup(true, () => new Promise(r => { resolveExec = r; }));
  const btn = { disabled: false, small: { textContent: '' }, querySelector(s) { return s === 'small' ? this.small : null; } };
  const statusBox = { innerHTML: '' };
  const draftInput = { value: 'AdBlock-Pro-config-20261206-120000.tar.gz' };
  const pageHost = {
    firstChild: null,
    appendChild(node) { this.restored = node; },
  };
  const savedFragment = { id: 'manage-fragment' };
  vm.runInContext(`state.page = 'manage';`, h.context);
  const origQS = h.context.document.querySelector;
  h.context.document.createDocumentFragment = () => ({ appendChild() {} });
  h.context.document.querySelector = sel => sel === '[data-action="check-module-update"]' ? btn
    : sel === '#about-update-status' ? statusBox
    : sel === '#backup-filename' ? draftInput
    : sel === '#page-content' ? pageHost
    : origQS(sel);

  // Start check on manage, navigate away to home while in-flight, complete check, then navigate back.
  const pending = vm.runInContext('checkModuleUpdate()', h.context);
  assert.equal(btn.disabled, true);
  vm.runInContext(`state.page = 'home'; pageFragments.set('manage', { draft: 'kept' });`, h.context);
  resolveExec({ errno: 0, stdout: 'v0.14.8\t63\n{"version":"v0.15.0","versionCode":64}', stderr: '' });
  await pending;
  assert.equal(vm.runInContext(`pageFragments.has('manage')`, h.context), true);
  assert.equal(draftInput.value, 'AdBlock-Pro-config-20261206-120000.tar.gz');

  vm.runInContext(`navigate('manage')`, h.context);
  assert.equal(pageHost.restored?.draft, 'kept');
  assert.equal(btn.disabled, false);
  assert.equal(btn.small.textContent, '发现新版本 v0.15.0');
  assert.match(statusBox.innerHTML, /发现新版本 v0\.15\.0/);
  assert.match(statusBox.innerHTML, /前往 GitHub 下载更新/);
  assert.match(statusBox.innerHTML, /data-action="open-release-link"/);

  const same = setup(true, async () => ({ errno: 0, stdout: 'v0.14.8\t63\n{"version":"v0.14.8","versionCode":63}', stderr: '' }));
  await vm.runInContext('checkModuleUpdate()', same.context);
  const htmlSame = vm.runInContext('managePage()', same.context);
  assert.match(htmlSame, /已是最新 · v0\.14\.8/);
  assert.doesNotMatch(htmlSame, /前往 GitHub 下载更新/);
  assert.doesNotMatch(htmlSame, /当前已是最新版本（/);

  const olderRemote = setup(true, async () => ({ errno: 0, stdout: 'v0.15.0\t64\n{"version":"v0.14.8","versionCode":63}', stderr: '' }));
  await vm.runInContext('checkModuleUpdate()', olderRemote.context);
  const htmlNewer = vm.runInContext('managePage()', olderRemote.context);
  assert.match(htmlNewer, /本地版本较新 · v0\.15\.0/);
  assert.doesNotMatch(htmlNewer, /发现新版本/);

  const badLocal = setup(true, async () => ({ errno: 0, stdout: 'unknown\t0\n{"version":"v0.14.8","versionCode":63}', stderr: '' }));
  await vm.runInContext('checkModuleUpdate()', badLocal.context);
  assert.match(vm.runInContext('managePage()', badLocal.context), /无法确认本地版本编号/);

  for (const badBody of ['not-json', '{"version":"v0.15.0","versionCode":true}', '{"version":"v0.15.0","versionCode":[64]}', '{"version":"v0.15.0","versionCode":0}']) {
    const malformed = setup(true, async () => ({ errno: 0, stdout: `v0.14.8\t63\n${badBody}`, stderr: '' }));
    await vm.runInContext('checkModuleUpdate()', malformed.context);
    assert.match(vm.runInContext('managePage()', malformed.context), /远端版本信息格式无效/);
  }

  const netErr = setup(true, async () => ({ errno: 1, stdout: '', stderr: 'network timeout' }));
  await vm.runInContext('checkModuleUpdate()', netErr.context);
  assert.match(vm.runInContext('managePage()', netErr.context), /network timeout/);
});

test('unsupported clipboard reports a useful error and removes the temporary field', async () => {
  const h = setup(false);
  await assert.rejects(() => vm.runInContext("copyText('https://github.com/Ccmra404/AdBlock-Pro')", h.context), /当前宿主无法复制/);
  assert.equal(h.field.removed, true);
  assert.equal(h.commands.length, 0);
});
