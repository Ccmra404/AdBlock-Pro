import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');
const styles = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');

const noticeJson = notices => JSON.stringify({ schema_version: 1, notices });

// Minimal page harness: the Overview banner, the diagnostics card and the
// in-app feedback form only need the node lookups they touch, the captured
// click listeners and a controllable Shell bridge.
function harness({ ksu = null, page = 'home' } = {}) {
  const pending = [];
  const toastNode = { textContent: '', hidden: true, timer: 0 };
  const noticeDialog = { innerHTML: '', open: false, showModal() { this.open = true; }, close() { this.open = false; } };
  const noticeBell = { hidden: false, attrs: {}, classList: { values: new Set(), toggle(name, on) { if (on) this.values.add(name); else this.values.delete(name); } }, setAttribute(name, value) { this.attrs[name] = value; } };
  const noticeDot = { hidden: true };
  const diagHost = { innerHTML: '' };
  const feedbackPreview = { textContent: '' };
  const feedbackSheet = { innerHTML: '', open: false, showModal() { this.open = true; }, close() { this.open = false; } };
  const document = {
    documentElement: {},
    body: {},
    hidden: false,
    addEventListener() {},
    querySelector(selector) {
      if (selector === '#toast') return toastNode;
      if (selector === '#notice-modal') return noticeDialog;
      if (selector === '#notice-bell-btn') return noticeBell;
      if (selector === '#notice-bell-dot') return noticeDot;
      if (selector === '#diag-section') return diagHost;
      if (selector === '#feedback-sheet') return feedbackSheet;
      if (selector === '#feedback-preview-text') return feedbackPreview;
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
    '({ state, COMMAND, parseNoticeList, noticeKindLabel, noticeBellMarkup, syncNoticeBell, noticeModalMarkup, openNoticeModal, closeNoticeModal, renderNoticeModal, maybeAutoOpenNotice, openNoticeFromBell, handleNoticeBackdrop, loadNotices, dismissNotice, acknowledgeNotice, followNotice, feedbackKindValid, feedbackTextValid, feedbackCommand, feedbackMarkup, feedbackFormMarkup, feedbackReceiptMarkup, openFeedbackSheet, closeFeedbackSheet, renderFeedbackSheet, toggleFeedbackPreview, resetFeedbackForm, submitFeedbackForm, loadFeedbackPreview, exportFeedbackBundle, copyFeedbackReceipt, diagnosticsMarkup, runSelfCheck, selfCheckResultMarkup, managePage, homePage, noticeRequestId })',
    context);
  if (page) api.state.page = page;
  return { ...api, context, pending, toastNode, noticeDialog, noticeBell, noticeDot, diagHost, feedbackPreview, feedbackSheet };
}

const settled = async fn => { const result = fn(); await new Promise(setImmediate); return result; };
const tick = () => new Promise(setImmediate);

// ------------------------------------------------------------- notices ----

test('parseNoticeList keeps the documented schema, priority metadata and a three-item queue', () => {
  const h = harness();
  const parsed = h.parseNoticeList(`${JSON.stringify({ schema_version: 1, notices: [] })}\n${noticeJson([
    { id: 'bad id', type: 'poll', title: '跳过' },
    { id: 'x1', type: 'ad', title: '跳过' },
    { id: 'x2', type: 'poll', title: '' },
    { id: 'x3', type: 'poll', title: 't'.repeat(121) },
    null,
    42,
    { id: '2026-12-dns-maintenance', type: 'maintenance', title: 'DNS 维护', body: '窗口内可能短暂中断', url: 'https://example.invalid/notice', priority: 'high' },
    { id: 'poll-1', type: 'poll', title: '投票' },
    { id: 'x4', type: 'poll', title: '未知优先级', priority: 'urgent' },
    { id: '2026-12-dns-maintenance', type: 'poll', title: '重复' },
  ])}`);
  assert.deepEqual(Array.from(parsed, item => item.id), ['2026-12-dns-maintenance', 'poll-1', 'x4']);
  assert.equal(parsed[0].url, 'https://example.invalid/notice');
  assert.equal(parsed[0].body, '窗口内可能短暂中断');
  assert.equal(parsed[0].priority, 'high');
  assert.equal(parsed[1].priority, 'normal', 'an absent priority defaults to normal');
  assert.equal(parsed[2].priority, 'normal', 'unknown priority values fall back to normal');

  for (const text of ['', 'not json', '[]', '{"schema_version":2,"notices":[]}', '{"schema_version":1,"notices":{}}']) {
    assert.deepEqual(Array.from(h.parseNoticeList(text)), [], 'rejects ' + text);
  }
  assert.equal(h.parseNoticeList(noticeJson(Array.from({ length: 40 }, (_, index) => ({
    id: 'notice-' + index, type: 'maintenance', title: '公告 ' + index,
  })))).length, 3, 'the UI queue is capped at three unread notices');
});

test('the Overview banner is gone: a topbar bell and centered M3 modal replace it', () => {
  const h = harness();
  const emptyBell = h.noticeBellMarkup([]);
  assert.match(emptyBell, /id="notice-bell-btn"/);
  assert.match(emptyBell, /data-action="notice-bell"/);
  assert.match(emptyBell, /id="notice-bell-dot" hidden/);
  const unreadBell = h.noticeBellMarkup([{ id: 'n1', type: 'maintenance', title: '公告' }]);
  assert.match(unreadBell, /class="notice-bell has-unread"/);
  assert.match(unreadBell, /class="notice-bell-dot"/);
  assert.doesNotMatch(unreadBell, /id="notice-bell-dot" hidden/);

  const home = h.homePage();
  assert.doesNotMatch(home, /notice-banner-host|data-notice-banner/, 'Overview content never hosts an inline banner');
  assert.match(home, /class="panel hero"/);

  h.state.notices = [
    { id: 'n1', type: 'maintenance', title: 'DNS 维护窗口', body: '维护期间解析可能短暂变慢。', url: 'https://example.invalid/maintenance', priority: 'high' },
    { id: 'n2', type: 'poll', title: '下一版功能投票', priority: 'normal' },
  ];
  h.syncNoticeBell();
  assert.equal(h.noticeDot.hidden, false, 'the unread dot lights up with queued notices');
  h.openNoticeModal(0);
  assert.equal(h.noticeDialog.open, true);
  const html = h.noticeDialog.innerHTML;
  assert.match(html, /class="notice-card"/);
  assert.match(html, /class="notice-eyebrow"/);
  assert.match(html, /维护公告/);
  assert.match(html, /class="notice-counter">1 \/ 2</, 'the position appears only while more than one notice remains');
  assert.match(html, /id="notice-modal-title"[^>]*>DNS 维护窗口</);
  assert.match(html, /class="notice-text">维护期间解析可能短暂变慢。/);
  assert.match(html, /data-action="notice-ack" data-notice-id="n1">下一条</, 'more notices keep the muted 下一条 action');
  assert.match(html, /class="notice-action notice-action-muted"/);
  assert.match(html, /data-action="notice-link" data-notice-id="n1">查看详情 ↗</);
  assert.doesNotMatch(html, /notice-close|>×</, 'no top-right close button');
  assert.doesNotMatch(html, /2027-|expires|公告 ID|id：/i, 'no id or expiry footnote');

  h.state.notices = [{ id: 'n3', type: 'poll', title: '没有链接', url: 'http://insecure.invalid/x' }];
  h.openNoticeModal(0);
  const plain = h.noticeDialog.innerHTML;
  assert.match(plain, /功能投票/);
  assert.match(plain, /data-action="notice-ack"[^>]*>我知道了</);
  assert.match(plain, /notice-action-primary/);
  assert.doesNotMatch(plain, /data-action="notice-link"/, 'insecure links are never rendered');
  assert.doesNotMatch(plain, /notice-counter/, 'a single notice has no counter');
  h.closeNoticeModal();
  assert.equal(h.noticeDialog.open, false);
  assert.equal(h.noticeDialog.innerHTML, '');
});

test('loadNotices lights the bell and only auto-opens for priority high, once', async () => {
  const h = harness();
  h.state.noticesLoaded = false;
  const normalLoad = h.loadNotices();
  const call = h.pending.shift();
  assert.equal(call.command, `${h.COMMAND} --notice list`);
  call.resolve({ errno: 0, stdout: noticeJson([{ id: 'n1', type: 'maintenance', title: '普通公告', priority: 'normal' }]) + '\n' });
  await normalLoad;
  assert.equal(h.state.notices.length, 1);
  assert.equal(h.state.noticesLoaded, true);
  assert.equal(h.noticeDot.hidden, false, 'normal priority still lights the unread dot');
  assert.equal(h.noticeDialog.open, false, 'normal priority never pops up');
  assert.equal(h.state.noticeOpen, false);

  const highLoad = h.loadNotices();
  h.pending.shift().resolve({ errno: 0, stdout: noticeJson([{ id: 'n2', type: 'maintenance', title: '高优先级公告', priority: 'high' }]) });
  await highLoad;
  assert.equal(h.noticeDialog.open, true, 'a high-priority notice opens the modal');
  assert.equal(h.state.noticeOpen, true);
  assert.match(h.noticeDialog.innerHTML, /高优先级公告/);

  h.closeNoticeModal();
  const again = h.loadNotices(true);
  const refresh = h.pending.shift();
  assert.equal(refresh.command, `${h.COMMAND} --notice refresh`);
  refresh.resolve({ errno: 0, stdout: noticeJson([{ id: 'n2', type: 'maintenance', title: '高优先级公告', priority: 'high' }]) });
  await again;
  assert.equal(h.noticeDialog.open, false, 'the automatic popup happens only once per session');

  const failed = h.loadNotices(true);
  h.pending.shift().resolve({ errno: 1, stdout: '', stderr: 'offline' });
  await failed;
  assert.deepEqual(Array.from(h.state.notices), [], 'network and script failures clear the queue');
  assert.equal(h.noticeDot.hidden, true, 'an empty queue hides the dot');

  const disabled = h.loadNotices();
  h.pending.shift().resolve({ errno: 0, stdout: '{"schema_version":1,"notices":[]}' });
  await disabled;
  assert.equal(h.noticeDot.hidden, true, 'notice_enabled=off keeps the bell quiet');
});

test('acknowledging dismisses through the Root shell and advances the queue', async () => {
  const h = harness();
  h.state.notices = [
    { id: 'n1', type: 'maintenance', title: '公告一', priority: 'high' },
    { id: 'n2', type: 'poll', title: '公告二', priority: 'normal' },
  ];
  h.openNoticeModal(0);
  const dismissing = h.acknowledgeNotice('n1');
  const call = h.pending.shift();
  assert.equal(call.command, `${h.COMMAND} --notice dismiss 'n1'`);
  call.resolve({ errno: 0, stdout: noticeJson([{ id: 'n2', type: 'poll', title: '公告二' }]) });
  await dismissing;
  assert.deepEqual(Array.from(h.state.notices, item => item.id), ['n2']);
  assert.equal(h.noticeDialog.open, true, 'the next unread notice stays open');
  assert.match(h.noticeDialog.innerHTML, /公告二/);
  assert.match(h.noticeDialog.innerHTML, /我知道了/, 'the last notice offers 我知道了');

  const last = h.acknowledgeNotice('n2');
  h.pending.shift().resolve({ errno: 0, stdout: '{"schema_version":1,"notices":[]}' });
  await last;
  assert.equal(h.noticeDialog.open, false, 'an empty queue closes the modal');
  assert.equal(h.state.noticeOpen, false);
  assert.equal(h.noticeDot.hidden, true);

  h.state.notices = [{ id: 'n5', type: 'maintenance', title: '失败公告' }];
  h.syncNoticeBell();
  h.openNoticeModal(0);
  const failing = h.acknowledgeNotice('n5');
  h.pending.shift().resolve({ errno: 1, stdout: '', stderr: 'locked' });
  await failing;
  assert.deepEqual(Array.from(h.state.notices, item => item.id), ['n5'], 'a failed dismiss restores the notice');
  assert.equal(h.noticeDialog.open, true);
  assert.match(h.noticeDialog.innerHTML, /失败公告/);
  assert.equal(h.noticeDot.hidden, false);

  assert.equal(await h.dismissNotice('bad id; rm -rf /'), false);
  assert.equal(h.pending.length, 0, 'malformed ids never reach the shell');
});

test('bell click opens notice history modal with read and unread entries plus refresh action', async () => {
  const h = harness();
  h.state.notices = [];
  h.openNoticeFromBell();
  assert.equal(h.noticeDialog.open, true);
  assert.match(h.noticeDialog.innerHTML, /公告与历史通知/);
  const call = h.pending.shift();
  assert.equal(call.command, `${h.COMMAND} --notice history`);
  call.resolve({
    errno: 0,
    stdout: noticeJson([
      { id: 'n-unread', type: 'poll', title: '未读投票', url: 'https://example.invalid/poll', read: false },
      { id: 'n-read', type: 'maintenance', title: '已读维护', body: '已结束', read: true },
    ]),
  });
  await tick();
  assert.match(h.noticeDialog.innerHTML, /未读投票/);
  assert.match(h.noticeDialog.innerHTML, /已读维护/);
  assert.match(h.noticeDialog.innerHTML, /data-action="notice-history-refresh"/);
  assert.equal(h.state.notices.length, 1);
  assert.equal(h.noticeDot.hidden, false);
});

test('the dimmed backdrop closes without dismissing while an external link persists read state', async () => {
  const h = harness();
  h.state.notices = [{ id: 'n3', type: 'maintenance', title: '待读公告' }];
  h.syncNoticeBell();
  h.openNoticeModal(0);
  assert.equal(h.handleNoticeBackdrop({ target: {} }), false, 'clicks inside cards are ignored');
  assert.equal(h.handleNoticeBackdrop({ target: h.noticeDialog }), true);
  assert.equal(h.noticeDialog.open, false);
  assert.equal(h.pending.length, 0, 'the backdrop never calls dismiss');
  assert.deepEqual(Array.from(h.state.notices, item => item.id), ['n3'], 'temporary close keeps the unread queue');
  assert.equal(h.noticeDot.hidden, false, 'the bell dot stays lit after a temporary close');

  h.state.notices = [{ id: 'n4', type: 'poll', title: '投票公告', url: 'https://example.invalid/poll' }];
  h.syncNoticeBell();
  h.openNoticeModal(0);
  const following = h.followNotice('n4');
  const dismiss = h.pending.shift();
  assert.equal(dismiss.command, `${h.COMMAND} --notice dismiss 'n4'`);
  dismiss.resolve({ errno: 0, stdout: '{"schema_version":1,"notices":[]}' });
  await tick();
  const open = h.pending.shift();
  assert.match(open.command, /^am start --user 0 -a android\.intent\.action\.VIEW -d 'https:\/\/example\.invalid\/poll'$/);
  open.resolve({ errno: 0, stdout: '' });
  await following;
  assert.equal(h.noticeDialog.open, false);
  assert.equal(h.noticeDot.hidden, true, 'the read notice no longer counts as unread');
});

test('the redundant notice switch is removed and notices keep the script default', () => {
  const h = harness();
  const html = h.managePage();
  assert.doesNotMatch(html, /接收维护公告与投票/);
  assert.doesNotMatch(html, /data-toggle="notice"/);
  assert.doesNotMatch(html, /不上传任何设备信息/, 'the old notice row copy is gone');
  h.state.status = { notice_enabled: 'off' };
  assert.doesNotMatch(h.managePage(), /data-toggle="notice" checked/);
});

// --------------------------------------------------------- diagnostics ----

test('Settings shows only the single 问题反馈 entry and no diagnostic export disclosure', () => {
  const h = harness();
  const html = h.managePage();
  assert.match(html, /id="diag-section"/);
  assert.match(html, /诊断与反馈/);
  assert.match(html, /<\/section>\s*<div id="diag-section"><section>/, 'diagnostics is a settings-stack sibling');
  assert.match(html, /<\/div>\s*<section>\s*<h2 class="section-title group-title">维护与工具<\/h2>/, 'maintenance stays the following group');
  assert.match(html, /问题反馈/);
  assert.match(html, /反馈漏拦、误杀或断网问题，自动附带脱敏日志/);
  assert.match(html, /data-action="feedback-open"/);
  assert.doesNotMatch(html, /导出脱敏诊断包/, 'the separate export card is removed');
  assert.doesNotMatch(html, /提交应用内反馈/, 'the old entry label is gone');
  assert.doesNotMatch(html, /data-action="diag-open"/);
  assert.doesNotMatch(html, /data-action="diag-export"/);
  assert.doesNotMatch(html, /id="diag-export-panel"/);
  assert.doesNotMatch(html, /diag-disclosure/);
  assert.doesNotMatch(html, /机型、系统版本与内核版本/, 'the 11-item disclosure list is removed');
  assert.doesNotMatch(html, /admin\.auth/);
  assert.doesNotMatch(html, /github\.com\/Ccmra404\/AdBlock-Pro\/issues/);
});

test('opening the feedback sheet renders the 2x2 grid, counter, switch and action links', () => {
  const h = harness();
  h.openFeedbackSheet();
  assert.equal(h.feedbackSheet.open, true, 'the dedicated dialog is shown');
  assert.equal(h.state.feedbackOpen, true);
  const html = h.feedbackSheet.innerHTML;
  assert.match(html, /id="feedback-title"[^>]*>问题反馈</);
  assert.match(html, /直接提交给开发者，无需登录 GitHub/);
  assert.match(html, /class="feedback-close"[^>]*>×<\/button>/);
  assert.match(html, /class="feedback-kind-grid"/);
  assert.match(html, /暂不支持直接附截图；如需附图可留联系方式或在 GitHub Issue 补充。/);
  for (const text of ['广告漏拦', '页面误杀', '断网 \/ 代理冲突', '其他建议']) {
    assert.ok(html.includes(text), 'kind option: ' + text);
  }
  for (const kind of ['ad_leak', 'false_positive', 'network_conflict', 'other']) {
    assert.ok(html.includes(`data-kind="${kind}"`), 'kind value: ' + kind);
  }
  assert.match(html, /id="feedback-text"[^>]*maxlength="2000"/);
  assert.match(html, /id="feedback-counter"[^>]*>0 \/ 2000</);
  assert.match(html, /id="feedback-contact"[^>]*maxlength="120"/);
  assert.match(html, /选填 · 仅开发者可见/);
  assert.match(html, /id="feedback-diag"[^>]*\bchecked/);
  assert.match(html, /class="switch"/);
  assert.match(html, /附带脱敏诊断摘要/);
  for (const tag of ['已剔除密码与密钥', '不含查询记录', '不含个人名单与 Wi-Fi 名']) {
    assert.ok(html.includes(tag), 'privacy tag: ' + tag);
  }
  assert.match(html, /data-action="feedback-preview-toggle"/);
  assert.match(html, /预览将发送的脱敏内容/);
  assert.match(html, /id="feedback-preview-box"/);
  assert.match(html, /class="btn btn-primary feedback-submit"/);
  assert.match(html, /一键提交反馈/);
  assert.match(html, /data-action="feedback-export"/);
  assert.match(html, /离线或仅导出本地诊断包/);
  assert.doesNotMatch(html, /收起/, 'no redundant bottom collapse button');
  assert.doesNotMatch(html, /反馈已提交 · 编号/);

  h.state.feedbackText = '漏拦广告';
  assert.match(h.feedbackMarkup(), /4 \/ 2000/);
  h.state.feedbackIncludeDiag = false;
  assert.doesNotMatch(h.feedbackMarkup(), /id="feedback-diag"[^>]*\bchecked/);

  h.closeFeedbackSheet();
  assert.equal(h.feedbackSheet.open, false);
  assert.equal(h.state.feedbackOpen, false);
});

test('the feedback sheet CSS keeps an equal 2x2 category grid, fixed counters and a full-width submit', () => {
  assert.match(styles, /\.feedback-kind-grid\{display:grid;grid-template-columns:repeat\(2, minmax\(0, 1fr\)\);gap:8px\}/);
  assert.match(styles, /\.feedback-counter\{[^}]*font-variant-numeric:tabular-nums/);
  assert.match(styles, /\.feedback-submit\{width:100%;min-height:48px;border-radius:999px\}/);
  assert.match(styles, /\.feedback-preview-wrap\{display:grid;grid-template-rows:0fr/);
  assert.match(styles, /\.feedback-preview-wrap\.is-open\{grid-template-rows:1fr\}/);
});

test('a successful submit shows the receipt view and clears the form', async () => {
  const h = harness({ page: 'manage' });
  h.openFeedbackSheet();
  h.state.feedbackKind = 'ad_leak';
  h.state.feedbackText = '打开 XX App 仍有开屏广告';
  h.state.feedbackContact = '酷安 ID 123';
  const submitting = h.submitFeedbackForm();
  const call = h.pending.shift();
  assert.match(call.command, /--feedback submit --kind 'ad_leak'/);
  assert.match(call.command, /--diag 1$/);
  call.resolve({ errno: 0, stdout: '{"ok":true,"id":"FB-20261212-AB12CD"}\n' });
  await submitting;
  assert.equal(h.state.feedbackReceiptId, 'FB-20261212-AB12CD');
  assert.equal(h.state.feedbackText, '');
  assert.equal(h.state.feedbackContact, '');
  const html = h.feedbackMarkup();
  assert.match(html, /已收到你的反馈/);
  assert.match(html, /FB-20261212-AB12CD/);
  assert.match(html, /data-action="feedback-copy-receipt"/);
  assert.match(html, /复制编号/);
  assert.match(html, /data-action="feedback-reset"/);
  assert.match(html, /返回继续反馈/);
  assert.doesNotMatch(html, /id="feedback-text"/, 'the form is replaced by the receipt');
  assert.match(h.feedbackSheet.innerHTML, /已收到你的反馈/);
});

test('a failed submit keeps the description and contact and shows the two fallbacks', async () => {
  const h = harness({ page: 'manage' });
  h.openFeedbackSheet();
  h.state.feedbackKind = 'network_conflict';
  h.state.feedbackText = '开启后 XX App 无法联网';
  h.state.feedbackContact = 'kept@example.invalid';
  const submitting = h.submitFeedbackForm();
  assert.match(h.pending[0].command, /--feedback submit --kind 'network_conflict'/);
  h.pending.shift().resolve({ errno: 0, stdout: '{"ok":false,"error":"offline","message":"网络不可用或超时"}\n' });
  await submitting;
  assert.equal(h.state.feedbackText, '开启后 XX App 无法联网', 'failure must never clear the description');
  assert.equal(h.state.feedbackContact, 'kept@example.invalid', 'failure must never clear the contact');
  assert.match(h.state.feedbackError, /网络不可用或超时/);
  const html = h.feedbackMarkup();
  assert.match(html, /提交失败，内容已保留/);
  assert.match(html, /开启后 XX App 无法联网/);
  assert.match(html, /value="kept@example\.invalid"/);
  assert.match(html, /data-action="feedback-submit"/);
  assert.match(html, /重试提交/);
  assert.match(html, /data-action="feedback-export"/);
  assert.match(html, /导出本地诊断包（含本次描述）/);
});

test('the offline export fallback keeps the description and shares the local archive', async () => {
  const shared = [];
  const h = harness({ page: 'manage', ksu: { shareFile: path => { shared.push(path); return true; } } });
  h.openFeedbackSheet();
  h.state.feedbackKind = 'other';
  h.state.feedbackText = '没有网络时也要能带上本次描述';
  h.state.feedbackError = '网络不可用或超时';
  const exporting = h.exportFeedbackBundle();
  const call = h.pending.shift();
  assert.match(call.command, /--feedback export --kind 'other'/);
  const archive = '/sdcard/Download/AdBlock Pro/adblock-pro-diag-20261212-101112.zip';
  call.resolve({ errno: 0, stdout: `{"ok":true,"path":"${archive}"}\n` });
  await exporting;
  assert.deepEqual(shared, [archive]);
  assert.equal(h.state.feedbackText, '没有网络时也要能带上本次描述');
  assert.match(h.toastNode.textContent, /分享面板/);
});

test('the preview runs through the Root helper and is shown verbatim', async () => {
  const h = harness();
  h.state.feedbackKind = 'false_positive';
  h.state.feedbackText = 'XX 页面的正常图片被拦截';
  const loading = h.loadFeedbackPreview();
  const call = h.pending.shift();
  assert.match(call.command, /--feedback preview --kind 'false_positive'/);
  call.resolve({ errno: 0, stdout: '问题类型：页面误杀\n\n问题描述：\nXX 页面的正常图片被拦截\n' });
  await loading;
  assert.match(h.state.feedbackPreview, /问题类型：页面误杀/);
  assert.match(h.feedbackPreview.textContent, /XX 页面的正常图片被拦截/);
});

test('the notice modal CSS is a compact centered M3 card with borderless text actions', () => {
  assert.match(styles, /\.notice-modal\{width:calc\(100% - 48px\);max-width:312px;max-height:70vh;[^}]*border-radius:24px/);
  assert.match(styles, /\.notice-modal::backdrop\{background:rgba\(10,10,14,\.36\)\}/);
  assert.match(styles, /:root\[data-theme="dark"\] \.notice-modal::backdrop\{background:rgba\(0,0,0,\.56\)\}/);
  assert.match(styles, /\.notice-title\{[^}]*font-size:17px/);
  assert.match(styles, /\.notice-text\{[^}]*font-size:13\.5px;line-height:1\.65;white-space:pre-line;overflow-wrap:anywhere/);
  assert.match(styles, /\.notice-body\{[^}]*overflow-y:auto/);
  assert.match(styles, /\.notice-action\{min-height:40px;[^}]*background:transparent/);
  assert.match(styles, /\.notice-action-muted\{color:var\(--muted\);font-weight:500\}/);
  assert.match(styles, /\.notice-action-primary\{color:var\(--primary\);font-weight:700\}/);
  assert.match(styles, /\.notice-bell-dot\{[^}]*background:var\(--error\)/);
  assert.doesNotMatch(styles, /\.notice-banner[{\s-]/, 'the inline banner styles are removed');
});

// ------------------------------------------------------- native shell ----

const manifest = readFileSync(new URL('../app/src/main/AndroidManifest.xml', import.meta.url), 'utf8');
const networkSecurityConfig = readFileSync(new URL('../app/src/main/res/xml/network_security_config.xml', import.meta.url), 'utf8');
const bridge = readFileSync(new URL('../app/src/main/kotlin/com/ccmra/adblockpro/web/KsuBridge.kt', import.meta.url), 'utf8');
const shareHelper = readFileSync(new URL('../app/src/main/kotlin/com/ccmra/adblockpro/web/DiagnosticShare.kt', import.meta.url), 'utf8');
const filePaths = readFileSync(new URL('../app/src/main/res/xml/file_paths.xml', import.meta.url), 'utf8');
const bindhosts = readFileSync(new URL('../bindhosts.sh', import.meta.url), 'utf8');
const webuiConfig = readFileSync(new URL('../webui-config.sh', import.meta.url), 'utf8');
const webuiJob = readFileSync(new URL('../webui-job.sh', import.meta.url), 'utf8');
const configBackup = readFileSync(new URL('../scripts/config-backup.sh', import.meta.url), 'utf8');
const diagExport = readFileSync(new URL('../scripts/diag-export.sh', import.meta.url), 'utf8');
const feedbackSubmit = readFileSync(new URL('../scripts/feedback-submit.sh', import.meta.url), 'utf8');
const defaultSettings = readFileSync(new URL('../settings.conf', import.meta.url), 'utf8');

test('the companion app limits INTERNET to loopback and shares through FileProvider', () => {
  assert.match(manifest, /<uses-permission\s+android:name="android\.permission\.INTERNET"\s*\/>/);
  assert.match(manifest, /<application\b[^>]*android:networkSecurityConfig="@xml\/network_security_config"/);
  assert.match(networkSecurityConfig, /<base-config\s+cleartextTrafficPermitted="false"\s*\/>/);
  assert.match(
    networkSecurityConfig,
    /<domain-config\s+cleartextTrafficPermitted="true">\s*<domain\s+includeSubdomains="false">127\.0\.0\.1<\/domain>\s*<\/domain-config>/,
  );
  const cleartextDomains = [...networkSecurityConfig.matchAll(/<domain\b[^>]*>([^<]*)<\/domain>/g)].map(match => match[1].trim());
  assert.deepEqual(cleartextDomains, ['127.0.0.1'], 'only loopback may use cleartext');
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

test('the notice channel and the in-app feedback form are wired through Root shell scripts', () => {
  assert.match(bindhosts, /--notice\)\n[\s\S]{0,220}exec "\$BB" sh "\$AGH\/scripts\/notice\.sh" "\$@"/);
  assert.match(bindhosts, /--feedback\)\n[\s\S]{0,220}exec "\$BB" sh "\$AGH\/scripts\/feedback-submit\.sh" "\$@"/);
  assert.match(bindhosts, /--set-notice\)[\s\S]{0,500}notice_enabled=%s/);
  assert.match(bindhosts, /notice_enabled=%s\\n' "\$filtering_enabled"/, 'status exposes the persisted value');
  assert.match(webuiConfig, /\n  notice\)\n[\s\S]{0,200}--set-notice/);
  assert.match(webuiJob, /auto-update\|autostart\|vpn-compat\|notice\) case "\$3" in on\|off\)/);
  assert.match(configBackup, /\^notice_enabled=\(on\|off\)\$/);
  assert.match(diagExport, /block_dot_853 notice_enabled redir_port/);
  assert.match(defaultSettings, /^notice_enabled=on$/m);
  assert.match(feedbackSubmit, /feedback\.adblockpro\.ccmra\.top\/submit/);
  assert.match(feedbackSubmit, /--connect-timeout 8 --max-time 15/);
  assert.match(feedbackSubmit, /Content-Type: application\/json/);
  assert.match(feedbackSubmit, /X-ABP-Client: abp-feedback\/1/);
  assert.match(feedbackSubmit, /--data-binary "@\$payload"/);
  assert.doesNotMatch(source, /fetch\(|XMLHttpRequest/, 'the page never fetches notices or feedback itself');
  assert.match(source, /`\$\{COMMAND\} --notice \$\{force \? 'refresh' : 'list'\}`/);
  assert.match(source, /--feedback \$\{mode\}/);
  assert.match(webuiJob, /self-check\)/);
  assert.match(webuiJob, /\/control\/self_check/);
});

