import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

function harness() {
  const pending = [];
  const timers = [];
  const controls = [];
  const toastNode = {};
  const heroDescription = { textContent: '', hidden: true };
  const heroSymbol = { innerHTML: '', dataset: {} };
  const hero = { dataset: {} };
  const heroTitleClasses = new Set();
  const heroTitle = { textContent: '', classList: {
    toggle(name, enabled) { if (enabled) heroTitleClasses.add(name); else heroTitleClasses.delete(name); },
    contains(name) { return heroTitleClasses.has(name); },
  } };
  const heroBadge = { textContent: '' };
  const heroStatValue = { textContent: '' };
  const heroStat = { hidden: true, querySelector(selector) { return selector === 'strong' ? heroStatValue : null; } };
  const heroChips = { innerHTML: '', hidden: true };
  const serviceRows = ['未知', '未重定向'].map(text => {
    const tag = { textContent: text, classes: new Set(), classList: { toggle(name, enabled) {
      if (enabled) tag.classes.add(name); else tag.classes.delete(name);
    } } };
    return { tag, querySelector(selector) { return selector === '.tag' ? tag : null; } };
  });
  const storage = new Map();
  const handlers = {};
  const document = {
    documentElement: {},
    body: {},
    hidden: false,
    addEventListener(name, handler) { handlers[name] = handler; },
    querySelector(selector) {
      if (selector === '#toast') return toastNode;
      if (selector === '.hero-sub') return heroDescription;
      if (selector === '.hero') return hero;
      if (selector === '.hero-symbol') return heroSymbol;
      if (selector === '.hero-title') return heroTitle;
      if (selector === '[data-hero-badge]') return heroBadge;
      if (selector === '[data-hero-stat]') return heroStat;
      if (selector === '[data-hero-chips]') return heroChips;
      return null;
    },
    querySelectorAll(selector) {
      return selector === '#page-content [data-service-status] .rowitem' ? serviceRows : controls;
    },
  };
  const context = vm.createContext({
    document,
    localStorage: {
      getItem(k) { return storage.get(k) ?? null; },
      setItem(k, v) { storage.set(k, String(v)); },
      removeItem(k) { storage.delete(k); },
    },
    window: {},
    exec(command) { return new Promise(resolve => pending.push({ command, resolve })); },
    requestAnimationFrame() { return 1; },
    cancelAnimationFrame() {},
    setTimeout(callback) { timers.push(callback); return timers.length; },
    clearTimeout() {},
    setInterval() {},
  });
  vm.runInContext(source, context);
  const methods = vm.runInContext(
    '({ state, refreshStatus, syncStatusView, loadSources, loadList, loadLogs, monitorJob, abandonPendingJob, retryPendingJob, forceAbandonPendingJob, jobBannerMarkup, summaryText, memoryView, homePage, rulesPage, managePage, setBusy, nextJobId, progress, startJob, startObservation, domainCheckMarkup })', context);
  return { ...methods, pending, controls, timers, handlers, serviceRows, heroDescription, hero, heroSymbol, heroTitle, heroBadge, heroStat, heroStatValue, heroChips, context };
}
const status = (state, mode = 'balanced') =>
  ({ errno: 0, stdout: 'state=' + state + ' blocked=25 mode=' + mode + '\nfiltering_enabled=true' });
const sources = url => ({ errno: 0, stdout: 'source\t10007\tSource\t' + url + '\tenabled\tconfigured\tbase' });

test('restoring a backup reloads settings and rejects an earlier DNS response', async () => {
  const h = harness();
  h.context.setTimeout = callback => setImmediate(callback);
  vm.runInContext(`
    state.lists.blacklist = ['old.example'];
    state.dnsOpen = true;
    state.dnsDraft = { upstream_dns: ['1.1.1.1'] };
    refreshStatus = async () => {};
    loadLogs = async () => {};
    loadSources = async () => { state.sources = [{url:'https://new.example/rules'}]; };
    loadList = async kind => { state.lists[kind] = ['restored.example']; };
    render = () => {};
    syncStatusView = () => {};
  `, h.context);
  const dnsInfo = address => ({
    errno: 0,
    stdout: JSON.stringify({
      config: {upstream_dns: [address], bootstrap_dns: [], fallback_dns: [], upstream_mode: 'load_balance'},
      revision: 'a'.repeat(64), editable: true, backup_available: false,
    }),
  });
  const previousRead = vm.runInContext('loadDNS()', h.context);
  const previousRequest = h.pending.shift();
  assert.match(previousRequest.command, / dns-info$/);
  const completed = h.monitorJob('123', '--backup-restore');
  await new Promise(setImmediate);
  h.pending.shift().resolve({ errno:0, stdout:'finished\nJOB_DONE=0' });
  await new Promise(setImmediate);
  const currentRequest = h.pending.shift();
  assert.match(currentRequest.command, / dns-info$/);
  currentRequest.resolve(dnsInfo('9.9.9.9'));
  assert.equal(await completed, 0);
  previousRequest.resolve(dnsInfo('1.1.1.1'));
  await previousRead;
  assert.deepEqual(Array.from(h.state.lists.blacklist), ['restored.example']);
  assert.equal(h.state.sources[0].url, 'https://new.example/rules');
  assert.deepEqual(Array.from(h.state.dnsDraft.upstream_dns), ['9.9.9.9']);
});

for (const [name, response, failed] of [
  ['missing snapshot', {errno:1, stdout:'result is unavailable'}, true],
  ['malformed snapshot', {errno:0, stdout:'not JSON'}, true],
  ['unexpected response object', {errno:0, stdout:'{"error":"unavailable"}'}, true],
  ['valid empty snapshot', {errno:0, stdout:'{"data":[]}'}, false],
]) test(`observation completion distinguishes ${name} from zero captured domains`, async () => {
  const h = harness();
  h.state.job = {id:'123', action:'--observe'};
  h.state.observation = {id:'123', startedAt:Date.now(), duration:10, active:true};
  vm.runInContext('render = () => {}; localStorage.setItem("abp-pending-job", "123:--observe");', h.context);
  const completed = h.monitorJob('123', '--observe');
  h.timers.shift()(); await new Promise(setImmediate);
  h.pending.shift().resolve({errno:0, stdout:'finished\nJOB_DONE=0'});
  await new Promise(setImmediate);
  for (const item of h.pending.splice(0)) item.resolve(item.command.endsWith(' recent') ? {errno:0, stdout:''} : status('active'));
  await new Promise(setImmediate);
  assert.match(h.pending[0].command, /observe-result 123$/);
  h.pending.shift().resolve(response);
  await new Promise(setImmediate);
  if (!failed) {
    assert.match(h.pending[0].command, /observe-clean 123$/);
    h.pending.shift().resolve({errno:0, stdout:''});
  }
  await completed;
  const message = vm.runInContext('document.querySelector("#toast").textContent', h.context);
  if (failed) {
    assert.ok(h.state.observationError);
    assert.match(message, /读取失败/);
    assert.doesNotMatch(message, /记录 0 个域名/);
    assert.equal(vm.runInContext('localStorage.getItem("abp-pending-job")', h.context), '123:--observe');
    assert.equal(h.state.observation.id, '123', 'retain the result id for retry');
  } else {
    assert.equal(h.state.observationError, '');
    assert.match(message, /记录 0 个域名/);
  }
});

for (const [values, message] of [
  [{state:'bypassed', dns_core_running:'1', dns_takeover:'off'}, /核心正在运行.*接管已关闭/],
  [{state:'degraded', dns_core_running:'1', dns_takeover:'on'}, /核心正在运行.*监听或接管异常/],
  [{state:'paused', dns_core_running:'0'}, /核心未运行/],
]) test(`observation explains ${values.state} without changing DNS settings`, async () => {
  const h = harness(); h.state.status = values;
  await h.startObservation();
  const text = vm.runInContext('document.querySelector("#toast").textContent', h.context);
  assert.match(text, message);
  assert.equal(h.pending.length, 0);
});

test('unreadable, zero or inconsistent RSS never renders as 0.0 MB', () => {
  const h = harness();
  for (const rss of ['0', '', undefined, 'unavailable', '-1', 'NaN']) {
    h.state.status = { state: 'active', dns_rss_kb: rss };
    assert.equal(h.memoryView().value, '—');
    assert.doesNotMatch(h.homePage(), /0\.0 <span/);
  }
  h.state.status = { dns_rss_kb: '2300', dns_pss_kb: '25484' };
  assert.equal(h.memoryView().value, '—');
});

