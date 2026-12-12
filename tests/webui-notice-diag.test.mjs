import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

const noticeJson = notices => JSON.stringify({ schema_version: 1, notices });

// Minimal page harness: the Overview banner, the notice switch and the
// diagnostics card only need the node lookups they touch, the captured click
// listeners and a controllable Shell bridge.
function harness({ ksu = null, page = 'home' } = {}) {
  const pending = [];
  const toastNode = { textContent: '', hidden: true, timer: 0 };
  const noticeHost = { innerHTML: '' };
  const diagHost = { innerHTML: '' };
  const document = {
    documentElement: {},
    body: {},
    hidden: false,
    addEventListener() {},
    querySelector(selector) {
      if (selector === '#toast') return toastNode;
      if (selector === '#notice-banner-host') return noticeHost;
      if (selector === '#diag-section') return diagHost;
      return null;
    },
    querySelectorAll() { return []; },
  };
  const window = ksu ? { ksu } : {};
  const context = vm.createContext({
    document,
    localStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
    window,
    TextEncoder,
    btoa: value => Buffer.from(value, 'binary').toString('base64'),
    exec(command) {
      const call = { command };
      pending.push(call);
      return new Promise(resolve => { call.resolve = resolve; });
    },
    requestAnimationFrame() { return 1; },
    cancelAnimationFrame() {},
    setTimeout() { return 1; },
    clearTimeout() {},
    setInterval() { return 1; },
  });
  vm.runInContext(source, context);
  const api = vm.runInContext(
    '({ state, COMMAND, DIAG, parseNoticeList, noticeBannerMarkup, noticeEnabled, renderHomeNotice, loadNotices, dismissNotice, feedbackIssueUrl, moduleVersions, diagnosticsMarkup, diagResultMarkup, exportDiagnostics, shareDiagnostics, managePage, homePage, noticeRequestId })',
    context);
  if (page) api.state.page = page;
  return { ...api, context, pending, toastNode, noticeHost, diagHost };
}

const settled = async fn => { const result = fn(); await new Promise(setImmediate); return result; };

// ------------------------------------------------------------- notices ----

test('parseNoticeList keeps only the documented schema and drops hostile entries', () => {
  const h = harness();
  const parsed = h.parseNoticeList(`${JSON.stringify({ schema_version: 1, notices: [] })}\n${noticeJson([
    { id: '2026-12-dns-maintenance', type: 'maintenance', title: 'DNS 维护', url: 'https://example.invalid/notice' },
    { id: 'poll-1', type: 'poll', title: '投票' },
    { id: 'bad id', type: 'poll', title: '跳过' },
    { id: 'x1', type: 'ad', title: '跳过' },
    { id: 'x2', type: 'poll', title: '' },
    { id: 'x3', type: 'poll', title: 't'.repeat(121) },
    { id: '2026-12-dns-maintenance', type: 'poll', title: '重复' },
    null,
    42,
  ])}`);
  assert.deepEqual(Array.from(parsed, item => item.id), ['2026-12-dns-maintenance', 'poll-1']);
  assert.equal(parsed[0].url, 'https://example.invalid/notice');

  for (const text of ['', 'not json', '[]', '{"schema_version":2,"notices":[]}', '{"schema_version":1,"notices":{}}']) {
    assert.deepEqual(Array.from(h.parseNoticeList(text)), [], 'rejects ' + text);
  }
  assert.equal(h.parseNoticeList(noticeJson(Array.from({ length: 40 }, (_, index) => ({
    id: 'notice-' + index, type: 'maintenance', title: '公告 ' + index,
  })))).length, 20, 'the module already caps at 20; the page keeps the same bound');
});

test('the Overview banner is a single dismissible line and stays empty without notices', () => {
  const h = harness();
  assert.equal(h.noticeBannerMarkup([]), '');
  h.state.notices = [];
  h.renderHomeNotice();
  assert.equal(h.noticeHost.innerHTML, '');

  const markup = h.noticeBannerMarkup([
    { id: 'n1', type: 'maintenance', title: 'DNS 维护窗口', url: 'https://example.invalid/maintenance' },
    { id: 'n2', type: 'poll', title: '下一版功能投票' },
  ]);
  assert.match(markup, /class="notice-banner"/);
  assert.match(markup, /href="https:\/\/example\.invalid\/maintenance"/);
  assert.match(markup, /target="_blank" rel="noopener noreferrer"/);
  assert.match(markup, /data-notice-url="https:\/\/example\.invalid\/maintenance"/);
  assert.match(markup, /data-action="notice-dismiss" data-notice-id="n1"/);
  assert.match(markup, /aria-label="忽略这条公告"/);
  assert.match(markup, /\+1<\/span>>?/);
  assert.match(markup, /维护/);

  const plain = h.noticeBannerMarkup([{ id: 'n3', type: 'poll', title: '没有链接', url: 'http://insecure.invalid/x' }]);
  assert.doesNotMatch(plain, /data-notice-url/, 'http links are never rendered as tappable https links');
  assert.match(plain, /投票/);
});