test('diagnosticsMarkup exposes live self-check and renders 4-hop connectivity verdicts without percentages', async () => {
  const h = harness({ page: 'manage' });
  assert.match(h.diagnosticsMarkup(), /data-action="self-check"/);

  const runPromise = h.runSelfCheck();
  assert.equal(h.state.selfCheckBusy, true);
  assert.match(h.diagHost.innerHTML, /正在探测本地监听/);
  assert.equal(h.pending.length, 1);
  assert.match(h.pending[0].command, /webui-job\.sh self-check$/);

  h.pending[0].resolve({
    errno: 0,
    stdout: JSON.stringify({
      ok: true,
      verdict: 'degraded_with_fallback',
      local_dns: { ok: true, latency_ms: 4 },
      bootstrap: { '223.5.5.5': 'ok' },
      upstream: { 'https://dns.alidns.com/dns-query': 'timeout' },
      fallback: { '119.29.29.29': 'ok' },
      bootstrap_ok: 1,
      bootstrap_total: 1,
      upstream_ok: 0,
      upstream_total: 1,
      fallback_ok: 1,
      fallback_total: 1,
    }),
  });
  await runPromise;

  assert.equal(h.state.selfCheckBusy, false);
  assert.match(h.diagHost.innerHTML, /主上游异常，备用可用/);
  assert.match(h.diagHost.innerHTML, /正常 · 4 ms/);
  assert.match(h.diagHost.innerHTML, /0\/1 可用/);
  assert.match(h.diagHost.innerHTML, /dns\.alidns\.com\/dns-query \(timeout\)/);
  assert.doesNotMatch(h.diagHost.innerHTML, /%/);
});

test('no webroot asset performs direct network requests', () => {
  const dir = new URL('../webroot/', import.meta.url);
  for (const name of readdirSync(dir)) {
    if (!/\.(?:js|html)$/.test(name)) continue;
    const text = readFileSync(new URL(name, dir), 'utf8');
    assert.doesNotMatch(text, /\bfetch\s*\(|XMLHttpRequest/, 'webroot/' + name + ' must not use fetch/XMLHttpRequest');
  }
});