test('memory labels distinguish approximate RSS from a dated exact diagnostic sample', () => {
  const h = harness();
  h.state.status = { dns_rss_kb: '2300', dns_mem_source: 'status_estimate' };
  assert.equal(h.memoryView().value, '2.2');
  assert.match(h.memoryView().label, /估计/);
  h.state.status = { dns_rss_kb: '32768', dns_pss_kb: '25484', dns_mem_source: 'rollup_sample', dns_mem_sampled_at: '1791691200' };
  assert.equal(h.memoryView().value, '32.0');
  assert.match(h.memoryView().label, /PSS 24\.9 MB/);
  assert.match(h.memoryView().label, /采样/);
});

test('overview keeps the main status brief and preserves diagnostics below it', () => {
  const h = harness();
  h.state.status = { state: 'bypassed', dns_core_running: '1', dns_listener: '1', dns_health: 'takeover_off', dns_takeover: 'off', dns_redirect: '0' };
  assert.equal(h.summaryText()[0], '已关闭系统接管');
  assert.equal(h.summaryText()[1], 'DNS 核心仍在运行。');
  assert.doesNotMatch(h.homePage(), /class="status-pills"/);
  assert.match(h.homePage(), /data-service-status/);
  assert.doesNotMatch(h.summaryText().join(' '), /故障|未完全就绪/);
  h.syncStatusView();
  assert.equal(h.heroDescription.hidden, false);
  assert.equal(h.heroDescription.textContent, 'DNS 核心仍在运行。');

  h.state.status = { state: 'active', dns_core_running: '1', dns_listener: '1', dns_takeover: 'on', dns_redirect: '1', filtering_enabled: 'true' };
  assert.match(h.homePage(), /class="hero-sub">广告过滤和系统 DNS 接管均已启用。/);
  assert.match(h.homePage(), /data-toggle="filtering" checked/);
  h.syncStatusView();
  assert.equal(h.heroDescription.hidden, false);
});

test('hero tone and icon map every status category on first render', () => {
  const h = harness();
  for (const [name, status, error, subtitle, tone, kind] of [
    ['missing status', null, '', '', 'pending', 'info'],
    ['device error', null, 'backend offline', '请检查管理器的 Root WebUI 连接。', 'error', 'activity'],
    ['core stopped', { state: 'paused', dns_core_running: '0' }, '', '', 'off', 'power'],
    ['manual takeover off', { state: 'bypassed', dns_core_running: '1', dns_takeover: 'off', dns_redirect: '0' }, '', 'DNS 核心仍在运行。', 'off', 'power'],
    ['paused filtering', { state: 'active', filtering_enabled: 'false' }, '', 'DNS 解析仍在运行。', 'off', 'power'],
    ['listener error', { state: 'degraded', dns_listener: '0', dns_health: 'listener_failed' }, '', '请在环境诊断中检查监听端口。', 'error', 'activity'],
    ['api error', { state: 'degraded', dns_health: 'api_failed' }, '', '请查看环境诊断。', 'error', 'activity'],
    ['cleanup pending', { state: 'degraded', dns_health: 'takeover_cleanup_pending' }, '', '重定向仍在，请检查后再停止核心。', 'error', 'activity'],
    ['vpn compat error', { state: 'degraded', dns_health: 'vpn_compat_error' }, '', '请查看运行日志与环境诊断。', 'error', 'activity'],
    ['takeover settings unreadable', { state: 'degraded', dns_health: 'takeover_unknown' }, '', '请查看环境诊断。', 'error', 'activity'],
    ['redirect failed', { state: 'degraded', dns_takeover: 'on', dns_redirect: '0' }, '', '请在环境诊断中检查重定向。', 'error', 'activity'],
    ['service degraded', { state: 'degraded' }, '', '请检查监听端口和接管状态。', 'error', 'activity'],
    ['diagnostic unknown', { state: 'degraded', dns_health: 'takeover_state_unknown', dns_redirect: 'unknown' }, '', '请在环境诊断中检查防火墙规则。', 'error', 'activity'],
    ['vpn bypass', { state: 'bypassed', dns_core_running: '1', dns_health: 'vpn_paused', vpn_compat_state: 'netproxy_tun', dns_takeover: 'on', dns_redirect: '0' }, '', 'NetProxy（TUN） 已连接，停止并稳定约 15 秒后按设置恢复。', 'bypass', 'globe'],
    ['vpn state unknown', { state: 'bypassed', dns_health: 'vpn_state_unknown' }, '', '已临时旁路 DNS 接管。', 'bypass', 'globe'],
    ['vpn resume wait', { state: 'degraded', dns_health: 'vpn_resume_wait' }, '', '代理停止并稳定约 15 秒后恢复。', 'bypass', 'globe'],
    ['healthy', { state: 'active', dns_core_running: '1', dns_listener: '1', dns_takeover: 'on', dns_redirect: '1', filtering_enabled: 'true' }, '', '广告过滤和系统 DNS 接管均已启用。', 'active', 'shield'],
  ]) {
    h.state.status = status;
    h.state.error = error;
    const summary = h.summaryText();
    const markup = h.homePage();
    assert.equal(summary[1], subtitle, name);
    assert.equal(summary[2], tone, name);
    assert.match(markup, new RegExp(`class="panel hero" data-tone="${tone}"`), name);
    assert.match(markup, new RegExp(`class="hero-symbol" data-kind="${kind}"`), name);
  }
});

test('vpn resume_wait with a stopped watchdog prompts a reboot instead of a recovery countdown', () => {
  const h = harness();
  h.state.page = 'home';
  h.state.status = {
    state: 'bypassed', dns_core_running: '1', dns_listener: '1', dns_health: 'vpn_resume_wait',
    dns_takeover: 'on', dns_redirect: '0', watchdog_running: '0',
  };
  const summary = h.summaryText();
  assert.equal(summary[0], '需重启手机以恢复接管');
  assert.match(summary[1], /模块更新后守护进程未运行/);
  assert.equal(summary[2], 'bypass');
  const markup = h.homePage();
  assert.match(markup, /需重启手机以恢复接管/);
  assert.match(markup, /模块更新后守护进程未运行/);
  assert.match(markup, /data-hero-badge>需重启<\/span>/);
  assert.doesNotMatch(markup, /15 秒后恢复/);
  assert.doesNotMatch(summary.join(' '), /15 秒后恢复/);
  h.syncStatusView();
  assert.equal(h.heroBadge.textContent, '需重启');
  assert.equal(h.heroTitle.textContent, '需重启手机以恢复接管');
  assert.match(h.heroDescription.textContent, /模块更新后守护进程未运行/);
});

test('vpn resume_wait keeps the original recovery copy when the watchdog runs or is unknown', () => {
  for (const status of [
    { state: 'bypassed', dns_core_running: '1', dns_listener: '1', dns_health: 'vpn_resume_wait',
      dns_takeover: 'on', dns_redirect: '0', watchdog_running: '1' },
    { state: 'bypassed', dns_core_running: '1', dns_listener: '1', dns_health: 'vpn_resume_wait',
      dns_takeover: 'on', dns_redirect: '0' },
  ]) {
    const h = harness();
    h.state.page = 'home';
    h.state.status = status;
    const summary = h.summaryText();
    assert.equal(summary[0], '正在等待恢复接管');
    assert.match(summary[1], /15 秒后恢复/);
    assert.equal(summary[2], 'bypass');
    const markup = h.homePage();
    assert.match(markup, /data-hero-badge>旁路暂停中<\/span>/);
    assert.doesNotMatch(markup, /需重启/);
    h.syncStatusView();
    assert.equal(h.heroBadge.textContent, '旁路暂停中');
    assert.equal(h.heroTitle.textContent, '正在等待恢复接管');
    assert.match(h.heroDescription.textContent, /15 秒后恢复/);
  }
});

test('live hero follows manual off, real VPN bypass, and recovery without losing the description', () => {
  const h = harness();
  h.state.page = 'home';
  h.state.status = { state: 'bypassed', dns_core_running: '1', dns_listener: '1', dns_takeover: 'off', dns_redirect: '0' };
  h.syncStatusView();
  assert.equal(h.hero.dataset.tone, 'off');
  assert.equal(h.heroSymbol.dataset.kind, 'power');
  assert.equal(h.heroDescription.textContent, 'DNS 核心仍在运行。');

  h.state.status = { state: 'bypassed', dns_core_running: '1', dns_listener: '1', dns_health: 'vpn_paused', dns_takeover: 'on', dns_redirect: '0' };
  h.syncStatusView();
  assert.equal(h.hero.dataset.tone, 'bypass');
  assert.equal(h.heroSymbol.dataset.kind, 'globe');

  h.state.status = { state: 'active', dns_core_running: '1', dns_listener: '1', dns_takeover: 'on', dns_redirect: '1', filtering_enabled: 'true' };
  h.syncStatusView();
  assert.equal(h.hero.dataset.tone, 'active');
  assert.equal(h.heroSymbol.dataset.kind, 'shield');
  assert.equal(h.heroDescription.hidden, false);

  h.state.status = null;
  h.syncStatusView();
  assert.equal(h.hero.dataset.tone, 'pending');
  assert.equal(h.heroSymbol.dataset.kind, 'info');

  h.state.error = 'backend offline';
  h.syncStatusView();
  assert.equal(h.hero.dataset.tone, 'error');
  assert.equal(h.heroSymbol.dataset.kind, 'activity');
  assert.equal(h.heroDescription.textContent, '请检查管理器的 Root WebUI 连接。');
});