test('loadNotices asks the Root shell and only renders unread notices', async () => {
  const h = harness();
  h.state.noticesLoaded = false;
  const loading = h.loadNotices();
  const call = h.pending.shift();
  assert.equal(call.command, `${h.COMMAND} --notice list`);
  call.resolve({ errno: 0, stdout: noticeJson([{ id: 'n1', type: 'maintenance', title: '公告一', url: 'https://example.invalid/a' }]) + '\n' });
  await loading;
  assert.equal(h.state.notices.length, 1);
  assert.equal(h.state.noticesLoaded, true);
  assert.match(h.noticeHost.innerHTML, /公告一/);

  const failed = h.loadNotices(true);
  const refresh = h.pending.shift();
  assert.equal(refresh.command, `${h.COMMAND} --notice refresh`);
  refresh.resolve({ errno: 1, stdout: '', stderr: 'offline' });
  await failed;
  assert.deepEqual(Array.from(h.state.notices), [], 'network and script failures hide the banner');

  const disabled = h.loadNotices();
  h.pending.shift().resolve({ errno: 0, stdout: '{"schema_version":1,"notices":[]}' });
  await disabled;
  assert.equal(h.noticeHost.innerHTML, '', 'notice_enabled=off renders an empty channel');
});

test('dismiss hides the banner immediately and records the id in the module', async () => {
  const h = harness();
  h.state.notices = [
    { id: 'n1', type: 'maintenance', title: '公告一' },
    { id: 'n2', type: 'poll', title: '公告二' },
  ];
  h.renderHomeNotice();
  const dismissing = h.dismissNotice('n1');
  assert.doesNotMatch(h.noticeHost.innerHTML, /公告一/, 'optimistic removal');
  assert.match(h.noticeHost.innerHTML, /公告二/);
  const call = h.pending.shift();
  assert.equal(call.command, `${h.COMMAND} --notice dismiss 'n1'`);
  call.resolve({ errno: 0, stdout: noticeJson([{ id: 'n2', type: 'poll', title: '公告二' }]) });
  await dismissing;
  assert.deepEqual(Array.from(h.state.notices, item => item.id), ['n2']);

  const failing = h.dismissNotice('n2');
  assert.equal(h.noticeHost.innerHTML, '', 'the last notice disappears at once');
  h.pending.shift().resolve({ errno: 1, stdout: '', stderr: 'locked' });
  await failing;
  assert.deepEqual(Array.from(h.state.notices, item => item.id), ['n2'], 'a failed dismiss restores the notice');
  assert.match(h.noticeHost.innerHTML, /公告二/);

  await h.dismissNotice('bad id; rm -rf /');
  assert.equal(h.pending.length, 0, 'malformed ids never reach the shell');
});

test('the notice switch is stored in settings.conf and defaults to on', () => {
  const h = harness();
  const html = h.managePage();
  assert.match(html, /接收维护公告与投票/);
  assert.match(html, /data-toggle="notice" checked/);
  assert.match(html, /不上传任何设备信息/);

  h.state.status = { notice_enabled: 'off' };
  assert.doesNotMatch(h.managePage(), /data-toggle="notice" checked/);
  assert.equal(h.noticeEnabled({ notice_enabled: 'off' }), false);
  assert.equal(h.noticeEnabled({}), true, 'older installs without the key stay enabled');
  assert.equal(h.noticeEnabled(null), true);
});

// --------------------------------------------------------- diagnostics ----

test('Settings list exactly what the sanitized bundle includes and excludes', () => {
  const h = harness();
  const html = h.managePage();
  assert.match(html, /id="diag-section"/);
  assert.match(html, /诊断与反馈/);
  assert.match(html, /导出脱敏诊断包/);
  assert.match(html, /提交 GitHub 反馈/);
  assert.match(html, /data-action="diag-open"/);
  assert.match(html, /data-action="diag-issue"/);
  assert.doesNotMatch(html, /id="diag-export-panel"/, 'the disclosure opens before anything is written');

  h.state.diagOpen = true;
  const open = h.managePage();
  for (const text of ['机型、系统版本与内核版本', 'Root 框架', '模块与 DNS 核心版本', '脱敏后的运行配置', '日志尾部', '网络摘要']) {
    assert.ok(open.includes(text), 'included: ' + text);
  }
  for (const text of ['admin.auth', 'AI API Key', 'querylog', '个人黑白名单', 'Wi-Fi SSID']) {
    assert.ok(open.includes(text), 'excluded: ' + text);
  }
  assert.match(open, /data-action="diag-export"/);
  assert.match(open, /data-action="diag-close"/);
});