test('listener and firewall failures are not presented as intentional bypass', () => {
  const h = harness();
  h.state.status = { state: 'degraded', dns_core_running: '1', dns_listener: '0', dns_health: 'listener_failed', dns_takeover: 'off', dns_redirect: '0' };
  assert.match(h.summaryText()[0], /监听异常/);
  h.state.status = { state: 'degraded', dns_core_running: '1', dns_listener: '1', dns_health: 'takeover_failed', dns_takeover: 'on', dns_redirect: '0' };
  assert.match(h.summaryText()[0], /接管未成功/);
});

test('home hero always labels the filtering switch visibly across protection combinations', () => {
  const h = harness();
  for (const status of [
    { state: 'active', dns_core_running: '1', dns_listener: '1', dns_takeover: 'on', dns_redirect: '1', filtering_enabled: 'true' },
    { state: 'degraded', dns_core_running: '1', dns_listener: '1', dns_takeover: 'off', dns_redirect: '0', filtering_enabled: 'true' },
    { state: 'bypassed', dns_core_running: '1', dns_listener: '1', dns_health: 'vpn_paused', dns_takeover: 'on', dns_redirect: '0', filtering_enabled: 'true' },
  ]) {
    h.state.status = status;
    const html = h.homePage();
    assert.match(html, /class="hero-switch-label"[^>]*>广告过滤<\/span>/);
    assert.match(html, /data-toggle="filtering" checked/);
  }
});

test('syncStatusView keeps the topbar connection dot in sync across loading, connected, error, and recovery', () => {
  const h = harness();
  const makeIndicator = () => {
    const dot = { className: 'dot loading' };
    const label = { textContent: '读取中', hidden: false };
    const classes = new Set(['conn-state', 'loading']);
    const el = {
      classList: { toggle: (name, on) => on ? classes.add(name) : classes.delete(name) },
      querySelector: sel => sel === '.dot' ? dot : sel === '[data-conn-label]' ? label : null,
    };
    return { dot, label, classes, el };
  };
  const indicators = [makeIndicator(), makeIndicator()];
  const prevQuery = h.context.document.querySelector;
  h.context.document.querySelector = sel => sel === '#app .app' ? {} : prevQuery.call(h.context.document, sel);
  h.context.document.querySelectorAll = sel => sel === '[data-conn-state]' ? indicators.map(item => item.el)
    : sel === '#page-content [data-service-status] .rowitem' ? h.serviceRows : h.controls;

  // Initial loading state stays neutral rather than flashing a yellow warning.
  h.state.status = null;
  h.state.error = '';
  h.syncStatusView();
  for (const item of indicators) {
    assert.equal(item.dot.className, 'dot loading');
    assert.equal(item.label.textContent, '读取中');
    assert.equal(item.label.hidden, false);
    assert.equal(item.classes.has('loading'), true);
    assert.equal(item.classes.has('warn'), false);
    assert.equal(item.classes.has('connected'), false);
  }

  h.state.status = { state: 'active' };
  h.state.error = '';
  h.syncStatusView();
  for (const item of indicators) {
    assert.equal(item.dot.className, 'dot on');
    assert.equal(item.label.textContent, '');
    assert.equal(item.label.hidden, true, 'connected state shows only the green dot');
    assert.equal(item.classes.has('connected'), true);
    assert.equal(item.classes.has('loading'), false);
    assert.equal(item.classes.has('warn'), false);
  }

  h.state.error = 'disconnected';
  h.syncStatusView();
  for (const item of indicators) {
    assert.equal(item.dot.className, 'dot warn');
    assert.equal(item.label.textContent, '连接异常');
    assert.equal(item.label.hidden, false);
    assert.equal(item.classes.has('connected'), false);
    assert.equal(item.classes.has('warn'), true);
    assert.equal(item.classes.has('loading'), false);
  }

  h.state.error = '';
  h.syncStatusView();
  for (const item of indicators) {
    assert.equal(item.dot.className, 'dot on');
    assert.equal(item.label.textContent, '');
    assert.equal(item.label.hidden, true);
  }
});

test('home service status rows refresh after the initial unknown render', () => {
  const h = harness();
  h.state.status = { state: 'active', dns_core_running: '1', dns_listener: '1', dns_health: 'active', dns_takeover: 'on', dns_redirect: '1' };
  h.syncStatusView();
  assert.equal(h.serviceRows[0].tag.textContent, '运行中');
  assert.equal(h.serviceRows[1].tag.textContent, '重定向已应用');
  assert.equal(h.serviceRows[0].tag.classes.has('accent'), true);
  assert.equal(h.serviceRows[1].tag.classes.has('accent'), true);
  h.state.status = { state: 'bypassed', dns_core_running: '1', dns_listener: '1', dns_health: 'vpn_paused', dns_takeover: 'on', dns_redirect: '0' };
  h.syncStatusView();
  assert.equal(h.serviceRows[1].tag.textContent, 'VPN 下暂停');
  assert.equal(h.serviceRows[1].tag.classes.has('accent'), false);
  h.state.status.vpn_compat_state = 'netproxy_ebpf';
  h.syncStatusView();
  assert.equal(h.serviceRows[1].tag.textContent, 'NetProxy 下暂停');
});

test('VPN compatibility is enabled by default and explains whole-device bypass and restore behavior', () => {
  const h = harness();
  h.state.status = { vpn_compat: 'on', dns_takeover: 'on' };
  const markup = h.managePage();
  assert.match(markup, /VPN\/TUN 自动兼容/);
  assert.match(markup, /VPN\/TUN 自动兼容默认开启/);
  assert.match(markup, /NetProxy TUN 或非 Direct 模式的 NetProxy eBPF 会旁路本模块的整机 DNS 接管/);
  assert.match(markup, /IPv6 DNS 接管\/阻断/);
  assert.match(markup, /即使代理仍在运行/);
  assert.match(markup, /data-toggle="vpn-compat" checked/);
});

test('settings expose complete backup actions and clearly warn before reset', () => {
  const h = harness();
  assert.match(h.managePage(), /data-action="backup-open"/);
  assert.doesNotMatch(h.managePage(), /id="backup-filename"/, 'restore form stays inside the sub-page');
  h.state.backupOpen = true;
  const markup = h.managePage();
  assert.match(markup, /data-action="backup-export"/);
  assert.match(markup, /id="backup-filename"/);
  assert.match(markup, /data-action="backup-restore"/);
  assert.match(markup, /账号和 AI 密钥/);
  assert.match(markup, /只恢复你信任来源的备份文件/);
  assert.match(markup, /AdBlock-Pro-config-20261129-123456\.tar\.gz/);
  assert.match(markup, /AdBlock-Pro-config-YYYYMMDD-HHMMSS\[-PID\]\.tar\.gz/);
  assert.match(markup, /可选的 1–10 位数字/);
  assert.match(markup, /恢复默认设置不会自动备份/);
  assert.match(source, /--backup-export/);
  assert.match(source, /--backup-restore/);
  assert.match(source, /AdBlock-Pro-config-\\d\{8\}-\\d\{6\}\(\?:-\\d\{1,10\}\)\?/);
  assert.match(source, /shellArg\(argument\)/);
  const filenamePattern = /^AdBlock-Pro-config-\d{8}-\d{6}(?:-\d{1,10})?\.tar\.gz$/;
  assert.equal(filenamePattern.test('AdBlock-Pro-config-20261129-123456.tar.gz'), true);
  assert.equal(filenamePattern.test('AdBlock-Pro-config-20261129-123456-1234567890.tar.gz'), true);
  assert.equal(filenamePattern.test('AdBlock-Pro-config-20261129-123456-12345678901.tar.gz'), false);
  assert.equal(filenamePattern.test('AdBlock-Pro-config-20261129-123456-x.tar.gz'), false);
});

for (const takeover of ['on', 'off']) test(`unknown firewall state is not displayed as absent or bypassed: ${takeover}`, () => {
  const h = harness();
  h.state.status = { state: 'degraded', dns_core_running: '1', dns_listener: '1', dns_health: 'takeover_state_unknown', dns_takeover: takeover, dns_redirect: 'unknown' };
  assert.match(h.summaryText()[0], /接管状态未知/);
  assert.match(h.homePage(), /重定向状态未知/);
  assert.doesNotMatch(h.summaryText().join(' '), /已关闭系统接管|接管未成功/);
  h.syncStatusView();
  assert.equal(h.serviceRows[1].tag.textContent, '重定向状态未知');
  assert.equal(h.serviceRows[1].tag.classes.has('accent'), false);
});

test('simultaneous status reads share one native call', async () => {
  const h = harness();
  const a = h.refreshStatus(true), b = h.refreshStatus(true);
  assert.equal(h.pending.length, 1);
  h.pending.shift().resolve(status('active'));
  await Promise.all([a, b]);
  assert.equal(h.state.status.state, 'active');
});

test('stale status responses never overwrite fresh responses', async () => {
  const h = harness();
  const old = h.refreshStatus(true), fresh = h.refreshStatus(true, true);
  const a = h.pending.shift(), b = h.pending.shift();
  b.resolve(status('paused', 'light'));
  await fresh;
  a.resolve(status('active', 'strict'));
  await old;
  assert.equal(h.state.status.state, 'paused');
});

test('a stale source read cannot overwrite a newer read after cache invalidation', async () => {
  const h = harness();
  const first = h.loadSources();
  vm.runInContext('invalidateSources()', h.context);
  const second = h.loadSources();
  const a = h.pending.shift(), b = h.pending.shift();
  b.resolve(sources('latest-source'));
  await second;
  a.resolve(sources('stale-source'));
  await first;
  assert.equal(h.state.sources[0].url, 'latest-source');
});

test('source refresh retains existing rows until new results arrive', async () => {
  const h = harness();
  const first = h.loadSources();
  h.pending.shift().resolve(sources('original-source'));
  await first;
  vm.runInContext('invalidateSources()', h.context);
  const next = h.loadSources();
  assert.equal(h.state.sources[0].url, 'original-source');
  h.pending.shift().resolve(sources('updated-source'));
  await next;
  assert.equal(h.state.sources[0].url, 'updated-source');
});

test('a job keeps previously disabled controls disabled', () => {
  const h = harness();
  const permanent = { disabled: true, dataset: {} };
  const ordinary = { disabled: false, dataset: {} };
  h.controls.push(permanent, ordinary);
  h.setBusy(true);
  assert.equal(ordinary.disabled, true);
  h.setBusy(false);
  assert.equal(permanent.disabled, true);
  assert.equal(ordinary.disabled, false);
});

test('progress is retained in state for page changes', () => {
  const h = harness();
  h.progress('更新规则', '12 秒');
  assert.equal(h.state.progress.stage, '更新规则');
  assert.equal(h.state.progress.result, 'running');
});

test('task IDs stay unique even in the same millisecond', () => {
  const h = harness();
  const a = h.nextJobId(), b = h.nextJobId();
  assert.notEqual(a, b);
  assert.match(a, /^\d{1,20}$/);
  assert.match(b, /^\d{1,20}$/);
});

test('second asynchronous job is rejected before the first native call completes', async () => {
  const h = harness();
  const first = h.startJob('--diagnose');
  await assert.rejects(h.startJob('--update'), /已有后台任务/);
  assert.equal(h.pending.length, 1);
  h.pending.shift().resolve({ errno: 0, stdout: 'started' });
  await first;
  assert.equal(h.state.job.action, '--diagnose');
});


test('an older allowlist response cannot revert newer list contents', async () => {
  const h = harness();
  const older = h.loadList('whitelist');
  const newer = h.loadList('whitelist');
  const first = h.pending.shift();
  const second = h.pending.shift();
  second.resolve({ errno: 0, stdout: 'new.example.com\n' });
  await newer;
  first.resolve({ errno: 0, stdout: 'old.example.com\n' });
  await older;
  assert.deepEqual(Array.from(h.state.lists.whitelist), ['new.example.com']);
});

test('failed status refresh must not present stale data as connected', async () => {
  const h = harness();
  const ok = h.refreshStatus(true);
  h.pending.shift().resolve(status('active'));
  await ok;
  const failed = h.refreshStatus(true, true);
  h.pending.shift().resolve({ errno: 1, stdout: '', stderr: 'backend offline' });
  await failed;
  assert.match(h.state.error, /backend offline/);
  assert.match(h.summaryText()[0], /暂不可用/);
});


test('late invalidated source refresh does not replace current rows', async () => {
  const h = harness();
  const older = h.loadSources();
  vm.runInContext('invalidateSources()', h.context);
  const newer = h.loadSources();
  const first = h.pending.shift(), second = h.pending.shift();
  second.resolve(sources('current-source')); await newer;
  first.resolve(sources('outdated-source')); await older;
  assert.equal(h.state.sources[0].url, 'current-source');
});

test('recently loaded source list avoids another native call', async () => {
  const h = harness();
  const first = h.loadSources();
  assert.equal(h.pending.length, 1);
  h.pending.shift().resolve(sources('fresh-profile'));
  await first;
  const again = h.loadSources();
  await again;
  assert.equal(h.pending.length, 0);
  assert.equal(h.state.sources[0].url, 'fresh-profile');
});

test('mutating rule sources invalidates cached list on next load', async () => {
  const h = harness();
  const first = h.loadSources();
  h.pending.shift().resolve(sources('before'));
  await first;
  vm.runInContext('invalidateSources()', h.context);
  const changed = h.loadSources();
  assert.equal(h.pending.length, 1);
  h.pending.shift().resolve(sources('after'));
  await changed;
  assert.equal(h.state.sources[0].url, 'after');
});

test('expired rule source cache schedules a new Shell request', async () => {
  const h = harness();
  const first = h.loadSources();
  h.pending.shift().resolve(sources('before'));
  await first;
  vm.runInContext("sourceCacheTime.set('all', Date.now()-SOURCE_CACHE_MS-1)", h.context);
  const expired = h.loadSources();
  assert.equal(h.pending.length, 1);
  h.pending.shift().resolve(sources('after'));
  await expired;
  assert.equal(h.state.sources[0].url, 'after');
});


test('two concurrent reads of the source list share one native Shell operation', async () => {
  const h = harness();
  const a = h.loadSources();
  const b = h.loadSources();
  assert.equal(h.pending.length, 1);
  h.pending.shift().resolve(sources('deduplicated'));
  await Promise.all([a, b]);
  assert.equal(h.state.sources[0].url, 'deduplicated');
});

test('recent personal lists are reused but a mutation forces a backend refresh', async () => {
  const h = harness();
  const first = h.loadList('blacklist');
  assert.equal(h.pending.length, 1);
  h.pending.shift().resolve({ errno: 0, stdout: 'first.example.com\n' });
  await first;
  await h.loadList('blacklist');
  assert.equal(h.pending.length, 0, 'cached list requires no native command');
  const forced = h.loadList('blacklist', true);
  assert.equal(h.pending.length, 1, 'explicit refresh bypasses cache');
  h.pending.shift().resolve({ errno: 0, stdout: 'changed.example.com\n' });
  await forced;
  assert.deepEqual(Array.from(h.state.lists.blacklist), ['changed.example.com']);
});


test('a source mutation invalidates an in-flight read and shares the fresh result', async () => {
  const h = harness();
  const old = h.loadSources();
  vm.runInContext('invalidateSources()', h.context);
  const fresh = h.loadSources();
  const pending = h.pending.shift(), latest = h.pending.shift();
  latest.resolve(sources('fresh-source')); await fresh;
  pending.resolve(sources('old-source')); await old;
  assert.equal(h.state.sources[0].url, 'fresh-source');
  assert.equal(h.state.sourceError, '');
});