test('exportDiagnostics runs scripts/diag-export.sh and shows the archive path', async () => {
  const ksu = { shareFile: () => true };
  const h = harness({ ksu, page: 'manage' });
  h.state.diagOpen = true;
  const exporting = h.exportDiagnostics();
  assert.match(h.diagHost.innerHTML, /正在收集并脱敏设备信息/);
  const call = h.pending.shift();
  assert.equal(call.command, h.DIAG);
  assert.match(call.command, /scripts\/diag-export\.sh$/);
  call.resolve({ errno: 0, stdout: '/sdcard/Download/AdBlock Pro/adblock-pro-diag-20261212-101112.zip\n' });
  await exporting;
  assert.equal(h.state.diagExportPath, '/sdcard/Download/AdBlock Pro/adblock-pro-diag-20261212-101112.zip');
  assert.equal(h.state.diagExportBusy, false);
  assert.match(h.diagHost.innerHTML, /adblock-pro-diag-20261212-101112\.zip/);
  assert.match(h.diagHost.innerHTML, /data-action="diag-share"/, 'standalone app offers the share sheet');

  const failing = h.exportDiagnostics();
  h.pending.shift().resolve({ errno: 3, stdout: '', stderr: '[AdBlock Pro] 诊断包已中止：包含禁止的敏感文件。' });
  await failing;
  assert.equal(h.state.diagExportPath, '');
  assert.match(h.state.diagExportError, /诊断包已中止/);
});

test('the share button only appears with the native bridge and forwards the path', () => {
  const webui = harness();
  webui.state.diagExportPath = '/sdcard/Download/AdBlock Pro/adblock-pro-diag-20261212-101112.zip';
  assert.doesNotMatch(webui.diagResultMarkup(), /data-action="diag-share"/, 'KernelSU WebUI hosts keep a plain hint');

  const shared = [];
  const app = harness({ ksu: { shareFile: path => { shared.push(path); return true; } } });
  app.state.diagExportPath = '/sdcard/Download/AdBlock Pro/adblock-pro-diag-20261212-101112.zip';
  assert.match(app.diagResultMarkup(), /data-action="diag-share"/);
  app.shareDiagnostics();
  assert.deepEqual(shared, ['/sdcard/Download/AdBlock Pro/adblock-pro-diag-20261212-101112.zip']);
  assert.match(app.toastNode.textContent, /分享面板/);
});

test('the GitHub feedback link is pre-filled with facts only and never with secrets', () => {
  const h = harness();
  const url = h.feedbackIssueUrl({
    title: 'DNS 不生效',
    moduleVersion: 'v0.15.0',
    coreVersion: 'AdBlockPro DNS 1.4.0',
    device: 'Xiaomi 2211133C',
    android: '15',
    kernel: '5.15.94-android14',
    state: 'paused',
    mode: 'balanced',
    // Fields outside the documented summary must never reach the public form.
    adminAuth: 'ADMINAUTH-SECRET-9f8e7d',
    apiKey: 'sk-fake-AIKEY-49f2-zz',
    querylog: 'QUERYLOG-LEAK.example.com',
    ssid: 'HomeNet-Secret-42',
  });
  assert.match(url, /^https:\/\/github\.com\/Ccmra404\/AdBlock-Pro\/issues\/new\?title=/);
  const parsed = new URL(url);
  assert.equal(parsed.searchParams.get('title'), '[反馈] DNS 不生效');
  const body = parsed.searchParams.get('body');
  for (const text of ['模块版本：v0.15.0', 'DNS 核心：AdBlockPro DNS 1.4.0', '设备：Xiaomi 2211133C', 'Android：15', '内核：5.15.94-android14', '运行状态：paused', '过滤模式：balanced']) {
    assert.ok(body.includes(text), 'summary line: ' + text);
  }
  for (const secret of ['ADMINAUTH-SECRET-9f8e7d', 'sk-fake-AIKEY-49f2-zz', 'QUERYLOG-LEAK.example.com', 'HomeNet-Secret-42']) {
    assert.ok(!body.includes(secret), 'no ' + secret + ' in the issue body');
  }

  const bare = h.feedbackIssueUrl({});
  assert.equal(new URL(bare).searchParams.get('title'), '[反馈] AdBlock Pro 使用问题');
  assert.match(new URL(bare).searchParams.get('body'), /模块版本：未知/);

  const versions = h.moduleVersions({ module: 'version=v0.15.0 / AdBlockPro DNS 1.4.0' });
  assert.deepEqual({ ...versions }, { module: 'v0.15.0', core: 'AdBlockPro DNS 1.4.0' });
  assert.deepEqual({ ...h.moduleVersions(null) }, { module: '', core: '' });
});