for (const [code, page] of [[0, 'logs'], [1, 'rules']]) {
  test('task completion ' + code + ' refreshes recent cached logs immediately on ' + page, async () => {
    const h = harness();
    h.state.page = page;
    vm.runInContext('let logPaints = 0; renderLogList = () => { logPaints++; };', h.context);
    const initial = h.loadLogs();
    h.pending.shift().resolve({ errno: 0, stdout: 'old activity' });
    await initial;
    vm.runInContext('logPaints = 0', h.context);
    await h.loadLogs();
    assert.equal(h.pending.length, 0, 'normal navigation still reuses the fresh cache');

    h.state.job = { id: '1001', action: '--update' };
    h.setBusy(true);
    const completed = h.monitorJob('1001', '--update');
    h.timers.shift()();
    await new Promise(setImmediate);
    const poll = h.pending.shift();
    assert.match(poll.command, /poll 1001$/);
    poll.resolve({ errno: 0, stdout: 'latest task output\nJOB_DONE=' + code });
    await new Promise(setImmediate);

    const logReads = h.pending.filter(x => x.command.endsWith(' recent'));
    assert.equal(logReads.length, 1, 'completion bypasses TTL using exactly one fresh log query');
    const shared = h.loadLogs(true);
    assert.equal(h.pending.filter(x => x.command.endsWith(' recent')).length, 1, 'concurrent refresh shares the in-flight query');
    for (const req of h.pending.splice(0)) {
      if (req.command.endsWith(' recent')) req.resolve({ errno: 0, stdout: 'new completed task' });
      else if (req.command.includes('list-sources')) req.resolve({ errno: 0, stdout: 'mode\tbalanced\n' });
      else req.resolve(status('active'));
    }
    assert.equal(await completed, code);
    await shared;
    assert.deepEqual(Array.from(h.state.logs), ['new completed task']);
    assert.equal(h.state.job, null);
    assert.equal(h.state.busy, false);
    assert.equal(vm.runInContext('logPaints', h.context), page === 'logs' ? 1 : 0, 'paint only the visible log page once');
    await h.loadLogs();
    assert.equal(h.pending.length, 0, 'completed logs are reused without another Shell request');
  });
}

test('completion waits out a pre-completion log read then shares one fresh read without stale paint', async () => {
  const h = harness();
  h.state.page = 'logs';
  h.state.logsLoaded = true;
  h.state.logsLoadedAt = Date.now();
  h.state.logs = ['cached activity'];
  vm.runInContext('let logPaints = 0; renderLogList = () => { logPaints++; };', h.context);
  const older = h.loadLogs(true);
  const oldRead = h.pending.shift();
  const completed = h.monitorJob('1002', '--diagnose');
  h.timers.shift()();
  await new Promise(setImmediate);
  h.pending.shift().resolve({ errno: 0, stdout: 'diagnosis ready\nJOB_DONE=0' });
  await new Promise(setImmediate);
  const shared = h.loadLogs(true);
  oldRead.resolve({ errno: 0, stdout: 'snapshot from before completion' });
  await older;
  await new Promise(setImmediate);
  assert.deepEqual(Array.from(h.state.logs), ['cached activity'], 'discard results taken before the completed task');
  assert.equal(vm.runInContext('logPaints', h.context), 0, 'do not paint the invalidated response');
  const fresh = h.pending.filter(x => x.command.endsWith(' recent'));
  assert.equal(fresh.length, 1, 'completion and concurrent refresh share one post-completion read');
  fresh[0].resolve({ errno: 0, stdout: 'new completed diagnosis' });
  h.pending.find(x => x !== fresh[0]).resolve(status('active'));
  h.pending.length = 0;
  assert.equal(await completed, 0);
  await shared;
  assert.deepEqual(Array.from(h.state.logs), ['new completed diagnosis']);
  assert.equal(vm.runInContext('logPaints', h.context), 1);
});

test('clear bumps log generation so an earlier in-flight recent read cannot restore cleared logs', async () => {
  const h = harness();
  h.state.page = 'logs';
  h.state.logsLoaded = true;
  h.state.logsLoadedAt = Date.now();
  h.state.logs = ['1796500000000\tsuccess\t--update\t\told'];
  vm.runInContext('let logPaints = 0; renderLogList = () => { logPaints++; };', h.context);

  const staleRead = h.loadLogs(true);
  const staleExec = h.pending.shift();
  vm.runInContext('logsGeneration += 1; state.logsLoadedAt = 0; lastLogsStdout = null;', h.context);
  const postClearRead = h.loadLogs(true);
  staleExec.resolve({ errno: 0, stdout: '1796500000000\tsuccess\t--update\t\tstale' });
  await staleRead;
  assert.deepEqual(Array.from(h.state.logs), ['1796500000000\tsuccess\t--update\t\told'], 'stale pre-clear snapshot is ignored');

  const freshExec = h.pending.find(x => x.command.endsWith(' recent'));
  assert.ok(freshExec, 'post-clear read issues a fresh recent query');
  freshExec.resolve({ errno: 0, stdout: '' });
  await postClearRead;
  assert.deepEqual(Array.from(h.state.logs), []);
  assert.equal(vm.runInContext('logPaints', h.context), 1);
});

test('overview cards show the cumulative query label and a single-line sampled PSS subtitle', () => {
  const h = harness();
  h.state.status = { state: 'active', dns_stats_json: { num_dns_queries: 1000, num_blocked_filtering: 123 } };
  let html = h.homePage();
  assert.match(html, /data-query-foot>本周累计 DNS 解析请求</);
  const css = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  assert.match(css, /\.metric\{[^}]*display:flex;flex-direction:column/);
  assert.match(css, /\.metric-foot\{[^}]*margin-top:auto/);
  h.state.status = { state: 'active', dns_stats_json: { num_dns_queries: 0, num_blocked_filtering: 0 } };
  assert.match(h.homePage(), /data-query-foot>等待查询统计</);
  h.state.status = { dns_rss_kb: '32768', dns_pss_kb: '25484', dns_mem_source: 'rollup_sample', dns_mem_sampled_at: '1791691200' };
  html = h.homePage();
  assert.match(html, /data-memory-foot>PSS 24\.9 MB · \d\d:\d\d 采样</);
  assert.doesNotMatch(html, /诊断采样/);
});

test('settings reorganizes into five cohesive groups without duplicate maintenance entries', () => {
  const h = harness();
  const html = h.managePage();
  for (const title of ['运行与接管', 'DNS 与分流', '外观与个性化', '维护与工具', '关于']) {
    assert.match(html, new RegExp(`class="section-title group-title">${title}<`), title);
  }
  assert.doesNotMatch(html, /运行维护|更多工具|配置备份与恢复|DNS 引擎策略/);
  assert.doesNotMatch(html, /data-nav="logs"/, 'the duplicate 运行日志 entry is gone');
  assert.match(html, /data-action="backup-open"/);
  assert.match(html, /data-action="dns-policy-open"/);
  assert.match(html, /<\/section>\s*<div id="diag-section"><section>/, 'diagnostics is a settings-stack sibling');
  assert.match(html, /<\/div>\s*<section>\s*<h2 class="section-title group-title">维护与工具<\/h2>/, 'maintenance stays the following group');
});