// ------------------------------------------------------- native shell ----

const manifest = readFileSync(new URL('../app/src/main/AndroidManifest.xml', import.meta.url), 'utf8');
const bridge = readFileSync(new URL('../app/src/main/kotlin/com/ccmra/adblockpro/web/KsuBridge.kt', import.meta.url), 'utf8');
const shareHelper = readFileSync(new URL('../app/src/main/kotlin/com/ccmra/adblockpro/web/DiagnosticShare.kt', import.meta.url), 'utf8');
const filePaths = readFileSync(new URL('../app/src/main/res/xml/file_paths.xml', import.meta.url), 'utf8');
const bindhosts = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const webuiConfig = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8');
const webuiJob = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
const configBackup = readFileSync(new URL('../scripts/config-backup.sh', import.meta.url), 'utf8');
const diagExport = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');
const defaultSettings = readFileSync(new URL('../settings.conf', import.meta.url), 'utf8');

test('the companion app still has no INTERNET permission and shares through FileProvider', () => {
  assert.ok(!manifest.includes('android.permission.INTERNET'), 'AndroidManifest.xml must never declare INTERNET');
  assert.doesNotMatch(manifest, /<uses-permission[^>]*permission\.INTERNET/);
  assert.match(manifest, /android:name="androidx\.core\.content\.FileProvider"/);
  assert.match(manifest, /android:authorities="com\.ccmra\.adblockpro\.fileprovider"/);
  assert.match(manifest, /android:exported="false"/);
  assert.match(manifest, /android:grantUriPermissions="true"/);
  assert.match(manifest, /android:resource="@xml\/file_paths"/);
  assert.match(filePaths, /<cache-path name="diag" path="diag\/" \/>/);
  assert.doesNotMatch(filePaths, /external-path|root-path|files-path/, 'only the cache copy is exposed');
});

test('openUrl accepts https only and shareFile re-validates the archive', () => {
  assert.match(bridge, /fun openUrl\(url: String\?\): Boolean/);
  assert.match(bridge, /startsWith\("https:\/\/"\)/);
  assert.match(bridge, /Intent\.ACTION_VIEW/);
  assert.doesNotMatch(bridge, /startsWith\("http:\/\/"\)/, 'http links are refused, not opened');

  assert.match(bridge, /fun shareFile\(path: String\?\): Boolean/);
  assert.match(bridge, /DiagnosticShare\.archiveName\(path\)/);
  assert.match(bridge, /FileProvider\.getUriForFile/);
  assert.match(bridge, /FLAG_GRANT_READ_URI_PERMISSION/);
  assert.match(bridge, /Intent\.createChooser/);
  assert.match(bridge, /DiagnosticShare\.hasArchiveMagic/);

  assert.match(shareHelper, /adblock-pro-diag-\[0-9\]\{8\}-\[0-9\]\{6\}/);
  assert.match(shareHelper, /"\/sdcard\/Download\/AdBlock Pro"/);
  assert.doesNotMatch(bridge, /android\.permission\.INTERNET/);
});

test('the notice channel and the switch are wired through Root shell scripts', () => {
  assert.match(bindhosts, /--notice\)\n[\s\S]{0,220}exec "\$BB" sh "\$AGH\/scripts\/notice\.sh" "\$@"/);
  assert.match(bindhosts, /--set-notice\)[\s\S]{0,500}notice_enabled=%s/);
  assert.match(bindhosts, /notice_enabled=%s\\n' "\$filtering_enabled"/, 'status exposes the persisted value');
  assert.match(webuiConfig, /\n  notice\)\n[\s\S]{0,200}--set-notice/);
  assert.match(webuiJob, /auto-update\|autostart\|vpn-compat\|notice\) case "\$3" in on\|off\)/);
  assert.match(configBackup, /\^notice_enabled=\(on\|off\)\$/);
  assert.match(diagExport, /block_dot_853 notice_enabled redir_port/);
  assert.match(defaultSettings, /^notice_enabled=on$/m);
  assert.doesNotMatch(source, /fetch\(|XMLHttpRequest/, 'the page never fetches notices itself');
  assert.match(source, /`\$\{COMMAND\} --notice \$\{force \? 'refresh' : 'list'\}`/);
});