test('settings subpages and mixed Miuix rows keep their spacing and separators', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  const appCss = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');
  assert.match(style, /:root\[data-ui-style="miuix"\] :is\(\.m3-group,\.rows,\.action-list\)>:is\(\.m3-row,\.rowitem,\.action-row\)\+:is\(\.m3-row,\.rowitem,\.action-row\)\{border-top:1px solid var\(--outline-variant\)\}/);
  assert.match(style, /\.settings-subpage\{margin-top:var\(--space-3\)\}/);
  assert.match(appCss, /\.settings-editor\{margin-top:var\(--space-3\)\}/);
  assert.match(appCss, /\.dns-policy-page\{display:grid;gap:\.5rem;margin-top:var\(--space-3\)\}/);
  assert.match(appCss, /#dns-settings-panel>\.panel,#ai-settings-panel>\.panel\{margin-top:var\(--space-3\)\}/);
  assert.match(appCss, /\.settings-stack :is\(#trusted-wifi-panel,#dns-settings-panel,#ai-settings-panel,#app-filter-panel,#dns-policy-panel,#backup-panel\):empty\{display:none\}/);
  assert.doesNotMatch(appCss, /\.settings-stack>:is\(/);
});

test('select fields use the themed custom chevron instead of the native arrow', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  const appCss = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');
  assert.match(style, /select\.field\{appearance:none;-webkit-appearance:none;cursor:pointer;padding-right:2\.5rem;background-image:url\("data:image\/svg\+xml/);
  assert.match(style, /stroke='%23645F6C'[^"]*"\);background-position:right 14px center;background-size:16px 16px;background-repeat:no-repeat\}/);
  assert.match(style, /:root\[data-theme="dark"\] select\.field\{background-image:url\("data:image\/svg\+xml[^\n]*stroke='%23CAC4D0'/);
  assert.match(style, /@media \(prefers-color-scheme: dark\)\{\s*:root:not\(\[data-theme="light"\]\) select\.field\{background-image:url\("data:image\/svg\+xml/);
  assert.match(style, /:root\[data-ui-style="miuix"\] \.field\{[^}]*background-color:var\(--surface-high\)/);
  assert.doesNotMatch(style, /:root\[data-ui-style="miuix"\] \.field\{[^}]*background:var\(--surface-high\)/);
  assert.match(appCss, /\.observation-card \.field\{background-color:var\(--surface\);border:0\}/);
  assert.match(appCss, /:root\[data-ui-style="miuix"\] \.observation-card \.field\{background-color:var\(--surface\)\}/);
  assert.match(appCss, /#subscription-add-host:empty,#rules-more-host:empty\{display:none\}/);
});

test('expandable action rows rotate their chevron and renderers sync aria-expanded', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8');
  assert.match(style, /\.action-row>svg:last-child\{[^}]*transition:transform var\(--motion-fast\) var\(--motion-ease\)/);
  assert.match(style, /\.action-row\[aria-expanded="true"\]>svg:last-child\{transform:rotate\(90deg\)\}/);
  assert.match(source, /function renderDNSSettings\(\)[\s\S]*?setAttribute\('aria-expanded', String\(state\.dnsOpen\)\)/);
  assert.match(source, /function renderAISettings\(\)[\s\S]*?setAttribute\('aria-expanded', String\(state\.aiSettingsOpen\)\)/);
  assert.match(source, /function renderDNSPolicy\(\)[\s\S]*?setAttribute\('aria-expanded', String\(state\.dnsPolicyOpen\)\)/);
});

test('backup groups mix action rows and disclosure rows under the same separator rule', () => {
  const h = harness();
  h.state.backupOpen = true;
  const html = h.managePage();
  const backupStart = html.indexOf('id="backup-panel"');
  const groupStart = html.indexOf('<div class="action-list m3-group">', backupStart);
  const groupEnd = html.indexOf('</section>', groupStart);
  const group = html.slice(groupStart, groupEnd);
  assert.match(group, /data-action="backup-export"/);
  assert.match(group, /class="m3-row group-disclosure"/);
});

test('domain check resolves filter_list_id to matched subscription names', () => {
  const h = harness();
  h.state.status = {
    dns_filter_json: {
      filters: [
        { id: 42, name: 'AdList <Core>', url: 'https://lists.example/ads.txt', enabled: true },
        { id: 1791638913, name: 'AdBlock Pro Personal Rules', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-user-rules.txt', enabled: true },
      ],
      whitelist_filters: [
        { id: 77, name: 'Manual Allow', url: 'https://lists.example/allow.txt', enabled: true },
      ],
    },
  };
  h.state.domainCheck = { domain: 'ads.example', data: { reason: 'FilteredBlackList', rules: [{ filter_list_id: 42, text: '||ads.example^' }] } };
  const blocked = h.domainCheckMarkup();
  assert.match(blocked, /来源：AdList &lt;Core&gt;/);
  assert.doesNotMatch(blocked, /<Core>|过滤器 ID：42/);

  h.state.domainCheck = { domain: 'allow.example', data: { reason: 'NotFilteredWhiteList', rules: [{ filter_list_id: 77, text: '@@||allow.example^' }] } };
  assert.match(h.domainCheckMarkup(), /来源：Manual Allow/);

  h.state.domainCheck = { domain: 'ads.example', data: { reason: 'FilteredBlackList', rules: [{ filter_list_id: 1791638913, text: '||ads.example^' }] } };
  assert.match(h.domainCheckMarkup(), /过滤器 ID：1791638913/);
  assert.doesNotMatch(h.domainCheckMarkup(), /来源：AdBlock Pro Personal Rules/);
});

test('domain check safely falls back to filter ID when no subscription name matches', () => {
  const h = harness();
  h.state.status = { dns_filter_json: { filters: [{ id: 5, name: '   ', url: 'https://lists.example/empty.txt', enabled: true }], whitelist_filters: [] } };
  for (const [id, expected] of [[123, '过滤器 ID：123'], [0, '过滤器 ID：0'], [5, '过滤器 ID：5']]) {
    h.state.domainCheck = { domain: 'ads.example', data: { reason: 'FilteredBlackList', rules: [{ filter_list_id: id, text: '||ads.example^' }] } };
    const html = h.domainCheckMarkup();
    assert.match(html, new RegExp(expected));
    assert.doesNotMatch(html, /来源：/);
  }
});

test('unfiltered domain check offers quick personal block with busy, stale and filtered guards', async () => {
  const h = harness();
  h.state.domainCheck = { domain: 'ads.example', data: { reason: 'NotFilteredNotFound' } };
  const html = h.domainCheckMarkup();
  assert.match(html, /加入个人拦截名单/);
  assert.match(html, /data-action="observe-add"[^>]*data-domain="ads\.example"/);
  assert.doesNotMatch(html, /data-action="observe-add"[^>]*disabled/);

  h.state.busy = true;
  assert.match(h.domainCheckMarkup(), /data-action="observe-add"[^>]*disabled/);
  h.state.busy = false;

  h.state.domainCheck = { domain: 'ads.example', stale: true, data: { reason: 'NotFilteredNotFound' } };
  assert.doesNotMatch(h.domainCheckMarkup(), /data-action="observe-add"|加入个人拦截名单/);

  h.state.domainCheck = { domain: 'ads.example', data: { reason: 'FilteredBlackList' } };
  assert.doesNotMatch(h.domainCheckMarkup(), /data-action="observe-add"|加入个人拦截名单/);

  h.state.domainCheck = { domain: 'ads.example', data: { reason: 'NotFilteredNotFound' } };
  vm.runInContext(`
    __blockCalls = []; __confirm = null;
    confirm = (title, message, label, onYes) => { __confirm = { title, message, label }; onYes(); };
    savePersonalDomain = async (action, domain, kind) => { __blockCalls.push([action, domain, kind]); };
  `, h.context);
  const button = { dataset: { action: 'observe-add', domain: 'ads.example' } };
  await h.handlers.click({ target: { closest: selector => (selector === '[data-action], [data-filter]' ? button : null) } });
  await new Promise(setImmediate);
  assert.equal(vm.runInContext('__blockCalls.length', h.context), 1);
  assert.deepEqual(Array.from(vm.runInContext('__blockCalls[0]', h.context)), ['add-blacklist', 'ads.example', 'blacklist']);
  assert.match(vm.runInContext('__confirm.message', h.context), /ads\.example/);
});

test('maintenance tools no longer offer a manual stats reset', () => {
  // 5a8cd39 removed the entry on request: the weekly counters roll over on the
  // ISO week, so a manual reset only invited accidental data loss. The shell
  // command keeps working for CLI users; the WebUI entry and handler must not
  // come back by accident.
  const h = harness();
  const html = h.managePage();
  assert.doesNotMatch(html, /data-action="stats-reset"/);
  assert.doesNotMatch(html, /重置统计数据/);
  assert.equal(vm.runInContext('typeof resetStats', h.context), 'undefined', 'the dead handler is gone');
});

test('stale pending job marker clears the resumed lock and storage', async () => {
  const h = harness();
  h.context.setTimeout = callback => setImmediate(callback);
  vm.runInContext(`
    state.job = {id:'123', action:'--update'};
    localStorage.setItem('abp-pending-job', '123:--update');
    syncStatusView = () => {};
    refreshStatus = async () => {};
    loadLogs = async () => {};
  `, h.context);
  const completed = h.monitorJob('123', '--update');
  await new Promise(setImmediate);
  h.pending.shift().resolve({errno:0, stdout:'partial output\nJOB_INVALID=worker-exited'});
  assert.equal(await completed, -1);
  assert.equal(h.state.busy, false);
  assert.equal(h.state.job, null);
  assert.equal(vm.runInContext('localStorage.getItem("abp-pending-job")', h.context), null);
});

test('poll disconnection keeps the pending lock and resumes after an explicit re-check', async () => {
  const h = harness();
  h.context.setTimeout = callback => setImmediate(callback);
  vm.runInContext(`
    state.job = {id:'126', action:'--update'};
    localStorage.setItem('abp-pending-job', '126:--update');
    setBusy(true);
    syncStatusView = () => {};
    refreshStatus = async () => {};
    loadLogs = async () => {};
  `, h.context);
  const completed = h.monitorJob('126', '--update');
  for (let i = 0; i < 5; i++) {
    for (let tick = 0; tick < 5 && !h.pending.length; tick++) await new Promise(setImmediate);
    assert.ok(h.pending.length, 'poll request ' + (i + 1) + ' was issued');
    h.pending.shift().resolve({errno:1, stdout:''});
  }
  for (let tick = 0; tick < 10 && !h.state.jobStalled; tick++) await new Promise(setImmediate);
  assert.equal(h.state.jobStalled, true, 'disconnect pauses polling instead of abandoning');
  assert.equal(h.state.job?.id, '126');
  assert.equal(h.state.busy, true, 'the UI stays locked while the job may still run');
  assert.equal(vm.runInContext('localStorage.getItem("abp-pending-job")', h.context), '126:--update');
  assert.match(vm.runInContext('document.querySelector("#toast").textContent', h.context), /与后台通信暂时中断，原任务可能仍在运行/);
  assert.match(h.jobBannerMarkup(), /与后台通信暂时中断，原任务可能仍在运行/);
  assert.match(h.jobBannerMarkup(), /重新检查状态/);
  assert.match(h.jobBannerMarkup(), /放弃等待并解锁/);
  await new Promise(setImmediate);
  assert.equal(h.pending.length, 0, 'no automatic poll is sent while disconnected');
  assert.equal(h.retryPendingJob(), true);
  for (let tick = 0; tick < 10 && !h.pending.length; tick++) await new Promise(setImmediate);
  assert.ok(h.pending.length, 're-checking resumes polling the same job');
  const poll = h.pending.shift();
  assert.match(poll.command, /poll 126$/);
  poll.resolve({errno:0, stdout:'finished\nJOB_DONE=0'});
  await new Promise(setImmediate);
  for (const item of h.pending.splice(0)) item.resolve(item.command.endsWith(' recent') ? {errno:0, stdout:''} : status('active'));
  assert.equal(await completed, 0);
  assert.equal(h.state.busy, false);
  assert.equal(h.state.jobStalled, false);
  assert.equal(h.state.job, null);
  assert.equal(vm.runInContext('localStorage.getItem("abp-pending-job")', h.context), null);
});

test('explicit force unlock clears the pending marker and points at the logs', async () => {
  const h = harness();
  h.context.setTimeout = callback => setImmediate(callback);
  vm.runInContext(`
    state.job = {id:'127', action:'--apply-personal'};
    localStorage.setItem('abp-pending-job', '127:--apply-personal');
    setBusy(true);
    syncStatusView = () => {};
    refreshStatus = async () => {};
    loadLogs = async () => {};
  `, h.context);
  const completed = h.monitorJob('127', '--apply-personal');
  for (let i = 0; i < 5; i++) {
    for (let tick = 0; tick < 5 && !h.pending.length; tick++) await new Promise(setImmediate);
    assert.ok(h.pending.length, 'poll request ' + (i + 1) + ' was issued');
    h.pending.shift().resolve({errno:1, stdout:''});
  }
  for (let tick = 0; tick < 10 && !h.state.jobStalled; tick++) await new Promise(setImmediate);
  assert.equal(h.state.jobStalled, true);
  assert.equal(h.forceAbandonPendingJob(), true);
  assert.equal(await completed, -1);
  assert.equal(h.state.busy, false);
  assert.equal(h.state.job, null);
  assert.equal(h.state.jobStalled, false);
  assert.equal(vm.runInContext('localStorage.getItem("abp-pending-job")', h.context), null);
  assert.match(vm.runInContext('document.querySelector("#toast").textContent', h.context), /已解除锁定，请前往日志确认原任务是否仍在运行或已完成/);
});

test('monitor 10-minute timeout preserves pending lock until explicit re-check completes', async () => {
  const h = harness();
  h.context.setTimeout = callback => setImmediate(callback);
  let now = 1_000_000;
  h.context.__now = () => now;
  vm.runInContext(`
    Date.now = () => __now();
    state.job = {id:'125', action:'--apply-personal'};
    localStorage.setItem('abp-pending-job', '125:--apply-personal');
    setBusy(true);
    syncStatusView = () => {};
    refreshStatus = async () => {};
    loadLogs = async () => {};
  `, h.context);
  const completed = h.monitorJob('125', '--apply-personal');
  for (let tick = 0; tick < 5 && !h.pending.length; tick++) await new Promise(setImmediate);
  assert.ok(h.pending.length, 'initial poll was issued');
  now += 10 * 60 * 1000 + 1;
  h.pending.shift().resolve({errno:0, stdout:'still running\n'});
  for (let tick = 0; tick < 10 && !h.state.jobStalled; tick++) await new Promise(setImmediate);
  assert.equal(h.state.jobStalled, true);
  assert.equal(h.state.jobStallReason, 'timeout');
  assert.equal(h.state.busy, true, 'UI stays locked after 10-minute timeout');
  assert.equal(vm.runInContext('localStorage.getItem("abp-pending-job")', h.context), '125:--apply-personal');
  assert.match(h.jobBannerMarkup(), /等待已超过 10 分钟/);
  assert.match(h.jobBannerMarkup(), /重新检查状态/);
  assert.match(h.jobBannerMarkup(), /放弃等待并解锁/);
  await new Promise(setImmediate);
  assert.equal(h.pending.length, 0, 'no automatic poll is sent while stalled on timeout');
  assert.equal(h.retryPendingJob(), true);
  for (let tick = 0; tick < 10 && !h.pending.length; tick++) await new Promise(setImmediate);
  assert.ok(h.pending.length, 're-checking resets timer and resumes polling');
  const poll = h.pending.shift();
  assert.match(poll.command, /poll 125$/);
  poll.resolve({errno:0, stdout:'finished\nJOB_DONE=0'});
  await new Promise(setImmediate);
  for (const item of h.pending.splice(0)) item.resolve(item.command.endsWith(' recent') ? {errno:0, stdout:''} : status('active'));
  assert.equal(await completed, 0);
  assert.equal(h.state.busy, false);
  assert.equal(h.state.jobStalled, false);
  assert.equal(h.state.job, null);
  assert.equal(vm.runInContext('localStorage.getItem("abp-pending-job")', h.context), null);
});

function keyboardHarness() {
  const handlers = {};
  const viewportHandlers = {};
  const classes = new Set();
  const timers = new Map();
  let timerSeq = 0;
  const body = {
    classList: {
      add(name) { classes.add(name); },
      remove(name) { classes.delete(name); },
      contains(name) { return classes.has(name); },
      toggle(name, force) {
        const enabled = force === undefined ? !classes.has(name) : Boolean(force);
        if (enabled) classes.add(name); else classes.delete(name);
        return enabled;
      },
    },
  };
  const document = {
    documentElement: {},
    body,
    hidden: false,
    activeElement: body,
    addEventListener(type, handler) { (handlers[type] ||= []).push(handler); },
    querySelector() { return null; },
    querySelectorAll() { return []; },
  };
  const visualViewport = {
    height: 800,
    addEventListener(type, handler) { (viewportHandlers[type] ||= []).push(handler); },
  };
  const window = { innerHeight: 800, visualViewport };
  const storage = new Map();
  const context = vm.createContext({
    document,
    window,
    localStorage: {
      getItem(key) { return storage.get(key) ?? null; },
      setItem(key, value) { storage.set(key, String(value)); },
      removeItem(key) { storage.delete(key); },
    },
    requestAnimationFrame() { return 1; },
    cancelAnimationFrame() {},
    setTimeout(callback, delay) { const id = ++timerSeq; timers.set(id, { callback, delay }); return id; },
    clearTimeout(id) { timers.delete(id); },
    setInterval() {},
  });
  vm.runInContext(source, context);
  const fire = (type, event) => (handlers[type] || []).forEach(handler => handler(event));
  const resizeViewport = height => {
    visualViewport.height = height;
    (viewportHandlers.resize || []).forEach(handler => handler());
  };
  const flushTimers = () => {
    for (const [id, timer] of [...timers]) {
      timers.delete(id);
      timer.callback();
    }
  };
  return { context, document, body, classes, timers, fire, resizeViewport, flushTimers };
}

test('text inputs mark keyboard-open and non-text controls do not', () => {
  const h = keyboardHarness();
  const text = { tagName: 'INPUT', type: 'text' };
  const textarea = { tagName: 'TEXTAREA' };
  const checkbox = { tagName: 'INPUT', type: 'checkbox' };
  const button = { tagName: 'INPUT', type: 'button' };
  const editable = { tagName: 'DIV', getAttribute: name => name === 'contenteditable' ? 'true' : null, isContentEditable: true };
  const notEditable = { tagName: 'DIV', getAttribute: name => name === 'contenteditable' ? 'false' : null, isContentEditable: false };

  h.fire('focusin', { target: checkbox });
  assert.equal(h.classes.has('keyboard-open'), false, 'checkbox does not open keyboard');
  h.fire('focusin', { target: button });
  assert.equal(h.classes.has('keyboard-open'), false, 'button does not open keyboard');
  h.fire('focusin', { target: notEditable });
  assert.equal(h.classes.has('keyboard-open'), false, 'contenteditable=false is ignored');

  h.fire('focusin', { target: text });
  assert.equal(h.classes.has('keyboard-open'), true, 'text input sets keyboard-open');
  h.document.activeElement = h.body;
  h.fire('focusout', {});
  h.flushTimers();
  assert.equal(h.classes.has('keyboard-open'), false, 'blur removes keyboard-open after debounce');

  h.fire('focusin', { target: textarea });
  assert.equal(h.classes.has('keyboard-open'), true, 'textarea sets keyboard-open');
  h.document.activeElement = h.body;
  h.fire('focusout', {});
  h.flushTimers();
  assert.equal(h.classes.has('keyboard-open'), false);

  h.fire('focusin', { target: editable });
  assert.equal(h.classes.has('keyboard-open'), true, 'contenteditable sets keyboard-open');
});

test('switching directly between text inputs keeps keyboard-open through the debounce', () => {
  const h = keyboardHarness();
  const first = { tagName: 'INPUT', type: 'search' };
  const second = { tagName: 'INPUT', type: 'email' };
  h.fire('focusin', { target: first });
  assert.equal(h.classes.has('keyboard-open'), true);
  h.document.activeElement = second;
  h.fire('focusout', {});
  assert.equal(h.timers.size, 1, 'focusout schedules a debounce timer');
  h.fire('focusin', { target: second });
  assert.equal(h.timers.size, 0, 'focusin cancels the pending blur timer');
  assert.equal(h.classes.has('keyboard-open'), true, 'switching inputs does not flicker');
  h.document.activeElement = h.body;
  h.fire('focusout', {});
  const [timer] = [...h.timers.values()];
  assert.equal(timer.delay, 120);
  h.flushTimers();
  assert.equal(h.classes.has('keyboard-open'), false);
});

test('visualViewport collapse clears keyboard-open only after an observed shrink', () => {
  const h = keyboardHarness();
  const input = { tagName: 'INPUT', type: 'text' };
  h.document.activeElement = input;
  h.fire('focusin', { target: input });
  assert.equal(h.classes.has('keyboard-open'), true);
  h.resizeViewport(800);
  assert.equal(h.classes.has('keyboard-open'), true, 'full-height resize right after focus does not remove it');
  h.resizeViewport(480);
  assert.equal(h.classes.has('keyboard-open'), true, 'keyboard shown keeps keyboard-open');
  h.resizeViewport(800);
  assert.equal(h.classes.has('keyboard-open'), false, 'viewport returning to full height clears keyboard-open');
});

test('domain check keeps concise markup when A/AAAA/HTTPS agree and breaks down partial or per-type rule differences', () => {
  const h = harness();
  h.state.status = {
    dns_filter_json: {
      filters: [
        { id: 10, name: 'List A', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-a.txt', enabled: true },
        { id: 20, name: 'List B', url: '/data/adb/adblockpro/bin/userfilters/adblock-pro-source-b.txt', enabled: true },
      ],
      whitelist_filters: [],
    },
  };

  // Uniform across all 3 types: stays concise without per-type breakdown.
  h.state.domainCheck = {
    domain: 'all.example',
    data: {
      reason: 'FilteredBlackList',
      rules: [{ text: '||all.example^', filter_list_id: 10 }],
      type_results: [
        { qtype: 'A', reason: 'FilteredBlackList', rule: '||all.example^', filter_list_id: 10 },
        { qtype: 'AAAA', reason: 'FilteredBlackList', rule: '||all.example^', filter_list_id: 10 },
        { qtype: 'HTTPS', reason: 'FilteredBlackList', rule: '||all.example^', filter_list_id: 10 },
      ],
    },
  };
  const uniform = h.domainCheckMarkup();
  assert.match(uniform, /已命中拦截规则/);
  assert.doesNotMatch(uniform, /按查询类型判定|按 DNS 查询类型部分命中/);
  assert.match(uniform, /仅检查本地静态规则，不包含实际解析时的 CNAME 链匹配/);

  // HTTPS-only block: shows partial match rather than blanket block.
  h.state.domainCheck = {
    domain: 'https-only.example',
    data: {
      reason: 'NotFilteredNotFound',
      type_results: [
        { qtype: 'A', reason: 'NotFilteredNotFound' },
        { qtype: 'AAAA', reason: 'NotFilteredNotFound' },
        { qtype: 'HTTPS', reason: 'FilteredBlackList', rule: '||https-only.example^$dnstype=HTTPS', filter_list_id: 10 },
      ],
    },
  };
  const partial = h.domainCheckMarkup();
  assert.match(partial, /按 DNS 查询类型部分命中/);
  assert.match(partial, /A · 未命中/);
  assert.match(partial, /AAAA · 未命中/);
  assert.match(partial, /HTTPS · 已拦截/);
  assert.match(partial, /来源：List A/);
  assert.match(partial, /尝试加入个人放行名单/);
  assert.doesNotMatch(partial, /加入个人拦截名单/);

  // Same verdict across all 3 types, but different matched rules/lists: still expands per-type breakdown.
  h.state.domainCheck = {
    domain: 'diff.example',
    data: {
      reason: 'FilteredBlackList',
      rules: [{ text: '||diff.example^$dnstype=A', filter_list_id: 10 }],
      type_results: [
        { qtype: 'A', reason: 'FilteredBlackList', rule: '||diff.example^$dnstype=A', filter_list_id: 10 },
        { qtype: 'AAAA', reason: 'FilteredBlackList', rule: '||diff.example^$dnstype=AAAA', filter_list_id: 20 },
        { qtype: 'HTTPS', reason: 'FilteredBlackList', rule: '||diff.example^$dnstype=HTTPS', filter_list_id: 20 },
      ],
    },
  };
  const diff = h.domainCheckMarkup();
  assert.match(diff, /已命中拦截规则/);
  assert.match(diff, /按查询类型判定/);
  assert.match(diff, /来源：List A/);
  assert.match(diff, /来源：List B/);

  // Auxiliary other_type_rule (e.g. TXT): top-level stays NotFilteredNotFound, auxiliary note shown.
  h.state.domainCheck = {
    domain: 'txt.example',
    data: {
      reason: 'NotFilteredNotFound',
      type_results: [
        { qtype: 'A', reason: 'NotFilteredNotFound' },
        { qtype: 'AAAA', reason: 'NotFilteredNotFound' },
        { qtype: 'HTTPS', reason: 'NotFilteredNotFound' },
      ],
      other_type_rule: { text: '||txt.example^$dnstype=TXT', filter_list_id: 10, verdict: 'block', auxiliary: true },
    },
  };
  const aux = h.domainCheckMarkup();
  assert.match(aux, /未命中过滤规则/);
  assert.doesNotMatch(aux, /已命中拦截规则|按 DNS 查询类型部分命中/);
  assert.match(aux, /其他查询类型参考（辅助信息）/);
  assert.match(aux, /其他 DNS 查询类型存在匹配规则，具体拦截情况请按实际查询类型判断/);
  assert.match(aux, /\|txt\.example\^\$dnstype=TXT/);
  assert.match(aux, /来源：List A/);
  assert.match(aux, /加入个人拦截名单/);
});

test('App-aligned layout polish: overview top-blocked chip, rules tool placement, and backup danger zone', () => {
  const h = harness();
  h.state.status = {
    state: 'active',
    filtering_enabled: 'true',
    dns_takeover: 'on',
    vpn_compat: 'on',
    dns_redirect: '1',
    dns_core_running: '1',
    blocked: '12345',
    private_dns_mode: 'hostname',
    dns_stats_json: {
      num_dns_queries: 1000,
      num_blocked_filtering: 250,
      avg_processing_time: 0.018,
      top_blocked_domains: [{ 'ad.gdt.qq.com': 42 }],
    },
  };
  const home = h.homePage();
  assert.match(home, /data-action="top-blocked-open"[^>]*>拦截排行 ›/);
  assert.doesNotMatch(home, /响应 \d+ms/);
  assert.ok(home.indexOf('private-dns') < home.indexOf('class="panel hero"'), 'private DNS banner precedes hero');

  h.state.subscriptionAddMode = 'custom';
  const rules = h.rulesPage();
  assert.ok(rules.indexOf('id="rules-more-host"') < rules.indexOf('id="external-subscriptions"'), 'more tools open above subscriptions');
  assert.match(rules, /data-action="sub-custom-kind" data-kind="rewrite"/);

  h.state.backupOpen = true;
  const settings = h.managePage();
  const dangerIdx = settings.indexOf('class="backup-danger-zone"');
  assert.ok(dangerIdx > 0);
  assert.ok(settings.indexOf('data-action="restore-defaults"') > dangerIdx, 'restore-defaults sits inside danger zone');
  assert.doesNotMatch(settings, /settings-warning/, 'VPN warning stays hidden while VPN compat is on');
  h.state.status.vpn_compat = 'off';
  assert.match(h.managePage(), /settings-warning/, 'VPN warning appears when VPN compat is off');
});
