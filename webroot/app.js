import { exec, listApplications } from './kernelsu.js';

const MODULE_DIR = '/data/adb/modules/bindhosts_personal';
const COMMAND = `sh ${MODULE_DIR}/bindhosts.sh`;
const JOB = `sh ${MODULE_DIR}/webui-job.sh`;
const DEBUG_BUILD = window.ABP_DEBUG_BUILD === true;
const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const ACCENT_OPTIONS = [['mono', '极简白'], ['purple', '紫色'], ['blue', '蓝色'], ['green', '绿色']];
const THEME_OPTIONS = [['light', '浅色'], ['dark', '深色'], ['system', '跟随系统']];
const UI_STYLE_OPTIONS = [['miuix', 'Miuix']];
const FONT_SCALE_OPTIONS = [['11', '11'], ['12', '12'], ['13', '13'], ['14', '14'], ['16', '16']];
const LEGACY_FONT_SCALE_MAP = { compact: '14', standard: '16', large: '16', xlarge: '16', '18': '16' };
const normalizeAccent = value => ACCENT_OPTIONS.some(([accent]) => accent === value) ? value : 'mono';
const normalizeThemeMode = value => THEME_OPTIONS.some(([mode]) => mode === value) ? value : 'system';
const normalizeUiStyle = () => 'miuix';
const normalizeFontScale = value => {
  const mapped = LEGACY_FONT_SCALE_MAP[value] || value;
  return FONT_SCALE_OPTIONS.some(([scale]) => scale === mapped) ? mapped : '14';
};
const initialThemeMode = normalizeThemeMode(localStorage.getItem('abp-theme'));
const initialUiStyle = normalizeUiStyle(localStorage.getItem('abp-ui-style'));
const initialFontScale = normalizeFontScale(localStorage.getItem('abp-font-scale'));
const systemThemeQuery = typeof window === 'undefined' ? null : window.matchMedia?.('(prefers-color-scheme: dark)');
const resolveTheme = mode => mode === 'system' ? (systemThemeQuery?.matches ? 'dark' : 'light') : mode;
const state = { page: 'home', themeMode: initialThemeMode, theme: resolveTheme(initialThemeMode), uiStyle: initialUiStyle, accent: normalizeAccent(localStorage.getItem('abp-accent')), fontScale: initialFontScale, status: null, error: '', sourceError: '', logsError: '', listErrors: {}, sources: [], sourceRenameUrl: '', sourceEditUrl: '', subscriptionRenameKey: '', customSourceKind: 'block', logs: [], logsLoaded: false, logsLoadedAt: 0, logsPromise: null, logPage: 0, logSearch: '', lists: { whitelist: [], blacklist: [] }, listSearch: { whitelist: '', blacklist: '' }, listPage: { whitelist: 0, blacklist: 0 }, listTab: 'blacklist', busy: false, job: null, jobStalled: false, observation: null, observationOpen: true, observationDomains: [], observationPage: 0, observationError: '', observationTruncated: false, debugSaveError: '', logFilter: 'all', openAppearanceMenu: '' };
Object.assign(state, { rulesView: 'local', sharedRules: [], sharedRevision: '', sharedUpdatedAt: 0, sharedError: '', sharedLoaded: false, sharedSearch: '', sharedPage: 0, apps: [], appsLoaded: false, appsLoading: false, appsError: '', appQuery: '', selectedApp: null, observeDuration: '10', observationResultsOpen: false, selectedObservationDomains: [], tproxyBusy: false, sniObserve: false, sniObserveChecked: false });
const DISMISSED_STORMS_KEY = 'abp-dismissed-storms';
function loadDismissedStormKeys() {
  try {
    if (typeof localStorage === 'undefined') return new Set();
    const raw = localStorage.getItem(DISMISSED_STORMS_KEY);
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? new Set(parsed.filter(k => typeof k === 'string' && k)) : new Set();
  } catch { return new Set(); }
}
function saveDismissedStormKeys(keys = state.dismissedStormKeys) {
  try {
    if (typeof localStorage !== 'undefined') localStorage.setItem(DISMISSED_STORMS_KEY, JSON.stringify([...keys]));
  } catch { /* Ignore WebView storage failures. */ }
}
function pruneDismissedStormKeys(s) {
  const raw = s?.dns_stats_json?.retry_storms;
  if (!Array.isArray(raw) || !state.dismissedStormKeys.size) return;
  const live = new Set(raw.filter(item => item && typeof item.domain === 'string' && item.domain && Number(item.count) > 0).map(item => {
    const uid = Number.isSafeInteger(Number(item.uid)) && Number(item.uid) > 0 ? Number(item.uid) : 0;
    return `${uid}:${item.domain}`;
  }));
  let changed = false;
  for (const key of state.dismissedStormKeys) {
    if (!live.has(key)) { state.dismissedStormKeys.delete(key); changed = true; }
  }
  if (changed) saveDismissedStormKeys();
}
Object.assign(state, { observationSearch: '', observationFilter: 'all', dismissedStormKeys: loadDismissedStormKeys() });
Object.assign(state, { aiOpen: false, aiSettingsOpen: false, aiConfig: null, aiBusy: false, aiError: '', aiMode: 'analyze', aiResults: [], aiSelected: [], aiPage: 0, personalApplyMessage: '', personalApplyError: false, personalImportMessage: '', personalImportError: false, personalImportOpen: false, updateCheckBusy: false, updateCheck: null });
const parsePositiveInt = value => {
  const text = String(value ?? '').trim();
  if (!/^\d+$/.test(text)) return 0;
  const num = Number(text);
  return Number.isSafeInteger(num) && num > 0 ? num : 0;
};
Object.assign(state, { dnsOpen: false, dnsInfo: null, dnsDraft: null, dnsLoading: false, dnsBusy: false, dnsError: '', dnsResults: [], dnsMessage: '', dnsPolicyOpen: false, dnsPolicyLoaded: false, dnsPolicyInfo: null, dnsPolicyDraft: null, dnsPolicyBusy: false, dnsPolicyError: '', dnsPolicyMessage: '', backupOpen: false, companionInstalled: null, companionBundled: false, companionUpdateAvailable: false, companionInstalledVersion: 0, companionBundledVersion: 0, companionInstalling: false, companionDetectError: '', companionGuideDismissed: typeof localStorage !== 'undefined' && localStorage.getItem('abp-companion-guide-dismissed') === '1', companionUpdateDismissedVersion: typeof localStorage !== 'undefined' ? parsePositiveInt(localStorage.getItem('abp-companion-update-dismissed')) : 0 });

const COMPANION_PKG = 'com.ccmra.adblockpro';
const COMPANION_DISMISSED_KEY = 'abp-companion-guide-dismissed';
const COMPANION_UPDATE_DISMISSED_KEY = 'abp-companion-update-dismissed';
function companionGuideVisible(forHome = false) {
  if (state.companionUpdateAvailable) {
    if (forHome && state.companionBundledVersion > 0 && state.companionUpdateDismissedVersion === state.companionBundledVersion) return false;
    return true;
  }
  if (standaloneHost()) return false;
  if (state.companionInstalled !== false) return false;
  if (forHome && state.companionGuideDismissed) return false;
  return true;
}
function companionHomeBannerMarkup() {
  if (!companionGuideVisible(true)) return '';
  const isUpdate = Boolean(state.companionUpdateAvailable);
  const title = isUpdate ? '伴侣 App 有新版' : '独立伴侣 App';
  const sub = isUpdate ? '随模块内置新版 · 一键覆盖升级' : '桌面图标 · 快捷磁贴 · 本地直连核心';
  const ariaLabel = isUpdate ? '更新独立伴侣 App' : '获取独立伴侣 App';
  const btnText = isUpdate
    ? (state.companionInstalling ? '更新中…' : '一键更新')
    : (state.companionInstalling ? '安装中…' : (state.companionBundled ? '一键安装' : '获取 ↗'));
  const actionAttr = (isUpdate || state.companionBundled) ? 'data-action="install-companion-app"' : 'data-action="open-companion-download"';
  return `<div class="companion-pill-card" data-companion-home-card role="region" aria-label="${ariaLabel}">
    <button type="button" class="companion-main" ${actionAttr}>
      <div class="companion-mini-icon" aria-hidden="true">${icon('shield')}</div>
      <div class="companion-copy">
        <span class="companion-title">${title}</span>
        <span class="companion-sub">${sub}</span>
      </div>
    </button>
    <div class="companion-actions">
      <button type="button" class="link-chip" ${actionAttr}${state.companionInstalling ? ' disabled' : ''}>${btnText}</button>
      <button type="button" class="dismiss-x" data-action="dismiss-companion-guide" aria-label="不再提示">×</button>
    </div>
  </div>`;
}
function companionAboutRowMarkup() {
  if (!companionGuideVisible(false)) return '';
  const isUpdate = Boolean(state.companionUpdateAvailable);
  const title = isUpdate ? '更新独立伴侣 App' : '获取独立伴侣 App';
  const sub = isUpdate ? '检测到模块内置新版，点击一键覆盖升级' : '快捷磁贴 · 原生应用名与图标 · 本地直连核心';
  const tagText = isUpdate
    ? (state.companionInstalling ? '更新中…' : '一键更新')
    : (state.companionInstalling ? '安装中…' : (state.companionBundled ? '一键安装' : '前往下载 ↗'));
  const actionAttr = (isUpdate || state.companionBundled) ? 'data-action="install-companion-app"' : 'data-action="open-companion-download"';
  return actionRow('shield', title, sub, actionAttr, false, `<span class="companion-about-tag">${tagText}</span>`);
}
// The Root bridge resolves { errno, stdout, stderr }; some legacy hosts answer
// with a bare string. Normalise both so no caller ever inspects "[object Object]".
function execOutcome(result) {
  if (typeof result === 'string') return { valid: true, ok: true, errno: 0, stdout: result, stderr: '' };
  if (!result || typeof result !== 'object') return { valid: false, ok: false, errno: null, stdout: '', stderr: '' };
  const has = key => Object.prototype.hasOwnProperty.call(result, key);
  const stdoutOk = result.stdout === undefined || result.stdout === null || typeof result.stdout === 'string';
  const stderrOk = result.stderr === undefined || result.stderr === null || typeof result.stderr === 'string';
  // A result carrying neither errno nor stdout is not a bridge answer at all.
  if ((!has('errno') && !has('stdout')) || !stdoutOk || !stderrOk) return { valid: false, ok: false, errno: null, stdout: '', stderr: '' };
  const errno = result.errno === undefined || result.errno === null || result.errno === '' ? 0 : Number(result.errno);
  if (!Number.isFinite(errno)) return { valid: false, ok: false, errno: null, stdout: '', stderr: '' };
  return { valid: true, ok: errno === 0, errno, stdout: result.stdout || '', stderr: result.stderr || '' };
}
async function detectCompanionApp() {
  const inStandalone = standaloneHost();
  if (inStandalone) state.companionInstalled = true;
  // companionInstalled: true = installed, false = checked and absent,
  // null = the check itself failed, so the guide stays hidden instead of
  // prompting every user of a host whose shell bridge is broken.
  const refresh = () => {
    pageFragments.delete('home');
    pageFragments.delete('manage');
    if (state.page === 'home' || state.page === 'manage') render();
  };
  const resetOnError = message => {
    state.companionInstalled = inStandalone ? true : null;
    state.companionBundled = false;
    state.companionInstalledVersion = 0;
    state.companionBundledVersion = 0;
    state.companionUpdateAvailable = false;
    state.companionDetectError = message;
  };
  try {
    const raw = await exec(
      `md=${MODULE_DIR}; ` +
      `if [ -d /data/adb/modules_update/bindhosts_personal ] && [ ! -f /data/adb/modules_update/bindhosts_personal/remove ] && [ ! -f /data/adb/modules_update/bindhosts_personal/disable ]; then md=/data/adb/modules_update/bindhosts_personal; fi; ` +
      `pm path ${COMPANION_PKG} 2>/dev/null || true; ` +
      `iv=$(dumpsys package ${COMPANION_PKG} 2>/dev/null | sed -n 's/.*versionCode=\\([0-9][0-9]*\\).*/\\1/p' | head -n 1); ` +
      `[ -n "$iv" ] && echo "__ABP_INSTALLED_VER=$iv" || true; ` +
      `{ [ -s "$md/AdBlock-Pro.apk" ] || [ -s "$md/bin/companion.apk" ]; } && echo __ABP_BUNDLED__ || true; ` +
      `bv=$(cat "$md/companion.version" 2>/dev/null | tr -d '\\r'); ` +
      `case "$bv" in ''|*[!0-9]*) ;; *) echo "__ABP_BUNDLED_VER=$bv" ;; esac`
    );
    const out = execOutcome(raw);
    if (!out.valid) {
      resetOnError('检测返回结构异常');
    } else if (!out.ok) {
      resetOnError(`检测命令退出码 ${out.errno}`);
    } else {
      const installed = inStandalone || /(^|\n)package:/.test(out.stdout);
      const bundled = out.stdout.includes('__ABP_BUNDLED__');
      const installedMatch = out.stdout.match(/(?:^|\n)__ABP_INSTALLED_VER=([^\r\n]+)/);
      const bundledMatch = out.stdout.match(/(?:^|\n)__ABP_BUNDLED_VER=([^\r\n]+)/);
      const installedVer = parsePositiveInt(installedMatch?.[1]);
      const bundledVer = parsePositiveInt(bundledMatch?.[1]);
      state.companionInstalled = installed;
      state.companionBundled = bundled;
      state.companionInstalledVersion = installedVer;
      state.companionBundledVersion = bundledVer;
      state.companionUpdateAvailable = Boolean(installed && bundled && bundledVer > 0 && installedVer > 0 && bundledVer > installedVer);
      state.companionDetectError = '';
    }
  } catch (e) {
    resetOnError(e?.message || '检测命令无法执行');
  }
  refresh();
}
async function installCompanionApp() {
  if (state.companionInstalling) return;
  const isUpdate = Boolean(state.companionUpdateAvailable);
  state.companionInstalling = true;
  pageFragments.delete('home');
  pageFragments.delete('manage');
  render();
  try {
    const detachFlag = standaloneHost() ? ' --detach' : '';
    const raw = await exec(
      `md=${MODULE_DIR}; ` +
      `if [ -d /data/adb/modules_update/bindhosts_personal ] && [ ! -f /data/adb/modules_update/bindhosts_personal/remove ] && [ ! -f /data/adb/modules_update/bindhosts_personal/disable ]; then md=/data/adb/modules_update/bindhosts_personal; fi; ` +
      `sh "$md/scripts/install-companion.sh"${detachFlag}`
    );
    const out = execOutcome(raw);
    const lastLine = out.stdout.trim().split('\n').filter(Boolean).pop() || '';
    let res = null;
    try { res = lastLine ? JSON.parse(lastLine) : null; } catch { res = null; }
    if (!out.valid) {
      toast('安装失败：安装脚本返回结构异常，请手动安装');
    } else if (!out.ok) {
      toast(`安装失败：安装脚本退出码 ${out.errno}，请手动安装`);
    } else if (!res || typeof res !== 'object') {
      toast('安装失败：安装脚本没有返回可识别结果，请手动安装');
    } else if (res.ok === true) {
      state.companionInstalled = true;
      state.companionUpdateAvailable = false;
      if (state.companionBundledVersion > 0) state.companionInstalledVersion = state.companionBundledVersion;
      if (res.detached === true && typeof res.message === 'string' && res.message) {
        toast(res.message);
      } else {
        toast(isUpdate ? '伴侣 App 已更新' : (typeof res.message === 'string' && res.message ? res.message : '伴侣 App 已安装'));
      }
    } else if (res.error === 'missing') {
      state.companionBundled = false;
      state.companionUpdateAvailable = false;
      await openExternalUrl(`${PROJECT_URL}/releases/latest`, '伴侣 App 下载');
    } else {
      const detail = typeof res.message === 'string' && res.message ? res.message : (typeof res.error === 'string' && res.error ? `错误：${res.error}` : '');
      toast(detail ? `安装失败：${detail}` : '安装失败，请尝试手动安装');
    }
  } catch (e) {
    toast(e?.message || '安装失败');
  } finally {
    state.companionInstalling = false;
    pageFragments.delete('home');
    pageFragments.delete('manage');
    render();
  }
}
Object.assign(state, { trustedWifiOpen: false, trustedWifiLoaded: false, trustedWifiLoading: false, trustedWifiBusy: false, trustedWifiList: [], trustedWifiCurrent: '', trustedWifiError: '', trustedWifiInput: '' });
Object.assign(state, { domainCheckInput: '', domainCheck: null });
Object.assign(state, { selfCheckBusy: false, selfCheckResult: null, selfCheckError: '' });
const FEEDBACK_TICKETS_KEY = 'abp-feedback-tickets';
function loadFeedbackTickets() {
  try {
    if (typeof localStorage === 'undefined') return [];
    const raw = localStorage.getItem(FEEDBACK_TICKETS_KEY);
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed.filter(t => t && typeof t.id === 'string' && t.id).slice(0, 20) : [];
  } catch { return []; }
}
function saveFeedbackTickets(tickets = state.feedbackTickets) {
  try {
    if (typeof localStorage !== 'undefined') localStorage.setItem(FEEDBACK_TICKETS_KEY, JSON.stringify(tickets.slice(0, 20)));
  } catch { /* ignore storage failure */ }
}
Object.assign(state, { notices: [], noticesLoaded: false, noticeBusy: false, noticeIndex: 0, noticeOpen: false, noticeAutoOpened: false, feedbackOpen: false, feedbackTab: 'new', feedbackKind: '', feedbackText: '', feedbackContact: '', feedbackIncludeDiag: true, feedbackPreviewOpen: false, feedbackPreview: '', feedbackPreviewBusy: false, feedbackBusy: false, feedbackError: '', feedbackReceiptId: '', feedbackExportBusy: false, feedbackExportPath: '', feedbackTickets: loadFeedbackTickets(), feedbackHistoryRefreshing: false, feedbackFollowupDrafts: {}, feedbackFollowupSending: '', feedbackFollowupErrors: {} });
Object.assign(state, { appFilterOpen: false, appFilterExcluded: [], appFilterLoaded: false, appFilterLoading: false, appFilterBusy: false, appFilterError: '', appFilterMessage: '', appFilterQuery: '', appFilterPage: 0 });
Object.assign(state, { pendingSourceAdds: [], pendingSourceReplaces: [], pendingSourceRemoves: [], sourcesLoaded: false, subscriptionManageKey: '', subscriptionDetailKey: '', subscriptionEditKey: '', subscriptionAddMode: '', rulesMoreTool: '', catalog: null, catalogLoading: false, catalogError: '' });
let domainCheckRequestId = 0;
let appFilterRequestId = 0;
const AI_PENDING_KEY = 'abp-ai-job';
const pages = { home: '总览', rules: '规则管理', lists: '名单', manage: '设置', logs: '运行日志' };
const LOG_PAGE_SIZE = 10;
const OBSERVATION_PAGE_SIZE = 10;
const LIST_PAGE_SIZE = 10;
const LIST_PAGINATION_THRESHOLD = 20;
const LOG_CACHE_MS = 15000;
// Five consecutive bridge/poll failures mean the bridge is unreachable, not
// that the job ended: keep the lock and the pending marker, pause polling and
// let the user re-check or explicitly force-unlock.
const JOB_POLL_FAIL_LIMIT = 5;
let jobStallResolve = null;
const OBSERVE_SESSION_KEY = 'abp-observation-session';
let lastJobId = 0;
function nextJobId() { lastJobId = Math.max(Date.now(), lastJobId + 1); return String(lastJobId); }
let lastExportId = 0;
function nextExportId() { lastExportId = Math.max(Date.now(), lastExportId + 1); return String(lastExportId); }
const sourceCache = new Map();
const sourceCacheTime = new Map();
const SOURCE_CACHE_MS = 30000;
const pageFragments = new Map();
let navigationEpoch = 0;
let sourcesDisplayed = false;
const listRequestIds = { whitelist: 0, blacklist: 0 };
const listCacheTime = { whitelist: 0, blacklist: 0 };
const LIST_CACHE_MS = 20000;
let sourcePending = null;
let statusRequestId = 0;
let statusPending = null;
let statusRetryTimer = 0;
let statusRetryCount = 0;
const STATUS_RETRY_MAX = 14;
const STATUS_RETRY_MS = 2500;
let jobStarting = false;

const icons = {
  shield: '<path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10Z"/><path d="m9 12 2 2 4-4"/>',
  home: '<rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/>',
  rules: '<path d="M4 6h16M4 12h16M4 18h16"/><circle cx="7" cy="6" r="1"/><circle cx="7" cy="12" r="1"/><circle cx="7" cy="18" r="1"/>',
  settings: '<path d="M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8Z"/><path d="M19.4 15a2 2 0 0 0 .4 2.2l.1.1-2.6 2.6-.1-.1a2 2 0 0 0-2.2-.4 2 2 0 0 0-1.2 1.8V22h-3.6v-.1A2 2 0 0 0 9 20a2 2 0 0 0-2.2.4l-.1.1-2.6-2.6.1-.1A2 2 0 0 0 4.6 15a2 2 0 0 0-1.8-1.2H2v-3.6h.8A2 2 0 0 0 4.6 9a2 2 0 0 0-.4-2.2l-.1-.1 2.6-2.6.1.1A2 2 0 0 0 9 4.6 2 2 0 0 0 10.2 2.8V2h3.6v.8A2 2 0 0 0 15 4.6a2 2 0 0 0 2.2-.4l.1-.1 2.6 2.6-.1.1A2 2 0 0 0 19.4 9a2 2 0 0 0 1.8 1.2h.8v3.6h-.8a2 2 0 0 0-1.8 1.2Z"/>',
  logs: '<path d="M4 5h16M4 12h16M4 19h16"/><circle cx="2" cy="5" r=".5"/><circle cx="2" cy="12" r=".5"/><circle cx="2" cy="19" r=".5"/>',
  activity: '<path d="M3 12h4l3-7 4 14 3-7h4"/>',
  globe: '<circle cx="12" cy="12" r="10"/><path d="M2 12h20M12 2a16 16 0 0 1 0 20M12 2a16 16 0 0 0 0 20"/>',
  server: '<rect x="3" y="3" width="18" height="8" rx="2"/><rect x="3" y="13" width="18" height="8" rx="2"/><path d="M7 7h.01M7 17h.01"/>',
  refresh: '<path d="M20 11a8 8 0 0 0-14-5L3 9m0-6v6h6M4 13a8 8 0 0 0 14 5l3-3m0 6v-6h-6"/>',
  external: '<path d="M13 4h7v7M20 4l-9 9"/><path d="M20 13v6a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1h6"/>',
  info: '<circle cx="12" cy="12" r="10"/><path d="M12 11v6m0-10h.01"/>',
  moon: '<path d="M20.5 14.5A9 9 0 0 1 9.5 3.5 9 9 0 1 0 20.5 14.5Z"/>',
  system: '<rect x="3" y="4" width="18" height="13" rx="2"/><path d="M8 21h8m-4-4v4"/>',
  copy: '<rect x="8" y="8" width="12" height="12" rx="2"/><path d="M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2"/>',
  download: '<path d="M12 3v12m-5-5 5 5 5-5M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"/>',
  trash: '<path d="M4 6h16M9 6V4h6v2M6 6l1 14h10l1-14M10 10v6m4-6v6"/>',
  sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M19 5l-1.5 1.5m-11 11L5 19"/>',
  power: '<path d="M12 2v10M6.3 5.9a9 9 0 1 0 11.4 0"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  search: '<circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/>',
  chevronLeft: '<path d="m15 18-6-6 6-6"/>',
  chevron: '<path d="m9 6 6 6-6 6"/>',
  chevrons: '<path d="m8 9 4-4 4 4"/><path d="m16 15-4 4-4-4"/>',
  check: '<path d="m5 12 4 4L19 6"/>',
  star: '<polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2"/>',
  heart: '<path d="M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7Z"/>',
  palette: '<path d="M12 3a9 9 0 1 0 0 18h1.5a2 2 0 0 0 1.6-3.2 1.7 1.7 0 0 1 1.4-2.8H19a2 2 0 0 0 2-2A9 9 0 0 0 12 3Z"/><circle cx="7.5" cy="11.5" r="1"/><circle cx="10" cy="7.5" r="1"/><circle cx="15" cy="7.5" r="1"/>',
  layout: '<rect x="3" y="4" width="18" height="14" rx="2"/><path d="M8 20h8M7 9h4M15 9h2M7 13h2M13 13h4"/>',
  type: '<path d="M4 7V5h16v2M12 5v14M9 19h6"/>',
  bell: '<path d="M18 8a6 6 0 1 0-12 0c0 7-3 9-3 9h18s-3-2-3-9"/><path d="M13.7 21a2 2 0 0 1-3.4 0"/>',
  send: '<path d="m22 2-7 20-4-9-9-4Z"/><path d="M22 2 11 13"/>',
  wifi: '<path d="M5 12.55a11 11 0 0 1 14.08 0"/><path d="M1.42 9a16 16 0 0 1 21.16 0"/><path d="M8.53 16.11a6 6 0 0 1 6.95 0"/><path d="M12 20h.01"/>',
};
const icon = name => `<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">${icons[name] || icons.info}</svg>`;
const esc = value => String(value ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
const textOf = result => [result.stdout || '', result.stderr || ''].filter(Boolean).join('\n').trim();
const fmt = value => Number(value || 0).toLocaleString();
const when = seconds => Number(seconds) > 0 ? new Date(Number(seconds) * 1000).toLocaleString() : '尚无成功更新记录';
const activeOpenDialog = () => {
  if (typeof document.querySelectorAll !== 'function') return null;
  try {
    const openDialogs = document.querySelectorAll('dialog[open]');
    return openDialogs && openDialogs.length ? openDialogs[openDialogs.length - 1] : null;
  } catch { return null; }
};
const restoreToastToBody = () => {
  const node = $('#toast');
  if (!node || !document.body || node.parentNode === document.body) return;
  if (typeof document.body.appendChild === 'function') {
    try { document.body.appendChild(node); } catch { /* keep the current host */ }
  }
};
const toast = message => {
  const node = $('#toast');
  if (!node) return;
  const host = activeOpenDialog() || document.body;
  if (host && node.parentNode !== host && typeof host.appendChild === 'function') {
    try { host.appendChild(node); } catch { /* keep the current host */ }
  }
  node.textContent = message;
  node.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { node.hidden = true; }, 3200);
};
// Haptics and rendered app icons only exist in the standalone app host; every
// other WebUI host keeps the plain text rows without errors.
const haptic = kind => { try { if (typeof window !== 'undefined') window.ksu?.haptic?.(kind); } catch { /* optional */ } };
const standaloneHost = () => typeof window !== 'undefined' && Boolean(window.ksu && typeof window.ksu.haptic === 'function');
// The optional status card only exists in the standalone app: ordinary module
// WebUI hosts keep the settings page without this row.
const statusNotificationAvailable = () => typeof window !== 'undefined' && typeof window.ksu?.setStatusNotificationEnabled === 'function';
const statusNotificationEnabled = () => { try { return Boolean(window.ksu?.getStatusNotificationEnabled?.()); } catch { return false; } };
const PACKAGE_NAME = /^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$/;
const appIcon = pkg => standaloneHost() && PACKAGE_NAME.test(pkg)
  ? `<img class="app-icon" src="/app-icon/${esc(pkg)}.png" loading="lazy" alt="" onerror="this.remove()">` : '';
const prefersReducedMotion = () => {
  try { return Boolean(window.matchMedia?.('(prefers-reduced-motion: reduce)').matches); } catch { return false; }
};

const MOBILE_NAV_LABELS = { home: '总览', rules: '规则', lists: '名单', manage: '设置', logs: '日志' };
function nav(mobile = false) {
  const unreadFeedback = unreadFeedbackCount();
  return Object.entries(pages).map(([id, label]) => {
    const text = mobile ? (MOBILE_NAV_LABELS[id] || label) : label;
    const dot = id === 'manage' ? `<span class="nav-dot"${unreadFeedback > 0 ? '' : ' hidden'} aria-hidden="true"></span>` : '';
    return `<button type="button" data-nav="${id}" class="${mobile ? 'mobile-item' : 'nav-btn'} ${id === state.page ? 'selected' : ''}" aria-current="${id === state.page ? 'page' : 'false'}">${icon(({ home: 'home', rules: 'rules', lists: 'globe', manage: 'settings', logs: 'logs' })[id])}<span>${text}</span>${dot}</button>`;
  }).join('');
}
function syncNavFeedbackBadge() {
  const show = unreadFeedbackCount() > 0;
  $$('[data-nav="manage"] .nav-dot').forEach(dot => { dot.hidden = !show; });
}
function toggle(key, checked, label) {
  return `<label class="switch"><input type="checkbox" aria-label="${esc(label)}" data-toggle="${key}" ${checked ? 'checked' : ''}><span class="track"></span></label>`;
}
function tag(label, color = '') { return `<span class="tag ${color}">${esc(label)}</span>`; }
function row(ico, title, subtitle, end) { return `<div class="rowitem"><div class="rowleft"><span class="rowicon">${icon(ico)}</span><div><div class="rowname">${esc(title)}</div>${subtitle ? `<div class="rowdesc">${esc(subtitle)}</div>` : ''}</div></div>${end}</div>`; }
function actionRow(ico, title, subtitle, attrs, danger = false, end = '') {
  const endHtml = end ? `<span class="dropdown-end">${end}${icon('chevron')}</span>` : icon('chevron');
  const styleAttr = end ? ` style="grid-template-columns:${state.uiStyle === 'miuix' ? '28px' : '38px'} minmax(0,1fr) auto"` : '';
  return `<button type="button" class="action-row${danger ? ' action-row-danger' : ''}"${styleAttr} ${attrs}>${icon(ico)}<span class="action-text"><strong>${esc(title)}</strong><small>${esc(subtitle)}</small></span>${endHtml}</button>`;
}
function heading(title, subtitle = '', action = '') { return `<div class="heading"><div><h1>${title}</h1>${subtitle ? `<p>${subtitle}</p>` : ''}</div>${action}</div>`; }
function paginationNav(action, page, pageCount, summary, ariaLabel, extraAttr = '', disabled = false) {
  const prevDisabled = page === 0 || disabled ? 'disabled' : '';
  const nextDisabled = page >= pageCount - 1 || disabled ? 'disabled' : '';
  return `<nav class="logs-pagination" aria-label="${esc(ariaLabel)}"><button type="button" class="btn btn-icon-round" data-action="${action}" ${extraAttr} data-page="${page - 1}" aria-label="上一页" title="上一页" ${prevDisabled}>${icon('chevronLeft')}</button><span>${summary}</span><button type="button" class="btn btn-icon-round" data-action="${action}" ${extraAttr} data-page="${page + 1}" aria-label="下一页" title="下一页" ${nextDisabled}>${icon('chevron')}</button></nav>`;
}
function hostOf(address) {
  const match = String(address || '').match(/^[a-z]+:\/\/([^/?#]+)/i);
  return match ? match[1] : address;
}
const themeShortcutLabel = () => `切换为${state.theme === 'dark' ? '浅色' : '深色'}主题`;
const optionLabel = (options, value) => (options.find(([key]) => key === value) || options[0])[1];
const APPEARANCE_MENUS = {
  themeMode: { title: '外观模式', options: THEME_OPTIONS, get: () => state.themeMode, set: setThemeMode },
  accent: { title: '主题色', options: ACCENT_OPTIONS, get: () => state.accent, set: setAccent, swatch: true },
  fontScale: { title: '字号大小', options: FONT_SCALE_OPTIONS, get: () => state.fontScale, set: setFontScale },
};
function applyTheme() {
  state.theme = resolveTheme(state.themeMode);
  state.uiStyle = 'miuix';
  const root = document.documentElement;
  root.dataset.theme = state.theme;
  root.dataset.uiStyle = 'miuix';
  root.dataset.accent = state.accent;
  root.dataset.fontScale = state.fontScale;
  $$('[data-appearance-value]').forEach(node => {
    const config = APPEARANCE_MENUS[node.dataset.appearanceValue];
    if (!config) return;
    const label = optionLabel(config.options, config.get());
    if (node.textContent !== label) node.textContent = label;
  });
  const accentDot = $('[data-appearance-trigger="accent"] .dropdown-dot');
  if (accentDot) accentDot.dataset.swatch = state.accent;
  $$('[data-appearance-option]').forEach(option => {
    const config = APPEARANCE_MENUS[option.dataset.appearanceOption];
    if (!config) return;
    const selected = option.dataset.value === config.get();
    option.setAttribute?.('aria-selected', String(selected));
    option.classList?.toggle('selected', selected);
  });
  const themeColor = state.theme === 'dark'
    ? (state.accent === 'mono' ? '#0e0e10' : '#000000')
    : '#f3f4f6';
  $('meta[name="theme-color"]')?.setAttribute('content', themeColor);
  const shortcut = $('.theme-btn');
  if (shortcut && shortcut.title !== themeShortcutLabel()) {
    shortcut.title = themeShortcutLabel();
    shortcut.setAttribute('aria-label', shortcut.title);
    shortcut.innerHTML = icon(state.theme === 'dark' ? 'sun' : 'moon');
  }
}
function appearanceRow(key, iconName, title, subtitle) {
  const config = APPEARANCE_MENUS[key];
  const label = optionLabel(config.options, config.get());
  const swatch = config.swatch ? `<span class="dropdown-dot" data-swatch="${esc(state.accent)}"></span>` : '';
  return `<button type="button" class="action-row dropdown-row" data-appearance-trigger="${key}" aria-haspopup="listbox" aria-expanded="false">${icon(iconName)}<span class="action-text"><strong>${esc(title)}</strong><small>${esc(subtitle)}</small></span><span class="dropdown-end">${swatch}<span class="dropdown-val" data-appearance-value="${key}">${esc(label)}</span>${icon('chevrons')}</span></button>`;
}
function appearanceMenuMarkup() {
  const key = state.openAppearanceMenu;
  const config = APPEARANCE_MENUS[key];
  if (!config) return '';
  const current = config.get();
  const options = config.options.map(([value, label]) => {
    const selected = value === current;
    const dot = config.swatch ? `<span class="dropdown-dot" data-swatch="${value}"></span>` : '';
    return `<button type="button" class="dropdown-option${selected ? ' selected' : ''}" role="option" aria-selected="${selected}" data-appearance-option="${key}" data-value="${value}">${dot}<span class="dropdown-option-label">${esc(label)}</span><span class="dropdown-check">${icon('check')}</span></button>`;
  }).join('');
  return `<div class="dropdown-scrim" data-appearance-scrim></div><div class="dropdown-menu" role="listbox" aria-label="${esc(config.title)}" data-appearance-menu="${key}">${options}</div>`;
}
function positionDropdownMenu(trigger, menu) {
  if (!trigger?.getBoundingClientRect || !menu?.getBoundingClientRect) return;
  const rect = trigger.getBoundingClientRect();
  const menuRect = menu.getBoundingClientRect();
  const menuWidth = menu.offsetWidth || menuRect.width;
  const menuHeight = menu.offsetHeight || menuRect.height;
  const viewport = window.innerHeight || 0;
  const viewWidth = window.innerWidth || 0;
  const margin = 8;
  const spaceBelow = viewport - rect.bottom;
  const openUp = spaceBelow < menuHeight + margin && rect.top > spaceBelow;
  menu.classList?.toggle('dropdown-menu-up', openUp);
  const top = openUp ? rect.top - menuHeight - margin : rect.bottom + margin;
  const maxTop = Math.max(margin, viewport - menuHeight - margin);
  const maxLeft = viewWidth ? Math.max(margin, viewWidth - menuWidth - margin) : Infinity;
  menu.style.top = `${Math.max(margin, Math.min(top, maxTop))}px`;
  menu.style.left = `${Math.max(margin, Math.min(rect.right - menuWidth, maxLeft))}px`;
}
function positionAppearanceMenu() {
  const key = state.openAppearanceMenu;
  if (!key) return;
  positionDropdownMenu($(`[data-appearance-trigger="${key}"]`), $('[data-appearance-menu]'));
}
let activeSelect = null;
function closeSelectMenu() {
  activeSelect = null;
  const host = $('[data-select-overlay]');
  if (host) host.innerHTML = '';
}
function resolveFieldSelect(target) {
  const direct = target?.closest?.('select.field');
  if (direct) return direct;
  if (target?.closest?.('input,textarea,button,a')) return null;
  return target?.closest?.('label')?.querySelector?.('select.field') || null;
}
function openSelectMenu(select) {
  if (!select || select.disabled || state.busy) return;
  if (activeSelect === select) { closeSelectMenu(); return; }
  const options = [...(select.options || [])];
  if (!options.length) return;
  if (state.openAppearanceMenu) closeAppearanceMenu();
  activeSelect = select;
  const overlayParent = activeOpenDialog() || document.body;
  let host = $('[data-select-overlay]');
  if (host && overlayParent && host.parentElement !== overlayParent && overlayParent.appendChild) {
    overlayParent.appendChild(host);
  }
  if (!host && overlayParent?.appendChild) {
    host = document.createElement('div');
    host.dataset.selectOverlay = '';
    overlayParent.appendChild(host);
  }
  if (!host) return;
  const items = options.map((opt, idx) => {
    const selected = opt.value === select.value;
    return `<button type="button" class="dropdown-option${selected ? ' selected' : ''}" role="option" aria-selected="${selected}" data-select-option="${idx}"${opt.disabled ? ' disabled' : ''}><span class="dropdown-option-label">${esc(opt.textContent || opt.label || '')}</span><span class="dropdown-check">${icon('check')}</span></button>`;
  }).join('');
  const label = select.getAttribute?.('aria-label') || select.closest?.('label')?.firstChild?.textContent?.trim() || '选择选项';
  host.innerHTML = `<div class="dropdown-scrim" data-select-scrim></div><div class="dropdown-menu" role="listbox" aria-label="${esc(label)}" data-select-menu>${items}</div>`;
  const menu = $('[data-select-menu]', host);
  if (menu) {
    const triggerWidth = Math.round(select.getBoundingClientRect?.().width || 0);
    if (triggerWidth > 0) menu.style.minWidth = `${Math.max(176, triggerWidth)}px`;
    positionDropdownMenu(select, menu);
    (menu.querySelector?.('[data-select-option].selected:not(:disabled)') || menu.querySelector?.('[data-select-option]:not(:disabled)'))?.focus?.();
  }
}
function syncAppearanceMenu() {
  $$('[data-appearance-trigger]').forEach(trigger => {
    const open = trigger.dataset.appearanceTrigger === state.openAppearanceMenu;
    trigger.setAttribute?.('aria-expanded', String(open));
  });
  const host = $('[data-appearance-overlay]');
  if (host) host.innerHTML = appearanceMenuMarkup();
  positionAppearanceMenu();
}
function openAppearanceMenu(key) {
  if (!APPEARANCE_MENUS[key]) return;
  state.openAppearanceMenu = key;
  syncAppearanceMenu();
  const menu = $('[data-appearance-menu]');
  (menu?.querySelector?.('[data-appearance-option].selected:not(:disabled)') || menu?.querySelector?.('[data-appearance-option]:not(:disabled)'))?.focus?.();
}
function closeAppearanceMenu() {
  if (!state.openAppearanceMenu) return;
  state.openAppearanceMenu = '';
  syncAppearanceMenu();
}
function toggleAppearanceMenu(key) {
  if (!APPEARANCE_MENUS[key]) return;
  if (state.openAppearanceMenu === key) closeAppearanceMenu();
  else openAppearanceMenu(key);
}
function selectAppearanceOption(key, value) {
  const config = APPEARANCE_MENUS[key];
  if (!config) return;
  config.set(value);
  state.openAppearanceMenu = '';
  syncAppearanceMenu();
}
function setThemeMode(value) {
  state.themeMode = normalizeThemeMode(value);
  if (state.themeMode === 'system') localStorage.removeItem('abp-theme');
  else localStorage.setItem('abp-theme', state.themeMode);
  applyTheme();
}
const handleSystemThemeChange = () => { if (state.themeMode === 'system') applyTheme(); };
function watchSystemTheme() {
  const query = systemThemeQuery;
  if (!query) return;
  if (typeof query.addEventListener === 'function') query.addEventListener('change', handleSystemThemeChange);
  else if (typeof query.addListener === 'function') query.addListener(handleSystemThemeChange);
}
function setAccent(value) {
  state.accent = normalizeAccent(value);
  localStorage.setItem('abp-accent', state.accent);
  applyTheme();
}
function setUiStyle() {
  state.uiStyle = 'miuix';
  localStorage.removeItem('abp-ui-style');
  applyTheme();
}
function setFontScale(value) {
  state.fontScale = normalizeFontScale(value);
  if (state.fontScale === '14') localStorage.removeItem('abp-font-scale');
  else localStorage.setItem('abp-font-scale', state.fontScale);
  applyTheme();
}
function connectionIndicatorMarkup() {
  const connected = Boolean(state.status) && !state.error;
  const errored = Boolean(state.error);
  const tone = connected ? 'connected' : errored ? 'warn' : 'loading';
  const dotTone = connected ? 'on' : errored ? 'warn' : 'loading';
  const label = errored ? '连接异常' : connected ? '' : '读取中';
  return `<span class="conn-state ${tone}" data-conn-state><i class="dot ${dotTone}" aria-hidden="true"></i><span class="conn-label" data-conn-label${label ? '' : ' hidden'}>${esc(label)}</span></span>`;
}
function syncDeviceTag() {
  const connected = Boolean(state.status) && !state.error;
  const errored = Boolean(state.error);
  const label = errored ? '连接异常' : connected ? '' : '读取中';
  $$('[data-conn-state]').forEach(el => {
    el.classList.toggle('connected', connected);
    el.classList.toggle('warn', errored);
    el.classList.toggle('loading', !connected && !errored);
    const dot = $('.dot', el);
    if (dot) dot.className = 'dot ' + (connected ? 'on' : errored ? 'warn' : 'loading');
    const text = $('[data-conn-label]', el);
    if (text) {
      if (text.textContent !== label) text.textContent = label;
      text.hidden = !label;
    }
  });
}
function sideStateText() {
  const s = state.status;
  if (state.error) return '状态读取失败';
  if (!s) return '读取中';
  if (watchdogFuseActive(s)) return '已熔断';
  if (watchdogRebootRequired(s)) return '需重启';
  if (s.state === 'active') return '防护已连接';
  if (s.state === 'paused') return '服务已停止';
  if (s.state === 'bypassed') {
    return s.dns_takeover === 'off' ? '系统接管已关闭' : takeoverText(s);
  }
  return '检查服务状态';
}
function layout(content) {
  applyTheme();
  const sideLoading = !state.status && !state.error;
  const sideDot = state.status?.state === 'active' && !state.error && !watchdogFuseActive(state.status) ? 'on' : sideLoading ? 'loading' : 'warn';
  const sideState = sideStateText();
  const app = $('#app .app');
  if (app) {
    $('#page-content').innerHTML = content;
    syncAppearanceMenu();
    $$('[data-nav]').forEach(button => {
      const selected = button.dataset.nav === state.page;
      button.classList.toggle('selected', selected);
      button.setAttribute('aria-current', selected ? 'page' : 'false');
    });
    $('.breadcrumb b').textContent = pages[state.page];
    const sideLabel = $('.side-footer strong');
    sideLabel.innerHTML = `<span class="dot ${sideDot}"></span> ${sideState}`;
    $('.side-footer p').textContent = state.error ? '请通过支持 Root 接口的管理器或 WebUI 宿主打开本模块。' : '状态来自模块与 AdBlockPro DNS 后端实时查询。';
    syncDeviceTag();
    syncNoticeBell();
    syncNavFeedbackBadge();
    return;
  }
  $('#app').innerHTML = `<div class="app"><aside class="sidebar"><div class="brand"><span class="brand-mark">${icon('shield')}</span><div><div class="brand-title">AdBlock Pro</div><div class="brand-sub">Root · DNS 过滤</div></div></div><nav class="side-nav" aria-label="主导航">${nav()}</nav><div class="side-footer"><strong><span class="dot ${sideDot}"></span> ${sideState}</strong><p>${state.error ? '请通过支持 Root 接口的管理器或 WebUI 宿主打开本模块。' : '状态来自模块与 AdBlockPro DNS 后端实时查询。'}</p></div></aside><main class="container"><header class="topbar"><div class="breadcrumb">AdBlock Pro ${connectionIndicatorMarkup()} <span style="padding:0 7px">/</span><b>${pages[state.page]}</b></div><div class="mobile-brand"><span class="brand-mark">${icon('shield')}</span>AdBlock Pro ${connectionIndicatorMarkup()}</div><div class="top-actions">${noticeBellMarkup()}<button class="theme-btn" data-action="theme" aria-label="${themeShortcutLabel()}" title="${themeShortcutLabel()}">${icon(state.theme === 'dark' ? 'sun' : 'moon')}</button></div></header><div id="job-banner" class="job-banner" role="region" aria-label="后台任务状态" hidden></div><div id="page-content">${content}</div></main><nav class="mobile-nav" aria-label="移动端导航">${nav(true)}</nav></div>`;
}
function watchdogRebootRequired(s = state.status) {
  return s?.dns_health === 'vpn_resume_wait' && s?.watchdog_running === '0';
}
function watchdogFuseActive(s = state.status) {
  return (s?.watchdog_tripped === '1' || s?.watchdog_tripped === 'true') && s?.dns_core_running !== '1';
}
function summaryText() {
  const s = state.status;
  if (state.error) return ['设备状态暂不可用', '请检查管理器的 Root WebUI 连接。', 'error'];
  if (!s) return ['正在读取设备状态', '', 'pending'];
  if (watchdogFuseActive(s)) {
    const reason = s.watchdog_fuse_reason || '连续异常退出';
    return ['核心已熔断降级', `已自动恢复直连以防断网（${reason}），已停止自动重试，请查看日志后手动重启核心。`, 'error'];
  }
  if (s.dns_core_running === '0' || s.state === 'paused') return ['DNS 核心已停止', '', 'off'];
  if (s.dns_health === 'listener_failed' || s.dns_listener === '0') return ['DNS 监听异常', '请在环境诊断中检查监听端口。', 'error'];
  if (s.dns_health === 'api_failed') return ['DNS 管理接口异常', '请查看环境诊断。', 'error'];
  if (s.dns_health === 'takeover_state_unknown' || s.dns_redirect === 'unknown') return ['接管状态未知', '请在环境诊断中检查防火墙规则。', 'error'];
  if (s.dns_health === 'takeover_cleanup_pending') return ['接管尚未清理', '重定向仍在，请检查后再停止核心。', 'error'];
  if (s.dns_health === 'vpn_paused') {
    const proxy = { netproxy_tun: 'NetProxy（TUN）', netproxy_ebpf: 'NetProxy（eBPF）' }[s.vpn_compat_state] || 'VPN 接口';
    return ['DNS 接管已旁路', `${proxy} 已连接，停止并稳定约 15 秒后按设置恢复。`, 'bypass'];
  }
  if (s.dns_health === 'vpn_state_unknown') return ['代理状态未知', '已临时旁路 DNS 接管。', 'bypass'];
  if (s.dns_health === 'vpn_resume_wait') {
    if (s.watchdog_running === '0') return ['需重启手机以恢复接管', '模块更新后守护进程未运行，自动恢复倒计时不会生效，请重启手机完成更新。', 'bypass'];
    return ['正在等待恢复接管', '代理停止并稳定约 15 秒后恢复。', 'bypass'];
  }
  if (s.dns_health === 'vpn_compat_error') return ['VPN 自动兼容异常', '请查看运行日志与环境诊断。', 'error'];
  if (s.dns_health === 'wifi_paused') return ['可信 Wi-Fi 已暂停', '已自动让出 DNS 接管，离开可信 Wi-Fi 后按设置恢复。', 'bypass'];
  if (s.dns_health === 'wifi_resume_wait') return ['正在等待恢复接管', '已离开可信 Wi-Fi，稳定后自动恢复 DNS 接管。', 'bypass'];
  if (s.dns_health === 'wifi_compat_error') return ['可信 Wi-Fi 兼容异常', '请查看运行日志与环境诊断。', 'error'];
  if (s.dns_takeover === 'off') return ['已关闭系统接管', 'DNS 核心仍在运行。', 'off'];
  if (s.dns_health === 'takeover_unknown') return ['接管设置无法读取', '请查看环境诊断。', 'error'];
  if (s.dns_redirect === '0') return ['DNS 接管未成功', '请在环境诊断中检查重定向。', 'error'];
  if (s.state === 'degraded') return ['DNS 服务未就绪', '请检查监听端口和接管状态。', 'error'];
  if (s.filtering_enabled === 'false') return ['过滤已暂停', 'DNS 解析仍在运行。', 'off'];
  const enabled = s.filtering_enabled === 'true' && s.dns_takeover === 'on' && s.dns_redirect === '1';
  return ['广告防护已开启', enabled ? '广告过滤和系统 DNS 接管均已启用。' : '', 'active'];
}
function statusIcon(tone) {
  return ({ active: 'shield', off: 'power', error: 'activity', bypass: 'globe', pending: 'info' })[tone] || 'info';
}
function coreRunning(s = state.status) {
  return s?.dns_core_running !== undefined ? s.dns_core_running === '1'
    : ['active', 'degraded', 'bypassed'].includes(s?.state);
}
function redirectText(s) {
  return s?.dns_redirect === '1' ? '已应用' : s?.dns_redirect === '0' ? '未应用' : '状态未知';
}
function takeoverText(s) {
  if (watchdogFuseActive(s)) return '已熔断';
  if (s?.dns_redirect === '1') return '重定向已应用';
  if (s?.dns_health === 'vpn_paused') return s.vpn_compat_state?.startsWith('netproxy_') ? 'NetProxy 下暂停' : 'VPN 下暂停';
  if (s?.dns_health === 'wifi_paused') return '可信 Wi-Fi 下暂停';
  if (s?.dns_health === 'vpn_state_unknown') return '状态未知，已旁路';
  if (s?.dns_health === 'vpn_resume_wait') return watchdogRebootRequired(s) ? '需重启' : '等待恢复';
  if (s?.dns_health === 'wifi_resume_wait') return '等待恢复';
  if (s?.dns_health === 'vpn_compat_error') return '自动旁路状态异常';
  if (s?.dns_health === 'wifi_compat_error') return '可信 Wi-Fi 兼容异常';
  return s?.dns_redirect === '0' && s?.dns_takeover === 'off' ? '主动关闭' : `重定向${redirectText(s)}`;
}
function blockedTotal(stats) {
  const raw = stats?.num_blocked_filtering;
  if (typeof raw === 'number') return Number.isInteger(raw) && raw >= 0 ? raw : null;
  return /^\d+$/.test(String(raw ?? '')) ? Number(raw) : null;
}
function avgLatencyMs(stats) {
  const raw = Number(stats?.avg_processing_time);
  if (!Number.isFinite(raw) || raw <= 0) return '';
  return raw < 0.001 ? '< 1 ms' : `${Math.round(raw * 1000)} ms`;
}
function heroBadgeLabel(tone, s = state.status) {
  if (watchdogFuseActive(s)) return '已熔断';
  if (watchdogRebootRequired(s)) return '需重启';
  return ({ active: '防护运行中', bypass: '旁路暂停中', off: '防护未开启', error: '状态异常', pending: '读取状态' })[tone] || '状态检查';
}
function heroCrest(kind) {
  const path = icons[kind] || icons.info;
  return `<svg class="hero-crest" aria-hidden="true" viewBox="0 0 220 180" fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round">
      <circle cx="110" cy="90" r="84" stroke-width="1.2" opacity=".18"/>
      <circle cx="110" cy="90" r="84" stroke-width="1.4" stroke-dasharray="3 11" opacity=".32"/>
      <circle cx="110" cy="90" r="62" stroke-width="1.6" opacity=".26"/>
      <path d="M110 12a78 78 0 0 1 69 41" stroke-width="5" opacity=".2"/>
      <path d="M110 168a78 78 0 0 1-69-41" stroke-width="5" opacity=".2"/>
      <path d="M110 28a62 62 0 0 1 55 33" stroke-width="4" opacity=".28"/>
      <g transform="translate(80 60) scale(2.5)" stroke-width="1.5" opacity=".9">${path}</g>
    </svg>`;
}
function topBlockedDomains(stats) {
  const raw = stats?.top_blocked_domains;
  if (!Array.isArray(raw)) return [];
  const merged = new Map();
  for (const item of raw) {
    if (!item || typeof item !== 'object') continue;
    for (const [k, v] of Object.entries(item)) {
      const domain = String(k || '').trim().toLowerCase().replace(/\.+$/, '');
      const count = Number(v);
      if (domain && Number.isFinite(count) && count > 0) {
        merged.set(domain, (merged.get(domain) || 0) + count);
      }
    }
  }
  return [...merged.entries()]
    .map(([domain, count]) => ({ domain, count }))
    .sort((a, b) => b.count - a.count)
    .slice(0, 30);
}
function heroChipsMarkup(s) {
  const chips = [];
  const blocked = String(s?.blocked ?? '');
  if (/^\d+$/.test(blocked) && Number(blocked) > 0) chips.push(`<span class="hero-chip">${esc(`${fmt(s.blocked)} 条规则`)}</span>`);
  if (s) chips.push(`<span class="hero-chip">${esc(s.dns_redirect === '1' ? 'DNS 已接管' : takeoverText(s))}</span>`);
  if (topBlockedDomains(s?.dns_stats_json).length > 0) {
    chips.push('<button type="button" class="hero-chip hero-chip-action" data-action="top-blocked-open">拦截排行 ›</button>');
  }
  return chips.join('');
}
// Android Private DNS (DoT/DoH) sends queries past the module. The mode comes
// from `bindhosts.sh --status`; only a real non-off mode raises the banner.
function privateDnsBanner(s = state.status) {
  const mode = s?.private_dns_mode;
  if (mode !== 'opportunistic' && mode !== 'hostname') return '';
  const detail = mode === 'hostname'
    ? '系统私人 DNS 指定了加密解析服务器，应用查询会绕过本模块过滤器。'
    : '系统私人 DNS 处于自动模式，部分应用会改用加密解析，绕过本模块。';
  return `<div class="notice warn private-dns" role="alert">${icon('info')}<span><b>系统私人 DNS 已开启。</b>${esc(detail)}关闭后过滤才能覆盖全部应用。<button class="btn btn-plain" data-action="disable-private-dns" ${state.busy ? 'disabled' : ''}>一键关闭系统私人 DNS</button></span></div>`;
}
function retryStormBanner(s = state.status) {
  const raw = Array.isArray(s?.dns_stats_json?.retry_storms) ? s.dns_stats_json.retry_storms : [];
  const storms = raw.filter(item => {
    if (!item || typeof item.domain !== 'string' || !item.domain || !(Number(item.count) > 0)) return false;
    const uid = Number.isSafeInteger(Number(item.uid)) && Number(item.uid) > 0 ? Number(item.uid) : 0;
    return !state.dismissedStormKeys.has(`${uid}:${item.domain}`);
  });
  const top = storms[0];
  if (!top) return '';
  const uid = Number.isSafeInteger(Number(top.uid)) && Number(top.uid) > 0 ? Number(top.uid) : 0;
  const stormKey = `${uid}:${top.domain}`;
  const subject = uid > 0 ? `UID ${uid}` : '某应用';
  const windowSec = Number.isFinite(Number(top.window_seconds)) && Number(top.window_seconds) > 0 ? Number(top.window_seconds) : 60;
  const extra = storms.length > 1 ? `（另有 ${storms.length - 1} 项）` : '';
  return `<div class="notice warn retry-storm-banner" role="alert">${icon('info')}<span><b>检测到高频重试（可能增加耗电）。</b>${esc(subject)} 近 ${windowSec} 秒重复请求被拦域名 <code>${esc(top.domain)}</code> 共 ${fmt(Number(top.count))} 次${esc(extra)}。可到「设置 → 拦截与缓存策略」切换响应模式（如 NXDOMAIN）或查看日志。<button type="button" class="btn btn-plain" data-action="dismiss-retry-storm" data-storm-key="${esc(stormKey)}">暂不提醒</button></span></div>`;
}

// ------------------------------------------------------------ notices ----
// The channel itself lives in the module (scripts/notice.sh, fetched through
// bin/curl inside the Root shell). The page only renders the already filtered
// JSON and never performs a network request of its own.
const NOTICE_MAX = 3;
const NOTICE_ID = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
const HTTPS_URL = /^https:\/\/[^\s"'`<>]+$/;

function parseNoticeList(stdout, max = NOTICE_MAX) {
  const lines = String(stdout ?? '').trim().split(/\r?\n/).filter(Boolean);
  const last = lines[lines.length - 1] || '';
  let doc;
  try { doc = JSON.parse(last); } catch { return []; }
  if (!doc || doc.schema_version !== 1 || !Array.isArray(doc.notices)) return [];
  const seen = new Set();
  const notices = [];
  for (const item of doc.notices) {
    if (!item || typeof item !== 'object') continue;
    if (!NOTICE_ID.test(String(item.id ?? '')) || seen.has(item.id)) continue;
    if (item.type !== 'maintenance' && item.type !== 'poll') continue;
    if (typeof item.title !== 'string' || !item.title.trim() || item.title.length > 120) continue;
    seen.add(item.id);
    notices.push({
      id: item.id,
      type: item.type,
      title: item.title.trim(),
      body: typeof item.body === 'string' && item.body.length <= 1000 ? item.body : '',
      url: typeof item.url === 'string' && item.url.length <= 300 ? item.url : '',
      priority: item.priority === 'high' ? 'high' : 'normal',
      read: item.read === true,
    });
    if (notices.length >= max) break;
  }
  return notices;
}
function noticeKindLabel(item) {
  return item?.type === 'poll' ? '功能投票' : '维护公告';
}
function noticeBellMarkup(notices = state.notices) {
  const unread = Array.isArray(notices) ? notices.filter(item => item && NOTICE_ID.test(String(item.id ?? ''))).length : 0;
  const label = unread ? `维护公告（${unread} 条未读）` : '暂无新公告';
  return `<button type="button" class="notice-bell${unread ? ' has-unread' : ''}" id="notice-bell-btn" data-action="notice-bell" aria-label="${label}" title="${label}">${icon('bell')}<span class="notice-bell-dot" id="notice-bell-dot"${unread ? '' : ' hidden'} aria-hidden="true"></span></button>`;
}
function syncNoticeBell() {
  const unread = Array.isArray(state.notices) && state.notices.length > 0;
  const dot = $('#notice-bell-dot');
  if (dot) dot.hidden = !unread;
  const bell = $('#notice-bell-btn');
  if (!bell) return;
  bell.classList?.toggle('has-unread', unread);
  bell.setAttribute?.('aria-label', unread ? `维护公告（${state.notices.length} 条未读）` : '暂无新公告');
  bell.setAttribute?.('title', unread ? `${state.notices.length} 条未读公告` : '暂无新公告');
}
function noticeModalMarkup(item = state.notices[state.noticeIndex]) {
  if (!item) return '';
  const total = state.notices.length;
  const position = Math.min(state.noticeIndex + 1, Math.max(total, 1));
  const more = total > 1;
  const ackLabel = more ? '下一条' : '我知道了';
  const hasLink = HTTPS_URL.test(String(item.url ?? ''));
  const linkLabel = item.type === 'poll' ? '前往参与' : '查看详情';
  const ack = `<button type="button" class="notice-action ${hasLink ? 'notice-action-muted' : 'notice-action-primary'}" data-action="notice-ack" data-notice-id="${esc(item.id)}">${ackLabel}</button>`;
  const link = hasLink
    ? `<button type="button" class="notice-action notice-action-primary" data-action="notice-link" data-notice-id="${esc(item.id)}">${linkLabel} ↗</button>`
    : '';
  const counter = more ? `<span class="notice-counter">${position} / ${total}</span>` : '';
  const body = item.body ? `<p class="notice-text">${esc(item.body)}</p>` : '';
  return `<div class="notice-card"><header class="notice-head"><span class="notice-eyebrow"><span class="notice-eyebrow-dot" aria-hidden="true"></span>${esc(noticeKindLabel(item))}</span>${counter}</header><div class="notice-body"><h2 class="notice-title" id="notice-modal-title">${esc(item.title)}</h2>${body}</div><footer class="notice-actions">${ack}${link}</footer></div>`;
}
function openNoticeModal(index = 0) {
  const total = state.notices.length;
  if (!total) { closeNoticeModal(); return; }
  state.noticeIndex = Math.max(0, Math.min(Number(index) || 0, total - 1));
  state.noticeOpen = true;
  const dialog = $('#notice-modal');
  if (!dialog) return;
  restoreToastToBody();
  dialog.innerHTML = noticeModalMarkup();
  if (!dialog.open) {
    if (typeof dialog.showModal === 'function') dialog.showModal();
    else dialog.open = true;
  }
  setModalOpen(true);
}
function closeNoticeModal() {
  state.noticeOpen = false;
  state.noticeHistoryMode = false;
  state.noticeIndex = 0;
  const dialog = $('#notice-modal');
  if (!dialog) return;
  if (dialog.open && typeof dialog.close === 'function') dialog.close();
  else dialog.open = false;
  restoreToastToBody();
  dialog.innerHTML = '';
  syncModalOpenClass();
}
function noticeHistoryModalMarkup() {
  const list = Array.isArray(state.noticeHistory) ? state.noticeHistory : [];
  const loading = Boolean(state.noticeHistoryLoading);
  const body = loading && !list.length
    ? '<p class="notice-text">正在读取历史公告…</p>'
    : !list.length
      ? '<p class="notice-text">暂无公告记录，可点击下方「刷新」重新拉取。</p>'
      : `<div class="notice-history-list">${list.map(item => {
          const hasLink = HTTPS_URL.test(String(item.url ?? ''));
          const linkLabel = item.type === 'poll' ? '前往参与 ↗' : '查看详情 ↗';
          const statusTag = item.read ? '<span class="tag">已读</span>' : '<span class="tag accent">未读</span>';
          return `<article class="notice-history-item">
            <div class="notice-history-meta"><span class="notice-eyebrow"><span class="notice-eyebrow-dot" aria-hidden="true"></span>${esc(noticeKindLabel(item))}</span>${statusTag}</div>
            <h3 class="notice-history-title">${esc(item.title)}</h3>
            ${item.body ? `<p class="notice-text">${esc(item.body)}</p>` : ''}
            ${hasLink ? `<div class="notice-history-links"><button type="button" class="notice-action notice-action-primary" data-action="notice-history-link" data-url="${esc(item.url)}" data-notice-id="${esc(item.id)}">${linkLabel}</button></div>` : ''}
          </article>`;
        }).join('')}</div>`;
  return `<div class="notice-card notice-history-card"><header class="notice-head"><span class="notice-eyebrow"><span class="notice-eyebrow-dot" aria-hidden="true"></span>公告与历史通知</span><button type="button" class="notice-action notice-action-muted" data-action="notice-history-refresh"${loading ? ' disabled' : ''}>${loading ? '刷新中…' : '刷新'}</button></header><div class="notice-body">${body}</div><footer class="notice-actions"><button type="button" class="notice-action notice-action-primary" data-action="notice-history-close">关闭</button></footer></div>`;
}
function renderNoticeModal() {
  const dialog = $('#notice-modal');
  if (!dialog) return;
  if (state.noticeHistoryMode) {
    restoreToastToBody();
    dialog.innerHTML = noticeHistoryModalMarkup();
    if (state.noticeOpen && !dialog.open) {
      if (typeof dialog.showModal === 'function') dialog.showModal();
      else dialog.open = true;
    }
    if (state.noticeOpen) setModalOpen(true);
    return;
  }
  if (!state.notices.length) { closeNoticeModal(); return; }
  state.noticeIndex = Math.max(0, Math.min(state.noticeIndex, state.notices.length - 1));
  restoreToastToBody();
  dialog.innerHTML = noticeModalMarkup();
  if (state.noticeOpen && !dialog.open) {
    if (typeof dialog.showModal === 'function') dialog.showModal();
    else dialog.open = true;
  }
  if (state.noticeOpen) setModalOpen(true);
}
function maybeAutoOpenNotice() {
  if (state.noticeAutoOpened || state.noticeOpen || !state.notices.length) return;
  const index = state.notices.findIndex(item => item.priority === 'high');
  if (index < 0) return;
  state.noticeAutoOpened = true;
  openNoticeModal(index);
}
let noticeHistoryRequestId = 0;
async function loadNoticeHistory(force = false) {
  const requestId = ++noticeHistoryRequestId;
  state.noticeHistoryLoading = true;
  if (state.noticeOpen && state.noticeHistoryMode) renderNoticeModal();
  try {
    const result = await exec(`${COMMAND} --notice ${force ? 'history-refresh' : 'history'}`);
    if (requestId !== noticeHistoryRequestId) return;
    if (Number(result?.errno) === 0) {
      const items = parseNoticeList(result.stdout, 10);
      state.noticeHistory = items;
      state.notices = items.filter(item => !item.read).slice(0, NOTICE_MAX);
      syncNoticeBell();
    }
  } catch {
    if (requestId === noticeHistoryRequestId && !Array.isArray(state.noticeHistory)) state.noticeHistory = [];
  } finally {
    if (requestId === noticeHistoryRequestId) state.noticeHistoryLoading = false;
  }
  if (requestId === noticeHistoryRequestId && state.noticeOpen && state.noticeHistoryMode) renderNoticeModal();
}
function openNoticeFromBell() {
  state.noticeHistoryMode = true;
  state.noticeOpen = true;
  if (!Array.isArray(state.noticeHistory)) state.noticeHistory = state.notices.map(item => ({ ...item, read: false }));
  renderNoticeModal();
  void loadNoticeHistory(false);
}
function handleNoticeBackdrop(event) {
  const dialog = $('#notice-modal');
  if (!dialog || !state.noticeOpen || event?.target !== dialog) return false;
  closeNoticeModal();
  return true;
}
let noticeRequestId = 0;
async function loadNotices(force = false) {
  const requestId = ++noticeRequestId;
  state.noticeBusy = true;
  try {
    const result = await exec(`${COMMAND} --notice ${force ? 'refresh' : 'list'}`);
    if (requestId !== noticeRequestId) return;
    state.notices = Number(result?.errno) === 0 ? parseNoticeList(result.stdout) : [];
    state.noticesLoaded = true;
  } catch {
    if (requestId === noticeRequestId) { state.notices = []; state.noticesLoaded = true; }
  } finally {
    if (requestId === noticeRequestId) state.noticeBusy = false;
  }
  if (requestId !== noticeRequestId) return;
  syncNoticeBell();
  if (state.noticeOpen) renderNoticeModal();
  if (state.page === 'home') maybeAutoOpenNotice();
}
async function dismissNotice(id) {
  if (!NOTICE_ID.test(String(id ?? ''))) return false;
  const previous = state.notices;
  const previousHistory = Array.isArray(state.noticeHistory) ? state.noticeHistory : null;
  state.notices = state.notices.filter(item => item.id !== id);
  if (previousHistory) state.noticeHistory = previousHistory.map(item => (item.id === id ? { ...item, read: true } : item));
  syncNoticeBell();
  if (state.noticeHistoryMode || state.notices.length) renderNoticeModal();
  else if (state.noticeOpen) {
    const dialog = $('#notice-modal');
    if (dialog) { restoreToastToBody(); dialog.innerHTML = ''; }
  }
  try {
    const result = await exec(`${COMMAND} --notice dismiss ${shellArg(id)}`);
    if (Number(result?.errno) === 0) state.notices = parseNoticeList(result.stdout);
    else { state.notices = previous; if (previousHistory) state.noticeHistory = previousHistory; toast('忽略公告失败，请稍后重试'); }
  } catch {
    state.notices = previous;
    if (previousHistory) state.noticeHistory = previousHistory;
    toast('忽略公告失败，请稍后重试');
  }
  syncNoticeBell();
  renderNoticeModal();
  return !state.notices.some(item => item.id === id);
}
async function acknowledgeNotice(id) {
  const ok = await dismissNotice(id);
  if (!ok) { renderNoticeModal(); return; }
  if (!state.notices.length) { closeNoticeModal(); return; }
  state.noticeIndex = Math.min(state.noticeIndex, state.notices.length - 1);
  openNoticeModal(state.noticeIndex);
}
async function followNotice(id) {
  const item = state.notices.find(notice => notice.id === id);
  if (!item) return;
  if (!HTTPS_URL.test(String(item.url ?? ''))) { await acknowledgeNotice(id); return; }
  const url = item.url;
  const ok = await dismissNotice(id);
  if (ok) {
    if (state.notices.length) openNoticeModal(Math.min(state.noticeIndex, state.notices.length - 1));
    else closeNoticeModal();
  }
  try { await openExternalUrl(url, '公告链接', { notice: true }); }
  catch { toast('无法打开公告链接'); }
}
function queryTotal(stats) {
  if (!stats) return null;
  if (Number.isFinite(Number(stats.num_dns_queries))) return Number(stats.num_dns_queries);
  const values = stats.dns_queries;
  if (Array.isArray(values)) return values.reduce((sum, item) => sum + (Number(item) || 0), 0);
  if (values && typeof values === 'object') return Object.values(values).reduce((sum, item) => sum + (Number(item) || 0), 0);
  return null;
}
function blockRateText(stats) {
  const queries = queryTotal(stats);
  if (queries === null || queries <= 0) return '等待查询统计';
  return '本周累计 DNS 解析请求';
}
function sampleClock(seconds) {
  const value = Number(seconds);
  if (!Number.isFinite(value) || value <= 0) return '';
  const date = new Date(value * 1000);
  return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`;
}
function memoryView(s = state.status) {
  const rss = Number(s?.dns_rss_kb), pss = Number(s?.dns_pss_kb);
  if (!Number.isFinite(rss) || rss <= 0 || (Number.isFinite(pss) && pss > rss))
    return { value: '—', label: 'RSS 无法读取 · 可尝试环境检测' };
  const sampled = s?.dns_mem_source === 'rollup_sample' || s?.dns_mem_source === 'smaps_rollup';
  if (!sampled) return { value: (rss / 1024).toFixed(1), label: 'RSS 估计 · 环境检测可精确采样' };
  const clock = sampleClock(s.dns_mem_sampled_at);
  const suffix = clock ? ` · ${clock} 采样` : '';
  return {
    value: (rss / 1024).toFixed(1),
    label: pss > 0 ? `PSS ${(pss / 1024).toFixed(1)} MB${suffix}` : `RSS 采样${suffix}`,
  };
}
function takeoverModeText(s) {
  if (!s) return '读取中';
  if (['vpn_paused', 'vpn_state_unknown', 'vpn_resume_wait', 'wifi_paused', 'wifi_resume_wait'].includes(s.dns_health) || s.dns_takeover === 'off') return '已暂停';
  if (s.dns_health === 'takeover_state_unknown' || s.dns_redirect === 'unknown') return '接管状态未知';
  if (s.dns_redirect === '1') return (state.appFilterExcluded || []).length ? '分应用 TPROXY 接管中' : '全局 IPv4 重定向';
  return '尚未接管';
}
function loadedRuleCount(status) {
  if (!status || status.dns_core_running === '0' || status.dns_health === 'api_failed') return '—';
  return /^\d+$/.test(String(status.blocked ?? '')) ? fmt(status.blocked) : '—';
}
function homePage() {
  const s = state.status;
  const [title, subtitle, tone] = summaryText();
  const kind = statusIcon(tone);
  const stats = s?.dns_stats_json || null;
  const queryCount = queryTotal(stats);
  const memory = memoryView(s);
  const blockedCount = blockedTotal(stats);
  const showBlocked = tone === 'active' && blockedCount !== null;
  const hasTopBlocked = topBlockedDomains(stats).length > 0;
  const chips = heroChipsMarkup(s);
  return `${heading('总览')}
    <div class="stack">
      ${privateDnsBanner(s)}
      <div data-retry-storm-slot>${retryStormBanner(s)}</div>
      <section class="panel hero" data-tone="${tone}" aria-labelledby="overview-status">
        <span class="hero-symbol" data-kind="${kind}" aria-hidden="true">${heroCrest(kind)}</span>
        <div class="hero-top">
          <span class="hero-badge"><i class="hero-dot" aria-hidden="true"></i><span data-hero-badge>${esc(heroBadgeLabel(tone))}</span></span>
          <div class="hero-control"><span class="hero-switch-label" aria-hidden="true">广告过滤</span>${toggle('filtering', s?.filtering_enabled === 'true', '广告规则过滤')}</div>
        </div>
        <div class="hero-content">
          <div class="hero-stat${hasTopBlocked ? ' hero-stat-clickable' : ''}" data-hero-stat${hasTopBlocked ? ' data-action="top-blocked-open" role="button" tabindex="0"' : ''}${showBlocked ? '' : ' hidden'}><strong style="font-variant-numeric:tabular-nums">${showBlocked ? fmt(blockedCount) : ''}</strong><span>本周已拦截广告</span></div>
          <h2 id="overview-status" class="hero-title${showBlocked ? ' hero-title-sr' : ''}">${esc(title)}</h2>
          <p class="hero-sub"${subtitle ? '' : ' hidden'}>${esc(subtitle)}</p>
          <div class="hero-chips" data-hero-chips${chips ? '' : ' hidden'}>${chips}</div>
        </div>
      </section>
      <section class="metrics" aria-label="设备实时统计"><div class="metric"><div class="metric-label"><span class="inline-icon">${icon('globe')}DNS 查询统计</span></div><div class="metric-value">${queryCount === null ? '—' : fmt(queryCount)}</div><div class="metric-foot" data-query-foot>${esc(blockRateText(stats))}</div></div><div class="metric"><div class="metric-label"><span class="inline-icon">${icon('server')}DNS 核心内存</span></div><div class="metric-value">${memory.value} <span class="metric-unit">MB</span></div><div class="metric-foot" data-memory-foot>${esc(memory.label)}</div></div></section>
      <div class="twocol"><section class="home-shortcuts" aria-labelledby="home-shortcuts-title"><h2 id="home-shortcuts-title" class="section-title group-title">快捷操作</h2><div class="action-list m3-group">
        ${actionRow('rules', '规则订阅', '管理来源与更新', 'data-nav="rules"')}
        ${actionRow('globe', '域名观察', '选择应用并记录请求', 'data-action="observe-shortcut"')}
        ${actionRow('activity', '环境诊断', '检查 DNS 与接管', 'data-action="diagnose"')}
      </div></section>
      <section data-service-status><h2 class="section-title group-title">服务状态</h2><div class="rows m3-group service-card">${row('server', 'AdBlockPro DNS', '本地 DNS 过滤核心', tag(coreRunning(s) ? '运行中' : s ? '已停止' : '未知', coreRunning(s) ? 'accent' : 'yellow'))}${row('globe', '系统 DNS 接管', takeoverModeText(s), tag(takeoverText(s), s?.dns_redirect === '1' ? 'accent' : 'yellow'))}${row('refresh', '最近规则更新', '', `<span class="service-updated" data-recent-update>${esc(s ? when(s.last_update) : '读取中')}</span>`)}</div></section></div>
      ${companionHomeBannerMarkup()}
    </div>`;
}
function sourceRows() {
  return '';
}
function sigHash(text) {
  let h = 2166136261;
  for (let i = 0; i < text.length; i++) h = Math.imul(h ^ text.charCodeAt(i), 16777619);
  return (h >>> 0).toString(36);
}
function parseCatalogJson(raw) {
  let data;
  try { data = JSON.parse(raw); } catch { throw new Error('推荐目录格式无效'); }
  if (!data || typeof data !== 'object' || Array.isArray(data) || data.schemaVersion !== 1 || !Number.isInteger(data.revision) || data.revision <= 0 || !Array.isArray(data.items) || !data.items.length || data.items.length > 64) {
    throw new Error('推荐目录版本或结构无效');
  }
  const seenIds = new Set();
  const seenUrls = new Set();
  for (const item of data.items) {
    if (!item || typeof item !== 'object' || Array.isArray(item)) throw new Error('推荐目录条目无效');
    if (typeof item.id !== 'string' || !/^[a-z0-9][a-z0-9-]{0,31}$/.test(item.id) || seenIds.has(item.id)) throw new Error('推荐目录存在无效或重复 ID');
    seenIds.add(item.id);
    for (const field of ['name', 'category', 'description', 'format', 'source']) {
      if (typeof item[field] !== 'string' || !item[field].trim() || item[field].length > 256) throw new Error('推荐目录字段无效');
    }
    if (item.listType !== 'block') throw new Error('推荐目录类型不受支持');
    if (item.format !== 'adblock-dns' && item.format !== 'domain-list') throw new Error('推荐目录格式不受支持');
    if (typeof item.url !== 'string' || seenUrls.has(item.url)) throw new Error('推荐目录存在重复地址');
    seenUrls.add(item.url);
    if (item.special === 'shared') {
      if (item.url !== 'shared') throw new Error('共享规则条目地址无效');
    } else if (item.special || !/^https:\/\/[^\s|"'`$]+$/.test(item.url) || item.url.length > 1200) {
      throw new Error('推荐目录包含非法链接');
    }
  }
  return data;
}
const BRAND_PATTERN = /^[a-z0-9][a-z0-9-]{0,31}$/;
function catalogDeviceBrand() {
  const raw = String(state.status?.device_brand || '').trim().toLowerCase();
  return BRAND_PATTERN.test(raw) ? raw : '';
}
function catalogBrandMatches(item, brand = catalogDeviceBrand()) {
  return Boolean(brand && item && Array.isArray(item.brands) && item.brands.includes(brand));
}
function sortCatalogItems(items) {
  const brand = catalogDeviceBrand();
  if (!brand) return items;
  const matched = [], rest = [];
  for (const item of items) (catalogBrandMatches(item, brand) ? matched : rest).push(item);
  return matched.length ? [...matched, ...rest] : items;
}
function isFilterStatusReadable(status) {
  // AdBlockPro DNS (Go) serializes empty nil filter slices as JSON null.
  const isFilterList = value => Array.isArray(value) || value === null;
  return Boolean(status && typeof status === 'object' && !Array.isArray(status)
    && Object.prototype.hasOwnProperty.call(status, 'filters')
    && Object.prototype.hasOwnProperty.call(status, 'whitelist_filters')
    && isFilterList(status.filters) && isFilterList(status.whitelist_filters));
}
function needsStatusRecovery(s) {
  if (!s) return Boolean(state.error);
  if (s.dns_core_running === '0') return s.autostart !== 'off';
  return s.dns_health === 'api_failed' || s.dns_health === 'listener_failed';
}
function scheduleStatusRecovery() {
  clearTimeout(statusRetryTimer);
  statusRetryTimer = 0;
  if (state.busy || document.hidden || !needsStatusRecovery(state.status)) {
    if (state.status && !needsStatusRecovery(state.status)) statusRetryCount = 0;
    return;
  }
  if (statusRetryCount >= STATUS_RETRY_MAX) return;
  statusRetryCount += 1;
  statusRetryTimer = setTimeout(() => {
    statusRetryTimer = 0;
    if (!state.busy && !document.hidden) void refreshStatus(true, true);
  }, STATUS_RETRY_MS);
}
function buildUnifiedSubscriptions() {
  const status = state.status?.dns_filter_json;
  const listReadable = isFilterStatusReadable(status);
  const filters = Array.isArray(status?.filters) ? status.filters : [];
  const whitelistFilters = Array.isArray(status?.whitelist_filters) ? status.whitelist_filters : [];
  const rewriteFilters = Array.isArray(status?.rewrite_filters) ? status.rewrite_filters : [];
  const moduleMap = new Map(String(state.status?.module_source_map || '').split('|').filter(Boolean).map(pair => {
    const split = pair.indexOf('\t');
    return split < 0 ? ['', ''] : [pair.slice(0, split), pair.slice(split + 1)];
  }).filter(([source, target]) => source && target));
  const originalByFilter = new Map([...moduleMap].map(([source, target]) => [target, source]));
  const sourceByUrl = new Map((state.sources || []).map(source => [source.url, source]));
  const pendingAddSet = new Set(state.pendingSourceAdds || []);
  const pendingRemoveSet = new Set(state.pendingSourceRemoves || []);
  const pendingReplaceByOld = new Map((state.pendingSourceReplaces || []).map(item => [item.oldUrl, item.newUrl]));
  const items = [];
  const knownUrls = new Set();
  const matchedSourceUrls = new Set();
  if (listReadable) {
    const rawFilters = [
      ...filters.map(filter => ({ ...filter, list: 'block' })),
      ...whitelistFilters.map(filter => ({ ...filter, list: 'allow' })),
      ...rewriteFilters.map(filter => ({ ...filter, list: 'rewrite' })),
    ].filter(filter => {
      const url = String(filter?.url || '');
      return url && !url.endsWith('/adblock-pro-user-rules.txt') && !url.endsWith('/adblock-pro-shared-app-rules.txt');
    });
    for (const filter of rawFilters) {
      const url = String(filter.url);
      const isLocalMirror = (filter.list === 'block' || filter.list === 'rewrite') && originalByFilter.has(url);
      const sourceUrl = isLocalMirror ? originalByFilter.get(url) : '';
      const rawAddress = sourceUrl || url;
      const sourceMeta = sourceUrl ? sourceByUrl.get(sourceUrl) : null;
      const enabled = filter.enabled === true;
      const pendingRemove = Boolean(sourceUrl && pendingRemoveSet.has(sourceUrl));
      const rulesCount = filter.rules_count != null && Number.isFinite(Number(filter.rules_count)) ? Number(filter.rules_count) : null;
      const duplicateRules = filter.duplicate_rules != null && Number.isFinite(Number(filter.duplicate_rules)) && Number(filter.duplicate_rules) > 0 ? Number(filter.duplicate_rules) : 0;
      const filterId = filter.id != null && Number.isSafeInteger(Number(filter.id)) ? String(Number(filter.id)) : '';
      const loadStatus = typeof filter.status === 'string' ? filter.status : '';
      const lastUpdated = typeof filter.last_updated === 'string' && filter.last_updated.trim() ? filter.last_updated.trim() : '';
      knownUrls.add(url);
      if (sourceUrl) {
        knownUrls.add(sourceUrl);
        matchedSourceUrls.add(sourceUrl);
      }
      items.push({
        key: `agh:${filter.list}:${url}`,
        id: filterId,
        url,
        sourceUrl,
        rawAddress,
        sourceId: sourceMeta?.id || '',
        registered: true,
        enabled,
        status: pendingRemove ? 'pending_remove' : enabled ? 'enabled' : 'disabled',
        list: filter.list,
        name: filter.name || sourceMeta?.label || url,
        rulesCount,
        duplicateRules,
        loadStatus,
        lastUpdated,
        origin: isLocalMirror ? 'module' : 'external',
        pendingReplaceTo: sourceUrl ? (pendingReplaceByOld.get(sourceUrl) || '') : '',
      });
    }
  }
  const hiddenPendingReplaceTargets = new Set(
    [...pendingReplaceByOld.entries()]
      .filter(([oldUrl]) => matchedSourceUrls.has(oldUrl))
      .map(([, newUrl]) => newUrl)
  );
  for (const url of pendingAddSet) {
    if (!url || url === 'shared' || matchedSourceUrls.has(url) || pendingRemoveSet.has(url) || hiddenPendingReplaceTargets.has(url)) continue;
    const sourceMeta = sourceByUrl.get(url);
    knownUrls.add(url);
    items.push({
      key: `pending:${url}`,
      url,
      sourceUrl: url,
      rawAddress: url,
      sourceId: sourceMeta?.id || 'custom',
      registered: false,
      enabled: true,
      status: 'pending_add',
      list: sourceMeta?.listType === 'rewrite' ? 'rewrite' : 'block',
      name: sourceMeta?.label || url,
      rulesCount: null,
      lastUpdated: '',
      origin: 'module',
      pendingReplaceTo: '',
    });
  }
  for (const url of pendingRemoveSet) {
    if (!url || url === 'shared' || matchedSourceUrls.has(url)) continue;
    const sourceMeta = sourceByUrl.get(url);
    knownUrls.add(url);
    items.push({
      key: `pending-remove:${url}`,
      url,
      sourceUrl: url,
      rawAddress: url,
      sourceId: sourceMeta?.id || 'custom',
      registered: false,
      enabled: false,
      status: 'pending_remove',
      list: sourceMeta?.listType === 'rewrite' ? 'rewrite' : 'block',
      name: sourceMeta?.label || url,
      rulesCount: null,
      lastUpdated: '',
      origin: 'module',
      pendingReplaceTo: '',
    });
  }
  const sharedMeta = sourceByUrl.get('shared');
  if (sharedMeta?.enabled === 'enabled') knownUrls.add('shared');
  return { listReadable, items, knownUrls };
}
function formatSubscriptionTime(value) {
  if (!value) return '';
  const ts = Date.parse(value);
  return Number.isFinite(ts) ? new Date(ts).toLocaleString() : value;
}
function subscriptionCompanionNote(item) {
  if (item.sourceId === 'goodbyeads') return '含配套放行（拦截与放行成对更新）';
  if (item.pendingReplaceTo) return `待更新替换为 ${hostOf(item.pendingReplaceTo)}`;
  return '';
}
// A list that could not be loaded is not an empty upstream list: report the
// reason instead of "0 条规则", which reads as if the subscription itself had
// no rules. The status comes from the core; unknown values stay silent.
function subscriptionLoadNote(item) {
  if (!item.enabled) return '';
  if (item.loadStatus === 'cache_missing') return '缓存缺失，待更新';
  if (item.loadStatus === 'parse_error') return '规则解析失败，请更新';
  return '';
}
function externalSubscriptionsSignature() {
  return sigHash(JSON.stringify([
    Boolean(state.status),
    state.status?.module_source_map || '',
    state.status?.dns_filter_json || null,
    state.status?.dns_stats_json?.filter_hits || null,
    state.sources || [],
    state.pendingSourceAdds || [],
    state.pendingSourceReplaces || [],
    state.pendingSourceRemoves || [],
    state.sourcesLoaded,
    state.sourceError || '',
    state.subscriptionManageKey || '',
    state.subscriptionDetailKey || '',
    state.subscriptionRenameKey || '',
    state.subscriptionEditKey || '',
  ]));
}
function subscriptionHealthWarningMarkup(items) {
  const enabledBlocks = items.filter(item => item.enabled && item.list !== 'allow' && item.list !== 'rewrite' && item.status !== 'pending_remove');
  const brokenCount = items.filter(item => item.enabled && (item.loadStatus === 'cache_missing' || item.loadStatus === 'parse_error')).length;
  const notices = [];
  if (brokenCount > 0) {
    notices.push(`检测到 ${brokenCount} 个订阅缓存缺失或解析失败，建议点击「全部更新」修复。`);
  }
  if (enabledBlocks.length >= 5) {
    const dupSum = enabledBlocks.reduce((acc, item) => acc + (Number(item.duplicateRules) > 0 ? Number(item.duplicateRules) : 0), 0);
    const dupNote = dupSum > 0 ? `（跨订阅已去重 ${fmt(dupSum)} 条）` : '';
    notices.push(`当前已启用 ${enabledBlocks.length} 个拦截订阅${dupNote}，过多规则叠加会显著增加内存与常用应用误杀风险，建议精简至 2–3 个主力订阅。`);
  }
  return notices.length ? `<p class="notice warn" data-sub-health-warn>${esc(notices.join(' '))}</p>` : '';
}
function externalSubscriptionsMarkup() {
  const sig = externalSubscriptionsSignature();
  const { listReadable, items } = buildUnifiedSubscriptions();
  const filterHitsMap = state.status?.dns_stats_json?.filter_hits && typeof state.status.dns_stats_json.filter_hits === 'object'
    ? state.status.dns_stats_json.filter_hits
    : null;
  const heading = `<div class="sub-list-head"><h2 class="section-title group-title">我的订阅</h2><span class="list-count" data-sub-count>${items.length} 项</span></div>`;
  const sourceWarning = state.sourceError ? `<p class="notice warn">模块来源状态读取失败：${esc(state.sourceError)}；部分待更新或映射状态可能未完整显示。</p>` : '';
  const healthWarning = subscriptionHealthWarningMarkup(items);
  if (!listReadable && !items.length) {
    return `<section id="external-subscriptions" data-sub-sig="${esc(sig)}">${heading}${sourceWarning}<div class="empty-state">${state.status ? '暂时无法读取完整订阅状态；为避免显示错误数据，请检查 DNS 核心和管理接口。' : '尚未读取 AdBlockPro DNS 订阅。'}</div></section>`;
  }
  const rows = items.map(item => {
    const statusLabel = item.status === 'pending_remove' ? '待清理删除' : item.status === 'pending_add' ? '待更新应用' : item.enabled ? '已启用' : '已停用';
    const statusClass = (item.status === 'pending_add' || item.status === 'pending_remove') ? 'yellow' : item.enabled ? 'accent' : '';
    const pending = item.status === 'pending_add' || item.status === 'pending_remove';
    const statusBadge = pending ? `<span class="tag ${statusClass}">${statusLabel}</span>` : '';
    const typeLabel = item.list === 'allow' ? '放行订阅' : item.list === 'rewrite' ? 'DNS 映射' : '拦截订阅';
    const metaParts = [typeLabel];
    const loadNote = subscriptionLoadNote(item);
    if (loadNote) metaParts.push(loadNote);
    else if (item.rulesCount !== null) metaParts.push(`${fmt(item.rulesCount)} ${item.list === 'rewrite' ? '条映射' : '条规则'}`);
    if (item.enabled && item.duplicateRules > 0) metaParts.push(`已去重 ${fmt(item.duplicateRules)} 条`);
    const weeklyHits = item.enabled && item.id && filterHitsMap && Number.isFinite(Number(filterHitsMap[item.id])) ? Number(filterHitsMap[item.id]) : null;
    if (weeklyHits !== null && weeklyHits > 0) metaParts.push(`本周命中 ${fmt(weeklyHits)} 次`);
    const updatedText = formatSubscriptionTime(item.lastUpdated);
    if (updatedText) metaParts.push(`更新于 ${updatedText}`);
    else if (item.status === 'pending_remove') metaParts.push(item.registered ? 'AdBlockPro DNS 尚未移除，待完成删除' : 'AdBlockPro DNS 已移除，待完成模块目录清理');
    else if (item.status === 'pending_add') metaParts.push('待点击「全部更新」应用');
    else metaParts.push(item.origin === 'module' ? '模块托管' : 'AdBlockPro DNS 管理');
    const note = subscriptionCompanionNote(item);
    if (note) metaParts.push(note);
    const manageOpen = state.subscriptionManageKey === item.key;
    const detailOpen = state.subscriptionDetailKey === item.key;
    const editBtn = item.sourceUrl && item.status !== 'pending_remove' ? `<button class="btn" type="button" data-action="subscription-edit-open" data-sub-key="${esc(item.key)}">修改链接</button>` : '';
    const manageMenu = manageOpen ? `<div class="source-menu sub-manage-menu"><button class="btn" type="button" data-action="sub-detail-toggle" data-sub-key="${esc(item.key)}">${detailOpen ? '收起详情' : '查看详情'}</button><button class="btn" type="button" data-action="subscription-rename-open" data-sub-key="${esc(item.key)}">改名</button>${editBtn}<button class="btn" type="button" data-action="sub-copy-url" data-url="${esc(item.rawAddress)}">复制原始地址</button><button class="btn btn-danger" type="button" data-action="subscription-remove" data-sub-key="${esc(item.key)}">删除</button></div>` : '';
    const detailBox = detailOpen ? `<div class="sub-detail-box"><div class="sub-full-url-wrap"><small>原始地址</small><code class="sub-full-url">${esc(item.rawAddress)}</code></div>${item.pendingReplaceTo ? `<div class="sub-full-url-wrap"><small>待更新替换为</small><code class="sub-full-url">${esc(item.pendingReplaceTo)}</code></div>` : ''}<p class="field-help">来源：${item.origin === 'module' ? '模块订阅管理' : 'AdBlockPro DNS 外部订阅'} · 类型：${typeLabel}${loadNote ? ` · ${loadNote}` : item.rulesCount !== null ? ` · 已加载 ${fmt(item.rulesCount)} 条` : ''}${updatedText ? ` · 最近更新 ${updatedText}` : ''}${note ? ` · ${note}` : ''}</p></div>` : '';
    const primaryControl = item.status === 'pending_remove'
      ? `<button class="btn sub-cancel-btn" type="button" data-action="pending-remove-retry" data-sub-key="${esc(item.key)}">重试清理</button>`
      : item.registered
        ? `<label class="switch" aria-label="${esc(`${item.name} 启停开关`)}"><input type="checkbox" data-sub-toggle="${esc(item.key)}" ${item.enabled ? 'checked' : ''}><span class="track"></span></label>`
        : `<button class="btn sub-cancel-btn" type="button" data-action="pending-cancel" data-url="${esc(item.sourceUrl)}">取消添加</button>`;
    return `<div class="source-row sub-row" data-subscription-key="${esc(item.key)}">
      <div class="source-copy sub-copy" data-sub-key="${esc(item.key)}"><strong>${esc(item.name)}</strong><small>${esc(metaParts.join(' · '))}</small></div>
      <div class="sub-row-controls">${statusBadge}<button class="btn btn-plain sub-manage-btn" type="button" data-action="sub-manage-toggle" data-sub-key="${esc(item.key)}" aria-expanded="${manageOpen}">管理</button>${primaryControl}</div>
      ${manageMenu}${detailBox}
    </div>`;
  }).join('');
  const content = rows || '<div class="empty-state">暂无已添加的规则订阅，可点击上方「添加」从推荐规则或自定义 HTTPS 链接加入。</div>';
  return `<section id="external-subscriptions" data-sub-sig="${esc(sig)}">${heading}${sourceWarning}${healthWarning}${!listReadable ? '<p class="notice warn">AdBlockPro DNS 接口暂不可读，当前仅展示待应用的模块订阅。</p>' : ''}<div class="source-list m3-group">${content}</div><p class="field-help">长按订阅或点击「管理」可查看详情、改名、修改链接、复制原始地址或删除。个人名单与共享抓包规则在「名单」页单独管理。</p></section>`;
}
function subscriptionAddMarkup() {
  if (!state.subscriptionAddMode) return '';
  const { knownUrls } = buildUnifiedSubscriptions();
  const tabs = `<div class="btn-row sub-add-tabs" role="tablist" aria-label="添加订阅方式"><button type="button" class="btn ${state.subscriptionAddMode === 'catalog' ? 'btn-primary' : ''}" data-action="sub-add-mode" data-mode="catalog">推荐规则</button><button type="button" class="btn ${state.subscriptionAddMode === 'custom' ? 'btn-primary' : ''}" data-action="sub-add-mode" data-mode="custom">自定义 HTTPS</button><button type="button" class="btn btn-plain" data-action="sub-add-mode" data-mode="">收起</button></div>`;
  if (state.subscriptionAddMode === 'custom') {
    const kind = state.customSourceKind === 'rewrite' ? 'rewrite' : 'block';
    const isRewrite = kind === 'rewrite';
    const kindTabs = `<div class="segmented sub-kind-tabs" role="tablist" aria-label="订阅类型"><button type="button" class="segment${!isRewrite ? ' selected' : ''}" role="tab" aria-selected="${!isRewrite}" data-action="sub-custom-kind" data-kind="block">拦截规则</button><button type="button" class="segment${isRewrite ? ' selected' : ''}" role="tab" aria-selected="${isRewrite}" data-action="sub-custom-kind" data-kind="rewrite">DNS 映射 (hosts)</button></div>`;
    const help = isRewrite
      ? '支持标准 hosts 格式（IP + 域名），用于将域名重写到自定义 IP；拦截规则优先于映射，加入后点击「全部更新」生效。'
      : '支持 HTTPS 广告拦截订阅；加入后点击「全部更新」下载并生效。';
    const namePh = isRewrite ? '订阅名称（如：GitHub Hosts）' : '订阅名称（如：自定义广告规则）';
    const urlPh = isRewrite ? 'https://example.com/hosts' : 'https://example.com/rules.txt';
    return `<section id="subscription-add-panel" class="panel">${tabs}${kindTabs}<p class="field-help">${help}</p><form id="source-form" class="sub-custom-form"><input type="hidden" name="kind" value="${kind}"><input class="field" name="name" maxlength="64" placeholder="${namePh}" aria-label="来源名称" required><input class="field" name="url" type="url" placeholder="${urlPh}" aria-label="HTTPS 订阅地址" autocapitalize="none" required><button class="btn btn-primary" type="submit">添加到订阅列表</button></form></section>`;
  }
  const items = sortCatalogItems(state.catalog?.items || []);
  const rows = items.map(item => {
    const added = knownUrls.has(item.url);
    const isShared = item.special === 'shared';
    const notes = [item.companionNote, item.overlapNote].filter(Boolean).join(' · ');
    const brandBadge = catalogBrandMatches(item) ? ' <span class="tag accent catalog-brand-badge">适配当前机型</span>' : '';
    const actionBtn = isShared
      ? `<button type="button" class="btn" data-action="catalog-open-shared">前往共享规则库</button>`
      : `<button type="button" class="btn ${added ? '' : 'btn-primary'}" data-action="catalog-add" data-catalog-id="${esc(item.id)}" ${added ? 'disabled' : ''}>${added ? '已添加' : '添加'}</button>`;
    return `<div class="catalog-row"><div class="source-copy"><strong>${esc(item.name)} <span class="tag">${esc(item.category)}</span>${brandBadge}</strong><small>${esc(item.description)}${notes ? ` · ${esc(notes)}` : ''}</small></div><div class="catalog-actions">${actionBtn}</div></div>`;
  }).join('');
  return `<section id="subscription-add-panel" class="panel">${tabs}<div class="sub-catalog-head"><p class="field-help">${state.catalog ? `推荐目录修订 ${esc(state.catalog.revision)} · 仅在打开或刷新时读取` : '正在加载推荐规则目录…'}</p><button type="button" class="btn" data-action="catalog-refresh" ${state.catalogLoading ? 'disabled' : ''}>${state.catalogLoading ? '刷新中…' : '刷新目录'}</button></div>${state.catalogError ? `<p class="notice warn">${esc(state.catalogError)}</p>` : ''}<div class="catalog-list">${rows || `<div class="empty-state">${state.catalogLoading ? '正在读取推荐规则…' : '暂无可用推荐规则'}</div>`}</div></section>`;
}
function rulesMoreToolMarkup() {
  if (state.rulesMoreTool === 'history') {
    return `<section id="rules-more-panel" class="panel"><div class="panel-head"><h2 class="section-title">历史回滚</h2><button type="button" class="btn" data-action="rules-tool-close">收起</button></div><p class="field-help">恢复历史快照会同时回滚规则来源、缓存与 AdBlockPro DNS 订阅配置，并重启 DNS 核心。</p><div class="rule-history"><label for="history-select" class="field-label">历史版本</label><div class="btn-row"><select id="history-select" class="field" aria-label="选择要恢复的规则历史"><option value="">选择历史版本</option></select><button class="btn btn-danger" data-action="rollback">恢复</button></div></div></section>`;
  }
  if (state.rulesMoreTool === 'domain-check') {
    return `<section id="rules-more-panel" class="panel domain-check-section"><div class="panel-head"><h2 class="section-title">域名检查</h2><button type="button" class="btn" data-action="rules-tool-close">收起</button></div><label class="field-label" for="check-domain">要检查的域名</label><form id="domain-form" class="btn-row"><input id="check-domain" class="field" name="domain" value="${esc(state.domainCheckInput)}" placeholder="例如 ads.example.com" autocapitalize="none" spellcheck="false" required><button class="btn" type="submit" ${state.domainCheck?.pending ? 'disabled' : ''}>${state.domainCheck?.pending ? '检查中…' : '检查'}</button></form><div id="domain-result" class="domain-check-result" role="status" aria-live="polite" aria-atomic="true" aria-busy="${Boolean(state.domainCheck?.pending)}">${domainCheckMarkup()}</div><details class="more-help"><summary>检查范围</summary><p>此检查不测试网络速度或网站可达性，也不能证明应用广告已消失。</p></details></section>`;
  }
  return '';
}
function ruleList(kind) {
  const items = state.lists[kind] || [];
  const title = kind === 'whitelist' ? '放行名单' : '拦截名单';
  const placeholder = kind === 'whitelist' ? 'login.example.com' : 'ads.example.com';
  return `<section class="list-section"><div class="list-section-head"><h2 class="section-title group-title">${title}</h2><span class="list-count" data-list-total="${kind}">${fmt(items.length)} 条</span></div><p class="field-help list-sub">${kind === 'whitelist' ? '允许指定域名通过过滤' : '拦截指定域名'}</p><form class="domain-form" data-kind="${kind}"><input class="field" name="domain" placeholder="${placeholder}" aria-label="添加${title}域名" autocapitalize="none" spellcheck="false" required><button class="btn btn-primary btn-icon-round" type="submit" aria-label="添加到${title}" title="添加">${icon('plus')}</button></form><div class="search-field">${icon('search')}<input class="field list-search" type="search" data-search-list="${kind}" value="${esc(state.listSearch[kind])}" placeholder="搜索${title}" aria-label="搜索${title}"></div><p class="field-help list-help">20 条以内全部显示，更多时分页；搜索覆盖完整名单。</p><div class="list-results" data-list-results="${kind}" aria-live="polite">${listResultsMarkup(kind)}</div></section>`;
}
function listResultsMarkup(kind) {
  const items = state.lists[kind] || [];
  const query = state.listSearch[kind].trim().toLowerCase();
  // loadList canonicalizes saved domains to lowercase before they enter state.
  const matches = query ? items.filter(domain => domain.includes(query)) : items;
  const needsPagination = matches.length > LIST_PAGINATION_THRESHOLD;
  const pageCount = needsPagination ? Math.ceil(matches.length / LIST_PAGE_SIZE) : 1;
  state.listPage[kind] = Math.min(state.listPage[kind], pageCount - 1);
  const start = needsPagination ? state.listPage[kind] * LIST_PAGE_SIZE : 0;
  const visible = needsPagination ? matches.slice(start, start + LIST_PAGE_SIZE) : matches;
  const rows = visible.map(domain => row('globe', domain, '', `<button type="button" class="btn btn-icon-danger" data-action="list-delete" data-kind="${kind}" data-domain="${esc(domain)}" aria-label="${esc(`删除 ${domain}`)}" title="${esc(`删除 ${domain}`)}">${icon('trash')}</button>`)).join('');
  if (!matches.length) return `<div class="empty-state">${esc(query ? '没有符合条件的域名' : state.listErrors[kind] || '暂无域名')}</div>`;
  const pagination = needsPagination ? paginationNav('list-page', state.listPage[kind], pageCount, `第 ${state.listPage[kind] + 1} / ${pageCount} 页 · ${start + 1}–${start + visible.length} 条，共 ${matches.length} 条`, `${kind === 'whitelist' ? '放行' : '拦截'}名单分页`, `data-kind="${kind}"`) : query ? `<p class="list-match-count">匹配 ${matches.length} 条</p>` : '';
  return `<div class="rows m3-group list-values" data-list="${kind}">${rows}</div>${pagination}`;
}
function renderListResults(kind) {
  const results = $(`[data-list-results="${kind}"]`);
  if (results) results.innerHTML = listResultsMarkup(kind);
}
function resetListView(kind) {
  state.listSearch[kind] = '';
  state.listPage[kind] = 0;
}
function parseDomainCheck(raw) {
  let data;
  try { data = JSON.parse(raw); } catch { throw new Error('本地服务返回的结果格式无效，请重试或查看运行日志。'); }
  if (!data || typeof data !== 'object' || Array.isArray(data) || typeof data.reason !== 'string' || !data.reason.trim()) throw new Error('检查结果缺少判定状态，暂时无法确认是否拦截。');
  return data;
}
function domainCheckSourceLabel(filterListId) {
  if (!Number.isSafeInteger(filterListId) || filterListId <= 0) return `过滤器 ID：${filterListId}`;
  const status = state.status?.dns_filter_json;
  const filters = [
    ...(Array.isArray(status?.filters) ? status.filters : []),
    ...(Array.isArray(status?.whitelist_filters) ? status.whitelist_filters : []),
    ...(Array.isArray(status?.rewrite_filters) ? status.rewrite_filters : []),
  ];
  const match = filters.find(filter => {
    if (!filter || typeof filter !== 'object') return false;
    const id = Number(filter.id);
    return Number.isSafeInteger(id) && id === filterListId;
  });
  if (!match) return `过滤器 ID：${filterListId}`;
  const url = typeof match.url === 'string' ? match.url : '';
  if (url === 'adblock-pro-user-rules.txt' || url.endsWith('/adblock-pro-user-rules.txt')) return `过滤器 ID：${filterListId}`;
  const name = typeof match.name === 'string' ? match.name.trim() : '';
  return name ? `来源：${esc(name)}` : `过滤器 ID：${filterListId}`;
}
function domainCheckTypeStatusLabel(reason) {
  if (reason === 'FilteredBlackList') return '已拦截';
  if (reason === 'NotFilteredWhiteList') return '已放行';
  if (reason === 'Rewrite' || reason === 'RewriteEtcHosts' || reason === 'RewriteRule') return '已重写';
  if (reason === 'NotFilteredNotFound') return '未命中';
  return '其他状态';
}
function domainCheckMarkup() {
  const check = state.domainCheck;
  if (!check) return '<p class="field-help">输入域名，查看本地过滤规则的判定和命中内容。</p>';
  const domain = `<strong class="domain-check-name">${esc(check.domain)}</strong>`;
  if (check.pending) return `${domain}<p class="field-help">正在查询本地规则…</p>`;
  if (check.stale && !check.data) return `${domain}<p class="field-help status-warn">规则状态可能已变化，请在后台任务结束后重新检查。</p>`;
  if (check.error) return `${domain}<p class="field-help status-bad">检查失败：${esc(check.error)}</p><p class="field-help">请确认 DNS 核心正在运行，再点击“检查”重试。</p>`;
  const data = check.data;
  const reasons = {
    NotFilteredNotFound: ['未命中过滤规则', '', '本地规则未拦截该域名；仍可能存在上游解析、网络或应用自身的问题。'],
    NotFilteredWhiteList: ['已命中放行规则', 'status-good', '该域名已被本地过滤服务放行。'],
    NotFilteredError: ['规则检查异常', 'status-bad', '过滤引擎未能完成判定，不能据此认定该域名已放行。'],
    FilteredBlackList: ['已命中拦截规则', 'status-warn', '请查看命中规则，确认是否属于误拦截。'],
    FilteredSafeBrowsing: ['安全浏览拦截', 'status-bad', '本地服务将该域名判定为安全风险。'],
    FilteredParental: ['家长控制拦截', 'status-warn', '该域名被家长控制策略拦截。'],
    FilteredInvalid: ['域名被判定为无效', 'status-warn', '本地服务未将该域名作为普通域名放行。'],
    FilteredSafeSearch: ['安全搜索已改写', '', '安全搜索策略修改了解析结果。'],
    FilteredBlockedService: ['服务策略拦截', 'status-warn', '该域名命中了服务拦截策略。'],
    Rewrite: ['DNS 重写', '', '本地 DNS 重写修改了解析结果。'],
    RewriteEtcHosts: ['Hosts 记录重写', '', '本地 Hosts 记录修改了解析结果。'],
    RewriteRule: ['DNS 规则重写', '', 'DNS 重写规则修改了解析结果。']
  };
  const typeResults = Array.isArray(data.type_results)
    ? data.type_results.filter(item => item && typeof item.qtype === 'string' && item.qtype && typeof item.reason === 'string' && item.reason)
    : [];
  const hasTypeResults = typeResults.length > 0;
  const allSameReason = !hasTypeResults || new Set(typeResults.map(item => item.reason)).size === 1;
  const allSameSignature = !hasTypeResults || new Set(typeResults.map(item => `${item.reason}|${item.rule || ''}|${Number.isSafeInteger(item.filter_list_id) ? item.filter_list_id : 0}`)).size === 1;
  const otherTypeRule = data.other_type_rule && typeof data.other_type_rule.text === 'string' && data.other_type_rule.text ? data.other_type_rule : null;

  let [title, tone, help] = Object.prototype.hasOwnProperty.call(reasons, data.reason) ? reasons[data.reason] : ['未识别的检查状态', 'status-warn', '本地服务返回了未识别的状态，暂时无法确认是否拦截。'];
  if (hasTypeResults && !allSameReason) {
    title = '按 DNS 查询类型部分命中';
    tone = 'status-warn';
    help = 'A / AAAA / HTTPS 查询类型的匹配结果不一致，请按下方各类型独立判定确认实际效果。';
  }
  const rules = Array.isArray(data.rules) ? data.rules.filter(rule => rule && typeof rule.text === 'string' && rule.text) : [];
  if (!rules.length && typeof data.rule === 'string' && data.rule) rules.push({ text: data.rule, filter_list_id: data.filter_id });
  const matches = hasTypeResults && !allSameSignature
    ? `<div class="domain-check-rules"><b>按查询类型判定</b>${typeResults.map(item => `<div><code>${esc(item.qtype)} · ${domainCheckTypeStatusLabel(item.reason)}</code>${item.rule ? `<code>${esc(item.rule)}</code>` : ''}${Number.isSafeInteger(item.filter_list_id) && item.filter_list_id > 0 ? `<small>${domainCheckSourceLabel(item.filter_list_id)}</small>` : ''}</div>`).join('')}</div>`
    : (rules.length ? `<div class="domain-check-rules"><b>命中规则</b>${rules.map(rule => `<div><code>${esc(rule.text)}</code>${Number.isSafeInteger(rule.filter_list_id) ? `<small>${domainCheckSourceLabel(rule.filter_list_id)}</small>` : ''}</div>`).join('')}</div>` : '');
  const otherHint = otherTypeRule
    ? `<div class="domain-check-rules"><b>其他查询类型参考（辅助信息）</b><p class="field-help">其他 DNS 查询类型存在匹配规则，具体拦截情况请按实际查询类型判断。</p><div><code>${esc(otherTypeRule.text)}</code>${Number.isSafeInteger(otherTypeRule.filter_list_id) && otherTypeRule.filter_list_id > 0 ? `<small>${domainCheckSourceLabel(otherTypeRule.filter_list_id)}</small>` : ''}</div></div>`
    : '';
  const rewritten = [typeof data.cname === 'string' ? data.cname : '', ...(Array.isArray(data.ip_addrs) ? data.ip_addrs.filter(ip => typeof ip === 'string') : [])].filter(Boolean);
  const target = rewritten.length ? `<p class="field-help">重写目标：${esc(rewritten.join('、'))}</p>` : '';
  const anyBlocked = hasTypeResults ? typeResults.some(item => item.reason === 'FilteredBlackList') : data.reason === 'FilteredBlackList';
  const allNotFound = hasTypeResults ? typeResults.every(item => item.reason === 'NotFilteredNotFound') : data.reason === 'NotFilteredNotFound';
  const allow = anyBlocked && !check.stale ? `<div class="btn-row domain-check-actions"><button class="btn" data-action="observe-allow" data-domain="${esc(check.domain)}" ${state.busy ? 'disabled' : ''}>尝试加入个人放行名单</button></div><p class="field-help">仅在确认误拦截时放行；应用完成后请重新检查，重要订阅规则仍可能优先。</p>` : '';
  const block = allNotFound && !check.stale ? `<div class="btn-row domain-check-actions"><button class="btn" data-action="observe-add" data-domain="${esc(check.domain)}" ${state.busy ? 'disabled' : ''}>加入个人拦截名单</button></div><p class="field-help">加入后会拦截该域名及其子域名；保存后自动应用个人名单，无需更新订阅。</p>` : '';
  const staticNote = '<p class="field-help">仅检查本地静态规则，不包含实际解析时的 CNAME 链匹配。</p>';
  return `${domain}<h3 class="domain-check-title ${tone}">${check.stale ? '上次结果：' : ''}${title}</h3><p class="field-help">${help}</p>${check.stale ? '<p class="field-help status-warn">规则状态可能已变化，请在后台任务结束后重新检查。</p>' : ''}${matches}${otherHint}${target}${allow}${block}${staticNote}<details class="diagnostic-details"><summary>查看原始结果</summary><pre>${esc(JSON.stringify(data, null, 2))}</pre></details>`;
}
function syncDomainCheck(updateResult = true) {
  if (updateResult) {
    pageFragments.delete('rules');
    const output = $('#domain-result');
    if (output) { output.innerHTML = domainCheckMarkup(); output.setAttribute('aria-busy', String(Boolean(state.domainCheck?.pending))); }
  }
  const button = $('#domain-form button');
  if (button) { button.disabled = state.busy || Boolean(state.domainCheck?.pending); button.textContent = state.domainCheck?.pending ? '检查中…' : '检查'; }
  const allow = $('#domain-result [data-action="observe-allow"]');
  if (allow) allow.disabled = state.busy;
  const block = $('#domain-result [data-action="observe-add"]');
  if (block) block.disabled = state.busy;
}
function invalidateDomainCheck() {
  domainCheckRequestId += 1;
  if (state.domainCheck) { state.domainCheck.stale = true; state.domainCheck.pending = false; }
  syncDomainCheck();
}
async function checkDomain(value) {
  if (state.busy || jobStarting || state.domainCheck?.pending) return;
  const domain = String(value || '').trim().toLowerCase().replace(/\.$/, '');
  state.domainCheckInput = domain;
  const requestId = ++domainCheckRequestId;
  state.domainCheck = { domain, pending: false, stale: false, error: '' };
  if (!validObservedDomain(domain)) { state.domainCheck.error = '请输入完整域名，例如 ads.example.com，不要包含网址协议或路径。'; syncDomainCheck(); return; }
  state.domainCheck.pending = true;
  syncDomainCheck();
  try {
    const result = await exec(`${COMMAND} --check-domain ${shellArg(domain)}`);
    if (requestId !== domainCheckRequestId) return;
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '本地规则服务未返回结果');
    state.domainCheck.data = parseDomainCheck(result.stdout || '');
  } catch (error) { if (requestId === domainCheckRequestId) state.domainCheck.error = error.message || '无法读取本地规则'; }
  finally { if (requestId === domainCheckRequestId) { state.domainCheck.pending = false; syncDomainCheck(); } }
}
function rulesUpdateClock(seconds) {
  const value = Number(seconds);
  if (!Number.isFinite(value) || value <= 0) return '';
  const date = new Date(value * 1000);
  return `${String(date.getMonth() + 1).padStart(2, '0')}/${String(date.getDate()).padStart(2, '0')} ${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`;
}
function totalDuplicateRuleCount(status = state.status) {
  const f = status?.dns_filter_json;
  if (!f || typeof f !== 'object') return 0;
  let sum = 0;
  for (const key of ['filters', 'whitelist_filters', 'rewrite_filters']) {
    const list = Array.isArray(f[key]) ? f[key] : [];
    for (const item of list) {
      if (item && item.enabled === true && Number.isFinite(Number(item.duplicate_rules)) && Number(item.duplicate_rules) > 0) {
        sum += Number(item.duplicate_rules);
      }
    }
  }
  return sum;
}
function subscriptionHeaderSubtitle(status = state.status) {
  const clock = rulesUpdateClock(status?.last_update);
  const base = clock ? `更新于 ${clock}` : '点击全部更新拉取最新规则';
  const dup = totalDuplicateRuleCount(status);
  return dup > 0 ? `${base} · 已自动去重 ${fmt(dup)} 条` : base;
}
function syncRulesSummaryMetrics() {
  const items = buildUnifiedSubscriptions().items;
  const enabled = items.filter(item => item.enabled).length;
  setText('[data-rules-pill]', `已启用 ${enabled} / ${items.length}`);
  setText('[data-rules-subtitle]', subscriptionHeaderSubtitle());
}
function rulesPage() {
  const autoUpdateText = state.status?.auto_update !== 'off' ? '已开启' : '已关闭';
  const items = buildUnifiedSubscriptions().items;
  const enabled = items.filter(item => item.enabled).length;
  return `${heading('规则管理')}
    <div class="stack">
      <section class="panel rules-summary" aria-labelledby="rule-count-title">
        <div class="rules-summary-head">
          <h2 id="rule-count-title" class="section-title">已加载规则条目</h2>
          <span class="rules-summary-pill" data-rules-pill>已启用 ${enabled} / ${items.length}</span>
        </div>
        <div class="rules-summary-count-row">
          <strong class="rule-count" data-rule-count>${loadedRuleCount(state.status)}</strong>
          <span class="rules-summary-unit">条</span>
        </div>
        <p class="section-sub" data-rules-subtitle>${esc(subscriptionHeaderSubtitle())}</p>
        <div class="rules-toolbar">
          <button type="button" class="btn" data-action="sub-add-menu-toggle">${icon('plus')} 添加</button>
          <button type="button" class="btn btn-primary" data-action="update">${icon('refresh')} 全部更新</button>
          <details class="source-more rules-more-menu">
            <summary aria-label="更多规则工具">更多</summary>
            <div class="source-menu">
              <button type="button" class="btn" data-action="rules-tool-open" data-tool="history">历史回滚</button>
              <button type="button" class="btn" data-action="rules-tool-open" data-tool="domain-check">域名检查</button>
              <button type="button" class="btn" data-action="rules-open-autoupdate">自动更新：${autoUpdateText}</button>
            </div>
          </details>
        </div>
      </section>
      <section id="update-progress" class="panel progress-card hidden" aria-live="polite"><div class="panel-head"><b class="section-title">规则更新</b><span id="update-elapsed" class="small muted"></span></div><div id="update-stage" class="small">等待任务</div><div class="progress-track"><span class="progress-bar"></span></div><p id="update-help" class="field-help">下载期间本页面仍可切换；不要重复启动更新。</p></section>
      <div id="subscription-add-host">${subscriptionAddMarkup()}</div>
      <div id="rules-more-host">${rulesMoreToolMarkup()}</div>
      ${externalSubscriptionsMarkup()}
    </div>`;
}
function observationEntryMarkup() {
  const count = state.observationDomains.length;
  const subtitle = count ? `上次记录 ${fmt(count)} 个域名，点击查看` : '选择应用并记录 DNS 请求';
  return `<section class="observation-entry"><button type="button" class="action-row" data-action="observe-open" aria-expanded="${state.observationOpen}" aria-controls="domain-observation">${icon('globe')}<span class="action-text"><strong>域名观察</strong><small>${esc(subtitle)}</small></span>${icon('chevron')}</button></section>`;
}
function listTabsMarkup() {
  const active = state.listTab === 'whitelist' ? 'whitelist' : 'blacklist';
  const tab = (kind, label) => `<button type="button" class="segment${active === kind ? ' selected' : ''}" role="tab" data-action="list-tab" data-kind="${kind}" aria-selected="${active === kind}" aria-controls="list-tab-panel">${label}<span class="segment-count" data-list-count="${kind}">${fmt((state.lists[kind] || []).length)}</span></button>`;
  return `<div class="segmented" role="tablist" aria-label="名单类型">${tab('blacklist', '拦截名单')}${tab('whitelist', '放行名单')}</div>`;
}
function personalRulesPage() {
  if (state.rulesView === 'shared') return sharedRulesPage();
  const blocked = state.lists.blacklist || [];
  const allowed = state.lists.whitelist || [];
  const activeTab = state.listTab === 'whitelist' ? 'whitelist' : 'blacklist';
  const observationActive = state.observation?.active && state.job?.action === '--observe';
  const observationMarkup = state.observationOpen || observationActive ? observationPanel() : observationEntryMarkup();
  const retryApply = state.personalApplyError ? '<button class="btn btn-primary" data-action="personal-rules-apply">重试应用</button>' : '';
  return `${heading('个人规则')}<input id="personal-rules-file" type="file" accept=".txt,.json,text/plain,application/json" hidden>
    <div class="stack">${observationMarkup}<section class="personal-summary"><div class="personal-summary-head"><h2 class="section-title group-title">名单概览</h2><div class="btn-row personal-actions" role="group" aria-label="名单操作">${retryApply}<button class="btn" data-action="personal-rules-export">导出</button></div></div><div class="personal-counts"><div><strong>${fmt(blocked.length)}</strong><span>拦截域名</span></div><div><strong>${fmt(allowed.length)}</strong><span>放行域名</span></div></div><p id="personal-apply-status" class="field-help${state.personalApplyError ? ' notice warn' : ''}" role="status">${esc(state.personalApplyMessage || '修改后自动应用。失败时点“重试应用”。')}</p><p class="field-help">导出位置为 Download/AdBlock Pro。</p></section>${listTabsMarkup()}<div id="list-tab-panel" class="list-tab-panel" role="tabpanel">${ruleList(activeTab)}</div><div class="m3-group"><details class="m3-row group-disclosure paste-import"${state.personalImportOpen ? ' open' : ''}><summary class="action-row">${icon('download')}<span class="action-text"><strong>导入规则</strong><small>兼容 AdAway / bindhosts</small></span>${icon('chevron')}</summary><div class="disclosure-body"><div class="stack"><p class="field-help">粘贴 Hosts、AdAway 或 bindhosts 多行文本，或选择本机文件；支持 0.0.0.0、127.0.0.1、纯域名、||domain^ 和 @@||domain^。注释、localhost 等无效主机和重复项会被跳过。</p><div class="btn-row"><button class="btn" type="button" data-action="personal-rules-import">选择文件导入</button></div><label class="field-label">导入到<select id="personal-import-target" class="field"><option value="block">拦截黑名单</option><option value="allow">放行白名单</option></select></label><textarea id="personal-import-text" class="field" rows="6" spellcheck="false" autocapitalize="none" placeholder="0.0.0.0 ads.example.com&#10;||tracker.example^&#10;@@||ok.example^"></textarea><div class="btn-row"><button class="btn btn-primary" data-action="personal-import-paste">导入规则</button></div><p id="personal-import-status" class="field-help${state.personalImportError ? ' notice warn' : ''}" role="status">${esc(state.personalImportMessage || '导入后会合并到个人名单并自动应用。')}</p></div></div></details></div><div class="m3-group">${actionRow('globe', '共享抓包规则库', '查看与同步', 'data-action="shared-open"')}</div></div>`;
}
function sharedRuleSubtitle(entry) {
  if (entry.startsWith('@@||')) return '官方误杀放行';
  if (entry.endsWith('$badfilter')) return '官方废止误杀规则';
  return '';
}
function sharedResultsMarkup() {
  const query = state.sharedSearch.trim().toLowerCase();
  const matches = query ? state.sharedRules.filter(x => x.includes(query)) : state.sharedRules;
  const pageCount = Math.max(1, Math.ceil(matches.length / LIST_PAGE_SIZE));
  state.sharedPage = Math.min(state.sharedPage, pageCount - 1);
  const start = state.sharedPage * LIST_PAGE_SIZE;
  const rows = matches.slice(start, start + LIST_PAGE_SIZE).map(entry => row('globe', entry, sharedRuleSubtitle(entry), '')).join('');
  return `<div class="rows m3-group">${rows || `<div class="empty-state">${state.sharedLoaded ? '没有符合条件的域名' : '正在读取共享规则…'}</div>`}</div>${paginationNav('shared-page', state.sharedPage, pageCount, `${state.sharedPage + 1} / ${pageCount} 页 · ${matches.length} 条`, '共享规则分页')}`;
}
function renderSharedResults() {
  const node = $('#shared-results'); if (node) node.innerHTML = sharedResultsMarkup();
}
function sharedRulesPage() {
  const syncing = state.job?.action === '--sync-shared';
  const selectedCount = selectedObservationDomains().length;
  const sharedSource = (state.sources || []).find(s => s.url === 'shared');
  const sharedEnabled = sharedSource?.enabled === 'enabled';
  const sharedToggleButtons = sharedEnabled
    ? `<button class="btn" data-action="shared-source-disable">停用共享规则</button><button class="btn btn-danger" data-action="shared-source-remove">移除共享来源</button>`
    : `<button class="btn" data-action="shared-source-add">启用共享规则</button>`;
  const sharedStateText = sharedSource ? (sharedEnabled ? '已启用（更新时自动加载）' : '已停用') : '未读取来源状态';
  return `${heading('共享抓包规则库', '维护者确认后发布，各设备使用同一份公开名单', '<button class="btn" data-action="shared-back">返回个人规则</button>')}
    <section class="panel"><div class="panel-head"><div><h2 class="section-title">共享规则</h2><p class="section-sub">10007、秋风 AdGuard 全规则和本规则库共同构成模块基础</p></div>${tag(`${state.sharedRules.length} 条`)}</div><p class="field-help">来源状态：${esc(sharedStateText)} · 修订 ${esc(state.sharedRevision || '—')} · ${state.sharedUpdatedAt ? new Date(state.sharedUpdatedAt * 1000).toLocaleString('zh-CN') : '随模块预置'}。同步会读取 GitHub 上已确认的规则，保留本机个人黑白名单；放行名单可以覆盖共享规则。</p><div class="btn-row"><button class="btn btn-primary" data-action="shared-sync" ${syncing ? 'disabled' : ''}>${syncing ? '正在同步…' : '同步并应用'}</button>${sharedToggleButtons}<button class="btn" data-action="shared-submit-candidate">提交候选${selectedCount ? `（${fmt(selectedCount)}）` : ''}</button></div><p class="field-help">候选只包含你在域名观察中勾选的域名。按钮会复制 GitHub 草稿链接；检查内容后由你手动提交，维护者审核通过后才会进入共享规则。</p>${state.sharedError ? `<div class="notice warn">${esc(state.sharedError)}</div>` : ''}<input id="shared-search" class="field" type="search" value="${esc(state.sharedSearch)}" placeholder="搜索共享域名" aria-label="搜索共享域名"><div id="shared-results">${sharedResultsMarkup()}</div></section>`;
}
function dnsFeedbackMarkup() {
  return `${state.dnsLoading || state.dnsBusy ? '<p class="field-help" role="status">正在读取、测试或清理 DNS，请稍候…</p>' : ''}${state.dnsError ? `<p class="notice warn" role="alert">${esc(state.dnsError)}</p>` : ''}${state.dnsMessage ? `<p class="field-help" role="status">${esc(state.dnsMessage)}</p>` : ''}${state.dnsResults.length ? `<div class="dns-test-results">${state.dnsResults.map(row => `<div><code>${esc(row.server)}</code><strong class="${row.ok ? 'status-good' : 'status-bad'}">${row.ok ? '测试通过' : '测试失败'}</strong></div>`).join('')}</div><p class="field-help">这里只验证所填 DNS 的测试查询；通过不代表所有域名都能访问或广告一定消失。</p>` : ''}`;
}
function dnsSettingsMarkup() {
  if (!state.dnsOpen) return '';
  const info = state.dnsInfo, c = state.dnsDraft;
  const cacheEntries = /^\d+$/.test(String(state.status?.dns_cache_entries ?? '')) ? fmt(state.status.dns_cache_entries) : '—';
  const fields = c ? `<fieldset ${state.dnsLoading || state.dnsBusy || !info?.editable ? 'disabled' : ''}><div class="btn-row dns-preset-row"><button type="button" class="btn" data-action="dns-preset" data-preset="plain">填入国内普通 DNS</button><button type="button" class="btn" data-action="dns-preset" data-preset="doh">填入阿里 + 腾讯 DoH</button></div><p class="field-help">预设只填入草稿，测试并保存后生效。</p><div class="dns-fields">${[['upstream_dns','上游 DNS'],['bootstrap_dns','引导 DNS'],['fallback_dns','备用 DNS']].map(([key,label]) => `<label class="${key === 'upstream_dns' ? 'dns-wide' : ''}">${label}<textarea class="field" data-dns-field="${key}" spellcheck="false" autocapitalize="none" rows="3">${esc(c[key].join('\n'))}</textarea></label>`).join('')}<label class="dns-wide">查询模式<select class="field" data-dns-field="upstream_mode">${[['load_balance','负载均衡'],['parallel','并行查询'],['fastest_addr','最快地址（额外探测）']].map(([value,label])=>`<option value="${value}" ${c.upstream_mode === value ? 'selected' : ''}>${label}</option>`).join('')}</select></label></div><details class="more-help"><summary>字段说明与保存规则</summary><p>上游 DNS 用于日常解析，每行一个地址（支持 <code>[/域名/]地址</code> 或 <code>[//]地址</code> 按域名分流，需至少保留一个不限域名的默认上游）；引导 DNS 用于解析加密 DNS 的主机名，填写 IP 地址；备用 DNS 可留空，填写普通 IP 时回退使用明文查询。预设会保留当前查询模式及备用 DNS；保存前会重新测试并保留操作前的私有恢复点，只修改上游、引导、备用和查询模式。</p></details><div class="btn-row dns-primary-actions"><button type="button" class="btn" data-action="dns-test">测试草稿</button><button type="submit" class="btn btn-primary">测试并保存</button></div><div class="btn-row dns-secondary-actions"><button type="button" class="btn" data-action="dns-restore" ${info?.backup_available ? '' : 'disabled'}>恢复上次配置</button><button type="button" class="btn btn-plain" data-action="dns-reload" ${state.dnsLoading || state.dnsBusy ? 'disabled' : ''}>重新读取当前配置</button></div></fieldset>` : '';
  return `<section class="panel"><div class="panel-head"><div><h2 class="section-title">DNS 上游设置</h2><p class="section-sub">修改本地核心的上游解析；不改变系统私人 DNS 或 VPN</p></div><button type="button" class="btn" data-action="dns-close">收起</button></div>${info && !info.editable ? '<p class="notice warn">当前使用高级 DNS 配置，此处只读；请在 abp-dns.json 中管理，避免覆盖复杂规则。</p>' : ''}<form id="dns-settings-form">${fields}</form><div id="dns-feedback" aria-live="polite">${dnsFeedbackMarkup()}</div><div class="dns-cache-row"><div><strong>DNS 缓存条目</strong><span class="field-help">当前上游响应缓存 ${cacheEntries} 条；清理后首次查询会重新向上游解析。</span></div><button type="button" class="btn" data-action="dns-cache-clear" ${state.dnsLoading || state.dnsBusy ? 'disabled' : ''}>清理 DNS 缓存</button></div></section>`;
}
function renderDNSSettings() {
  pageFragments.delete('manage');
  const node = $('#dns-settings-panel'); if (node) node.innerHTML = dnsSettingsMarkup();
  const trigger = $('[data-action="dns-settings"]');
  if (trigger) trigger.setAttribute('aria-expanded', String(state.dnsOpen));
  if (state.busy) setBusy(true);
}
function dnsPolicyFeedbackMarkup() {
  return `${state.dnsPolicyBusy ? '<p class="field-help" role="status">正在读取 DNS 引擎策略…</p>' : ''}${state.dnsPolicyError ? `<p class="notice warn" role="alert">${esc(state.dnsPolicyError)}</p>` : ''}${state.dnsPolicyMessage ? `<p class="field-help" role="status">${esc(state.dnsPolicyMessage)}</p>` : ''}`;
}
function dnsPolicySummary() {
  const p = state.dnsPolicyInfo || state.dnsPolicyDraft;
  if (!p) return '拦截响应、乐观缓存与防绕过';
  const mode = { ip: '0.0.0.0', nxdomain: 'NXDOMAIN', refused: 'REFUSED' }[p.block_mode] || '0.0.0.0';
  return `${mode} · 乐观缓存${p.optimistic_cache === 'on' ? '开' : '关'}`;
}
function dnsPolicyMarkup() {
  const info = state.dnsPolicyInfo;
  const p = state.dnsPolicyDraft || { block_mode: 'ip', optimistic_cache: 'on', block_doh_canary: 'off', block_dot_853: 'off', aaaa_policy: 'off', aaaa_policy_supported: false, block_doh: 'off', block_doh_supported: false };
  const available = Boolean(state.dnsPolicyLoaded && info?.available);
  const disabled = Boolean(state.dnsPolicyBusy || state.busy || !available);
  const modes = [['ip', '0.0.0.0'], ['nxdomain', 'NXDOMAIN'], ['refused', 'REFUSED']];
  const ipv6Modes = [['off', '关闭'], ['redirect', '智能双栈'], ['block', '阻断回退']];
  const aaaaModes = [['off', '关闭'], ['ipv4_preferred', '优先 IPv4'], ['nodata_all', '全部抑制']];
  const ipv6Mode = ['off', 'redirect', 'block'].includes(state.status?.ipv6_dns_mode) ? state.status.ipv6_dns_mode : 'off';
  const ipv6Summary = ipv6Mode === 'redirect'
    ? '支持 IPv6 NAT 时重定向，纯 IPv6 自动放行不断网'
    : ipv6Mode === 'block'
      ? '拒绝 IPv6 53 端口强制回退 IPv4，纯 IPv6 勿用'
      : '保持系统 IPv6 原样；双栈漏拦时建议选智能双栈';
  const aaaaSummary = p.aaaa_policy === 'ipv4_preferred'
    ? '仅在域名有 A 记录时抑制 AAAA，兼顾第三方代理共存与纯 IPv6 站点'
    : p.aaaa_policy === 'nodata_all'
      ? '无条件返回空 AAAA（零 ip6tables 干扰），可能影响纯 IPv6 站点'
      : '关闭；与第三方代理共存且遇 IPv6 漏拦时建议选「优先 IPv4」';
  const httpdnsOn = state.status?.block_httpdns === 'on';
  const sniBlockSupported = state.status?.sni_block_supported === '1';
  const sniBlockOn = state.status?.sni_block === 'on';
  const modeSelect = `<select class="field policy-inline-select" data-policy-field="block_mode" aria-label="拦截返回模式">${modes.map(([value, label]) => `<option value="${value}" ${p.block_mode === value ? 'selected' : ''}>${label}</option>`).join('')}</select>`;
  const ipv6Select = `<select class="field policy-inline-select" data-ipv6-mode aria-label="IPv6 DNS 双栈接管">${ipv6Modes.map(([value, label]) => `<option value="${value}" ${ipv6Mode === value ? 'selected' : ''}>${label}</option>`).join('')}</select>`;
  const aaaaSelect = `<select class="field policy-inline-select" data-policy-field="aaaa_policy" aria-label="纯 DNS 抑制 AAAA">${aaaaModes.map(([value, label]) => `<option value="${value}" ${p.aaaa_policy === value ? 'selected' : ''}>${label}</option>`).join('')}</select>`;
  return `<section class="panel settings-subpage dns-policy-page">
    <div class="panel-head"><div><h2 class="section-title">拦截与缓存策略</h2><p class="section-sub">调整响应模式、乐观缓存与防加密 DNS 绕过，切换后立即应用</p></div><button type="button" class="btn" data-action="dns-policy-close">收起</button></div>
    ${state.dnsPolicyBusy ? '<p class="field-help" role="status">正在读取 DNS 引擎策略…</p>' : ''}
    ${state.dnsPolicyLoaded && info && !info.available ? '<p class="notice warn">当前无法读取 abp-dns.json，下方 DNS 核心策略已停用；其余防火墙/接管开关仍可切换。</p>' : ''}
    <fieldset class="dns-policy-fields" ${disabled ? 'disabled' : ''}>
      <div class="rows m3-group dns-policy-rows">
        ${row('shield', '拦截返回模式', '命中拦截规则时返回的 DNS 响应类型', modeSelect)}
        ${row('refresh', '乐观缓存', '命中过期缓存时先返回再异步刷新，降低解析延迟', toggle('policy-optimistic', p.optimistic_cache === 'on', '乐观缓存'))}
        ${row('shield', '拦截 DoH Canary / DDR', '阻止浏览器与应用探测并自动升级到内置 DoH', toggle('policy-canary', p.block_doh_canary === 'on', '拦截 DoH Canary / DDR'))}
        ${row('globe', '阻断 DoT 853 端口', '防止应用绕过本地 DNS 直连外部 853 端口；VPN 时自动暂停', toggle('policy-block-dot', p.block_dot_853 === 'on', '阻断 DoT 853 端口'))}
        ${p.aaaa_policy_supported ? row('globe', '纯 DNS 抑制 AAAA', aaaaSummary, aaaaSelect) : ''}
        ${p.block_doh_supported ? row('shield', '阻断公共 DoH（443）', '默认关闭；开启后快速拒绝主流公共 DoH 节点 443 端口（豁免本模块自身上游），促使应用回退到本地 DNS。', toggle('policy-block-doh', p.block_doh === 'on', '阻断公共 DoH（443）')) : ''}
      </div>
    </fieldset>
    <fieldset class="dns-policy-fields" ${state.busy ? 'disabled' : ''}>
      <div class="rows m3-group dns-policy-rows">
        ${row('globe', 'IPv6 DNS 双栈接管', ipv6Summary, ipv6Select)}
        ${row('shield', 'HTTPDNS 快速降级', '阻断阿里/腾讯/百度/火山 IPv4 & IPv6 HTTPDNS，回退标准 DNS', toggle('httpdns', httpdnsOn, 'HTTPDNS 快速降级'))}
        ${sniBlockSupported ? row('shield', '零 MitM SNI/QUIC 防绕过（实验）', '默认关闭；仅检查 443 首包 TLS/QUIC SNI 并瞬断命中广告规则的直连，无需证书、不解密流量、VPN 自动避让。', toggle('sni-block', sniBlockOn, '零 MitM SNI/QUIC 防绕过（实验）')) : ''}
      </div>
    </fieldset>
    <div id="dns-policy-feedback" aria-live="polite">${dnsPolicyFeedbackMarkup()}</div>
  </section>`;
}
function renderDNSPolicy() {
  pageFragments.delete('manage');
  const node = $('#dns-policy-panel');
  if (node) node.innerHTML = state.dnsPolicyOpen ? dnsPolicyMarkup() : '';
  const summary = $('[data-action="dns-policy-open"] small');
  if (summary) summary.textContent = dnsPolicySummary();
  const trigger = $('[data-action="dns-policy-open"]');
  if (trigger) trigger.setAttribute('aria-expanded', String(state.dnsPolicyOpen));
  if (state.busy) setBusy(true);
}
let dnsPolicyRequestId = 0;
function parseDNSPolicy(raw) {
  const values = {};
  for (const line of String(raw || '').split(/\r?\n/)) {
    const match = line.match(/^(available|block_mode|optimistic_cache|block_doh_canary|block_dot_853|aaaa_policy|block_doh)=([a-z0-9_]+)$/);
    if (match) values[match[1]] = match[2];
  }
  const aaaaSupported = Object.prototype.hasOwnProperty.call(values, 'aaaa_policy');
  const aaaaPolicy = ['off', 'ipv4_preferred', 'nodata_all'].includes(values.aaaa_policy) ? values.aaaa_policy : 'off';
  const blockDohSupported = Object.prototype.hasOwnProperty.call(values, 'block_doh');
  const blockDoh = values.block_doh === 'on' ? 'on' : 'off';
  if (values.available !== '0' && values.available !== '1') throw new Error('DNS 引擎策略返回格式无效');
  if (!['ip', 'nxdomain', 'refused'].includes(values.block_mode) || !['on', 'off'].includes(values.optimistic_cache) || !['on', 'off'].includes(values.block_doh_canary) || !['on', 'off'].includes(values.block_dot_853)) throw new Error('DNS 引擎策略返回格式无效');
  return { available: values.available === '1', block_mode: values.block_mode, optimistic_cache: values.optimistic_cache, block_doh_canary: values.block_doh_canary, block_dot_853: values.block_dot_853, aaaa_policy: aaaaPolicy, aaaa_policy_supported: aaaaSupported, block_doh: blockDoh, block_doh_supported: blockDohSupported };
}
async function loadDNSPolicy() {
  if (state.dnsPolicyBusy || state.busy) return;
  const requestId = ++dnsPolicyRequestId;
  state.dnsPolicyBusy = true; state.dnsPolicyError = ''; renderDNSPolicy();
  try {
    const result = await exec(`${COMMAND} --dns-policy-info`);
    if (requestId !== dnsPolicyRequestId) return;
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '无法读取 DNS 引擎策略');
    const info = parseDNSPolicy(result.stdout);
    state.dnsPolicyInfo = info;
    state.dnsPolicyDraft = { block_mode: info.block_mode, optimistic_cache: info.optimistic_cache, block_doh_canary: info.block_doh_canary, block_dot_853: info.block_dot_853, aaaa_policy: info.aaaa_policy, aaaa_policy_supported: Boolean(info.aaaa_policy_supported), block_doh: info.block_doh, block_doh_supported: Boolean(info.block_doh_supported) };
    state.dnsPolicyLoaded = true;
  } catch (error) {
    if (requestId === dnsPolicyRequestId) { state.dnsPolicyLoaded = false; state.dnsPolicyInfo = null; state.dnsPolicyError = `${error.message || '读取失败'}；请重试。`; }
  } finally {
    if (requestId === dnsPolicyRequestId) { state.dnsPolicyBusy = false; renderDNSPolicy(); }
  }
}
function dnsPolicyPayload() {
  const p = state.dnsPolicyDraft;
  if (!p || !state.dnsPolicyInfo?.available) throw new Error('请先读取可用的 DNS 引擎策略');
  const base = `${p.block_mode}:${p.optimistic_cache}:${p.block_doh_canary}:${p.block_dot_853}`;
  if (!p.aaaa_policy_supported && !p.block_doh_supported) return base;
  const safeAaaa = ['off', 'ipv4_preferred', 'nodata_all'].includes(p.aaaa_policy) ? p.aaaa_policy : 'off';
  const withAaaa = `${base}:${safeAaaa}`;
  return p.block_doh_supported ? `${withAaaa}:${p.block_doh === 'on' ? 'on' : 'off'}` : withAaaa;
}
async function submitDNSPolicy() {
  await startJob('--dns-policy', dnsPolicyPayload());
}
let dnsRequestId = 0;
async function loadDNS(preserveDraft = false) {
  if (state.dnsLoading || state.dnsBusy) return;
  const requestId = ++dnsRequestId;
  state.dnsLoading = true; state.dnsError = ''; state.dnsResults = []; renderDNSSettings();
  try {
    const result = await exec(`${JOB} dns-info`);
    if (requestId !== dnsRequestId) return;
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '无法读取 DNS 设置');
    const info = JSON.parse(result.stdout), c = info?.config;
    if (!c || !['upstream_dns','bootstrap_dns','fallback_dns'].every(key => Array.isArray(c[key]) && c[key].every(value => typeof value === 'string')) || typeof c.upstream_mode !== 'string' || !/^[a-f0-9]{64}$/.test(info.revision) || typeof info.editable !== 'boolean' || typeof info.backup_available !== 'boolean') throw new Error('DNS 组件返回格式无效，请升级模块后重试');
    state.dnsInfo = info;
    if (!preserveDraft || !state.dnsDraft) state.dnsDraft = JSON.parse(JSON.stringify(c));
  } catch (error) {
    if (requestId === dnsRequestId) { state.dnsInfo = null; state.dnsError = `${error.message || '读取失败'}；草稿未写入，请重新读取后再操作。`; }
  } finally {
    if (requestId === dnsRequestId) { state.dnsLoading = false; renderDNSSettings(); }
  }
}
function fillDNSPreset(preset) {
  if (state.busy || state.dnsLoading || state.dnsBusy || !state.dnsInfo?.editable || !state.dnsDraft) return;
  if (!['plain','doh'].includes(preset)) return;
  state.dnsDraft.upstream_dns = preset === 'doh' ? ['https://dns.alidns.com/dns-query','https://doh.pub/dns-query'] : ['223.5.5.5','119.29.29.29'];
  state.dnsDraft.bootstrap_dns = ['223.5.5.5','119.29.29.29'];
  state.dnsResults = []; state.dnsError = ''; state.dnsMessage = '预设已填入草稿，尚未修改当前 DNS。'; renderDNSSettings();
}
function dnsEditPayload() {
  if (!state.dnsInfo?.editable || !state.dnsDraft) throw new Error('请先读取可编辑的 DNS 配置');
  if (!state.dnsDraft.upstream_dns.length) throw new Error('至少填写一个上游 DNS');
  const encoded = aiPayload({ config: state.dnsDraft, revision: state.dnsInfo.revision });
  if (encoded.length > 24000) throw new Error('DNS 设置过长，请减少地址或直接编辑 abp-dns.json');
  return encoded;
}
async function testDNS() {
  if (state.busy || state.dnsLoading || state.dnsBusy) return;
  let payload;
  try { payload = dnsEditPayload(); } catch (error) { state.dnsError = error.message; renderDNSSettings(); return; }
  const requestId = ++dnsRequestId;
  state.dnsLoading = true; state.dnsError = ''; state.dnsResults = []; state.dnsMessage = ''; renderDNSSettings();
  try {
    const result = await exec(`${JOB} dns-test ${shellArg(payload)}`);
    if (requestId !== dnsRequestId) return;
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || 'DNS 测试未完成');
    const rows = JSON.parse(result.stdout);
    if (!Array.isArray(rows) || !rows.length || rows.some(row => typeof row?.server !== 'string' || typeof row.ok !== 'boolean')) throw new Error('DNS 测试结果格式无效');
    state.dnsResults = rows;
    state.dnsMessage = rows.every(row => row.ok) ? '测试查询全部通过；当前 DNS 配置尚未更改。' : '存在测试失败的地址；当前 DNS 配置尚未更改，请调整后重试。';
  } catch (error) {
    if (requestId === dnsRequestId) state.dnsError = error.message || 'DNS 测试失败';
  } finally {
    if (requestId === dnsRequestId) { state.dnsLoading = false; renderDNSSettings(); }
  }
}
async function saveDNS(restore = false) {
  if (state.busy || state.dnsLoading || state.dnsBusy) return;
  try {
    const payload = restore ? aiPayload({ revision: state.dnsInfo?.revision }) : dnsEditPayload();
    if (restore && !state.dnsInfo.backup_available) throw new Error('尚无 DNS 恢复点');
    confirm(restore ? '恢复上次 DNS 配置？' : '测试并保存 DNS 设置？', restore ? '恢复上次保存前的 DNS 设置，不要求外网测试通过。只恢复 DNS 字段，不覆盖名单或账号。' : '会在设备当前网络测试所填地址，通过后保存，并保留操作前的私有恢复点。DNS 设置变化可能影响解析。', restore ? '恢复配置' : '测试并保存', async () => {
      haptic('confirm');
      try { state.dnsError = ''; state.dnsMessage = '后台正在处理 DNS 设置，可在运行日志查看结果。'; await startJob(restore ? '--dns-restore' : '--dns-save', payload); renderDNSSettings(); }
      catch (error) { state.dnsError = error.message; renderDNSSettings(); }
    });
  } catch (error) { state.dnsError = error.message; renderDNSSettings(); }
}
async function clearDNSCache() {
  if (state.busy || state.dnsBusy || state.dnsLoading) return;
  state.dnsBusy = true; state.dnsError = ''; state.dnsMessage = ''; renderDNSSettings();
  try {
    const result = await exec(`${COMMAND} --clear-cache`);
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '清理 DNS 缓存失败');
    await refreshStatus(true, true);
    state.dnsMessage = 'DNS 缓存已清理';
    renderDNSSettings();
    toast('DNS 缓存已清理');
  } catch (error) {
    state.dnsError = error.message || '清理 DNS 缓存失败';
    renderDNSSettings();
    toast(state.dnsError);
  } finally {
    state.dnsBusy = false; renderDNSSettings();
  }
}
// Zeroing the cumulative counters is no longer offered from the WebUI: the
// weekly statistics reset themselves on the ISO rollover, so the manual entry
// and its handler were removed here. `bindhosts.sh --reset-stats` stays
// available for CLI use.
function validAppFilterKey(key) { return typeof key === 'string' && key.length <= 265 && /^(0|[1-9][0-9]{0,4}):[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$/.test(key) && Number(key.split(':')[0]) <= 21473; }
function findInstalledAppByPackageInput(rawInput, apps = state.apps) {
  const pkg = String(rawInput || '').trim().replace(/^\.+|\.+$/g, '').toLowerCase();
  if (!pkg || !Array.isArray(apps)) return null;
  return apps.find(app => String(app?.packageName || '').toLowerCase() === pkg) || null;
}
let appFilterCache = null;
function appFilterEntries() {
  // Catalogue reloads and exclusion changes replace their arrays, invalidating this cache.
  if (!appFilterCache || appFilterCache.apps !== state.apps || appFilterCache.excluded !== state.appFilterExcluded) {
    const entries = new Map(state.apps.map(app => [`0:${app.packageName}`, { ...app, key: `0:${app.packageName}`, listed: true }]));
    for (const key of state.appFilterExcluded) {
      if (!entries.has(key)) entries.set(key, { key, packageName: key.split(':')[1], label: key.split(':')[1], listed: false });
    }
    const excluded = new Set(state.appFilterExcluded);
    const sorted = [...entries.values()].sort((a, b) => Number(excluded.has(b.key)) - Number(excluded.has(a.key)) || a.label.localeCompare(b.label, 'zh-CN'));
    appFilterCache = { apps: state.apps, excluded: state.appFilterExcluded, excludedKeys: excluded, entries: sorted,
      search: sorted.map(app => `${app.label} ${app.key}`.normalize('NFKC').toLowerCase()) };
  }
  const query = state.appFilterQuery.trim().normalize('NFKC').toLowerCase();
  return query ? appFilterCache.entries.filter((app, index) => appFilterCache.search[index].includes(query)) : appFilterCache.entries.slice();
}
function appFilterResultsMarkup() {
  const entries = appFilterEntries(), count = Math.max(1, Math.ceil(entries.length / LIST_PAGE_SIZE));
  state.appFilterPage = Math.min(Math.max(0, state.appFilterPage), count - 1);
  const disabled = state.busy || state.appFilterBusy || state.appFilterLoading || !state.appFilterLoaded;
  const rows = entries.slice(state.appFilterPage * LIST_PAGE_SIZE, (state.appFilterPage + 1) * LIST_PAGE_SIZE).map(app => {
    const excluded = appFilterCache.excludedKeys.has(app.key);
    const detail = `${app.packageName}${app.key.startsWith('0:') ? '' : ` · 用户 ${app.key.split(':')[0]}`}${app.listed ? '' : ' · 当前应用列表不可见，可恢复参与过滤'}`;
    return `<div class="app-filter-row"><div class="app-filter-copy"><strong>${appIcon(app.packageName)}${esc(app.label)}</strong><small>${esc(detail)}</small><span class="${excluded ? 'status-warn' : 'status-active'}">${excluded ? '已排除' : '参与过滤'}</span></div><label class="switch" aria-label="${esc(`${app.label} 参与模块 DNS 过滤`)}"><input type="checkbox" data-app-filter="${esc(app.key)}" ${excluded ? '' : 'checked'} ${disabled ? 'disabled' : ''}><span class="track"></span></label></div>`;
  }).join('');
  return `${state.appFilterLoading || state.appsLoading ? '<p class="field-help" role="status">正在读取应用与过滤范围…</p>' : ''}${state.appFilterError ? `<p class="notice warn" role="alert">${esc(state.appFilterError)}</p>` : ''}${state.appsError ? `<p class="notice warn" role="alert">应用列表读取失败：${esc(state.appsError)}。已保存的排除项仍可管理，请点刷新重试。</p>` : ''}${state.appFilterMessage ? `<p class="field-help" role="status">${esc(state.appFilterMessage)}</p>` : ''}<div class="app-filter-list" aria-busy="${state.appFilterBusy || state.appFilterLoading}">${rows || `<p class="empty-state">${state.appFilterLoading || state.appsLoading ? '正在加载…' : state.appFilterQuery.trim() ? '没有匹配的应用' : '当前列表没有应用或排除项，可刷新重试'}</p>`}</div>${entries.length > LIST_PAGE_SIZE ? paginationNav('app-filter-page', state.appFilterPage, count, `${state.appFilterPage + 1} / ${count} 页 · ${entries.length} 项`, '应用过滤分页', '', disabled) : ''}`;
}
function appFilterScopeSummary() {
  const count = state.appFilterExcluded.length;
  return count ? `应用过滤 · 已排除 ${count} 个应用` : '应用过滤 · 全部应用参与模块 DNS 接管';
}
function tproxyCardMarkup() {
  const s = state.status || {};
  const supported = s.tproxy_supported === '1';
  const enabled = s.per_app_tproxy === 'on';
  const busy = state.appFilterBusy || state.appFilterLoading || state.tproxyBusy || state.busy;
  const disabled = !supported || busy;
  const hint = supported ? '' : '<small class="tproxy-hint">当前内核不支持，已自动使用全局重定向</small>';
  return `<div class="tproxy-card${disabled ? ' is-disabled' : ''}"><div class="tproxy-copy"><strong>分应用精准接管（TPROXY）</strong><small>Android 12+ 内核级按 App 隔离，排除应用绝不误拦，域名观察可显示真实来源 App。</small>${hint}</div><label class="switch" aria-label="分应用精准接管（TPROXY）"><input type="checkbox" data-tproxy-toggle ${enabled ? 'checked' : ''} ${disabled ? 'disabled' : ''}><span class="track"></span></label></div>`;
}
async function setPerAppTproxy(enabled) {
  if (state.appFilterBusy || state.tproxyBusy || state.job) return;
  state.tproxyBusy = true; state.appFilterError = ''; state.appFilterMessage = ''; renderAppFilter();
  try {
    // Restarting the DNS takeover can outlast the 30s exec window, so run it as
    // a monitored background job; completion refreshes status and this card.
    await startJob('--set-per-app-tproxy', enabled ? 'on' : 'off');
    state.appFilterMessage = '正在切换接管方式…';
  } catch (error) {
    state.appFilterError = `${error.message || '应用失败'}；请刷新确认当前接管方式后重试。`;
  } finally { state.tproxyBusy = false; renderAppFilter(); }
}
function appFilterMarkup() {
  if (!state.appFilterOpen) return '';
  return `<div id="app-filter-editor" class="panel settings-editor"><div class="panel-head"><div><h2 class="section-title">选择应用</h2><p class="section-sub">按应用控制模块 DNS 接管范围</p></div><button type="button" class="btn" data-action="app-filter-close">收起</button></div>${tproxyCardMarkup()}<p class="field-help">显示主用户应用；修改后立即应用，无需更新订阅。</p><div class="app-filter-tools"><input id="app-filter-search" class="field" type="search" value="${esc(state.appFilterQuery)}" placeholder="搜索应用名称或包名" aria-label="搜索应用名称或包名"><button type="button" class="btn" data-action="app-filter-reload" ${state.appFilterLoading || state.appFilterBusy || state.appsLoading ? 'disabled' : ''}>刷新 / 重试</button></div><div id="app-filter-results" aria-live="polite">${appFilterResultsMarkup()}</div><details class="more-help"><summary>过滤范围与效果说明</summary><p>已保存但当前列表不可见的排除项也会保留。开关表示模块 DNS 接管范围；接管关闭或 VPN 旁路时不接管流量。系统 DNS 缓存和已有连接可能延后效果；共享 UID 的应用会一起受影响，应用自带加密 DNS 可能绕过模块。开关不代表应用广告已消失。</p></details></div>`;
}
function renderAppFilter() {
  pageFragments.delete('manage');
  const node = $('#app-filter-panel'); if (node) node.innerHTML = appFilterMarkup();
  $$('[data-action="app-filter-open"]').forEach(button => {
    button.setAttribute('aria-expanded', String(state.appFilterOpen));
    const summary = $('small', button);
    if (summary) summary.textContent = appFilterScopeSummary();
  });
  if (state.busy) setBusy(true);
}
const ALL_SETTINGS_PANELS = ['trustedWifiOpen', 'appFilterOpen', 'dnsOpen', 'dnsPolicyOpen', 'backupOpen', 'aiSettingsOpen'];
function closeSettingsPanels(keys) {
  const targets = {
    trustedWifiOpen: ['#trusted-wifi-panel', 'trusted-wifi-open'],
    appFilterOpen: ['#app-filter-panel', 'app-filter-open'],
    dnsOpen: ['#dns-settings-panel', 'dns-settings'],
    dnsPolicyOpen: ['#dns-policy-panel', 'dns-policy-open'],
    backupOpen: ['#backup-panel', 'backup-open'],
    aiSettingsOpen: ['#ai-settings-panel', 'ai-settings'],
  };
  for (const key of keys) {
    const target = targets[key];
    if (!target) continue;
    state[key] = false;
    if (key === 'trustedWifiOpen') { trustedWifiRequestId += 1; state.trustedWifiLoading = false; }
    if (key === 'appFilterOpen') { appFilterRequestId += 1; state.appFilterLoading = false; }
    if (key === 'dnsOpen') { dnsRequestId += 1; state.dnsLoading = false; }
    if (key === 'dnsPolicyOpen') { dnsPolicyRequestId += 1; state.dnsPolicyBusy = false; }
    const panel = $(target[0]);
    if (panel) panel.innerHTML = '';
    $$(`[data-action="${target[1]}"]`).forEach(button => button.setAttribute('aria-expanded', 'false'));
  }
  if (keys.length) pageFragments.delete('manage');
}
function closeOtherSettingsPanels(keep) {
  closeSettingsPanels(ALL_SETTINGS_PANELS.filter(key => key !== keep));
}
function renderAppFilterResults() {
  pageFragments.delete('manage');
  const node = $('#app-filter-results'); if (node) node.innerHTML = appFilterResultsMarkup();
}
async function loadAppFilter() {
  if (state.appFilterLoading || state.appFilterBusy) return;
  const requestId = ++appFilterRequestId;
  state.appFilterLoading = true; state.appFilterError = ''; state.appFilterMessage = ''; renderAppFilter();
  try {
    const result = await exec(`${JOB} config app-filter-list`);
    if (requestId !== appFilterRequestId) return;
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '无法读取应用过滤范围');
    const keys = String(result.stdout || '').split(/\r?\n/).filter(Boolean).map(line => {
      const [kind, key, extra] = line.split('\t');
      if (kind !== 'excluded' || !validAppFilterKey(key) || extra !== undefined) throw new Error('应用过滤返回格式无效，请升级模块后重试');
      return key;
    });
    state.appFilterExcluded = [...new Set(keys)]; state.appFilterLoaded = true;
  } catch (error) { if (requestId === appFilterRequestId) { state.appFilterLoaded = false; state.appFilterError = `${error.message || '读取失败'}；未修改过滤范围，请刷新重试。`; } }
  finally { if (requestId === appFilterRequestId) { state.appFilterLoading = false; renderAppFilter(); } }
}
function resetAppFilter() {
  ++appFilterRequestId;
  Object.assign(state, { appFilterExcluded: [], appFilterLoaded: false, appFilterLoading: false, appFilterBusy: false, appFilterError: '', appFilterMessage: '', appFilterQuery: '', appFilterPage: 0 });
  renderAppFilter();
}
async function setAppFilter(key, enabled) {
  if (state.busy || state.appFilterBusy || state.appFilterLoading || !state.appFilterLoaded || !validAppFilterKey(key)) return;
  state.appFilterBusy = true; state.appFilterError = ''; state.appFilterMessage = ''; setBusy(true); renderAppFilter();
  try {
    const result = await runConfig('app-filter-set', key, enabled ? 'on' : 'off');
    state.appFilterExcluded = enabled ? state.appFilterExcluded.filter(value => value !== key) : [...new Set([...state.appFilterExcluded, key])];
    state.appFilterMessage = textOf(result) || '应用过滤设置已保存；无需更新订阅。';
  } catch (error) { state.appFilterLoaded = false; state.appFilterError = `${error.message || '应用失败'}；请刷新确认当前过滤范围后重试。`; }
  finally { state.appFilterBusy = false; setBusy(false); renderAppFilter(); }
}
const PROJECT_URL = 'https://github.com/Ccmra404/AdBlock-Pro';
const RELEASES_URL = `${PROJECT_URL}/releases`;
const SUPPORT_URL = 'https://adblockpro.ccmra.top/support/';
function installedModuleVersion() {
  const match = String(state.status?.module || '').match(/version=([^\s/]+)/);
  return match ? match[1] : '';
}
function updateCheckSummary() {
  if (state.updateCheckBusy) return '正在检查更新…';
  if (state.updateCheck?.hasUpdate) return `发现新版本 ${state.updateCheck.remoteVersion}`;
  if (state.updateCheck?.upToDate) return `已是最新 · ${state.updateCheck.currentVersion}`;
  if (state.updateCheck?.localNewer) return `本地版本较新 · ${state.updateCheck.currentVersion}`;
  if (state.updateCheck?.unknownCurrent) return `远端版本 ${state.updateCheck.remoteVersion} · 本地版本未知`;
  const ver = installedModuleVersion();
  return ver ? `当前版本 ${ver} · 点击检查` : '点击检查新版本';
}
function aboutUpdateMarkup() {
  const u = state.updateCheck;
  if (!u || u.upToDate || u.localNewer) return '';
  if (u.error) return `<div class="notice warn module-update-notice"><div class="module-update-copy"><p>${esc(u.error)}</p></div><div class="btn-row module-update-actions"><button type="button" class="btn" data-action="open-release-link">${icon('download')} 前往 GitHub Releases</button></div></div>`;
  if (u.unknownCurrent) return `<div class="notice warn module-update-notice"><div class="module-update-copy"><p>无法确认本地版本编号，请核对官方 Releases（最新官方版本 ${esc(u.remoteVersion)}）。</p></div><div class="btn-row module-update-actions"><button type="button" class="btn" data-action="open-release-link">${icon('download')} 前往 GitHub Releases</button></div></div>`;
  return `<div class="notice module-update-notice"><div class="module-update-copy"><strong class="module-update-title">发现新版本 ${esc(u.remoteVersion)}</strong><p>当前 ${esc(u.currentVersion)}。点击下方按钮前往 GitHub Releases 下载安装包，再通过 KernelSU / Magisk / APatch 管理器手动安装。</p></div><div class="btn-row module-update-actions"><button type="button" class="btn btn-primary" data-action="open-release-link">${icon('download')} 前往 GitHub 下载更新</button></div></div>`;
}
function syncUpdateCheckView() {
  if (state.page !== 'manage') return;
  const button = $('[data-action="check-module-update"]');
  if (button) {
    button.disabled = state.updateCheckBusy;
    const small = $('small', button);
    if (small) small.textContent = updateCheckSummary();
  }
  const box = $('#about-update-status');
  if (box) box.innerHTML = aboutUpdateMarkup();
}
const openUrlAvailable = () => typeof window !== 'undefined' && typeof window.ksu?.openUrl === 'function';

// Standalone app: the native bridge. KernelSU/APatch hosts: am start through
// the Root shell, the same route used for the other external links. The last
// resort copies the URL so nothing is ever lost.
async function openInBrowser(url, label = '链接') {
  if (!HTTPS_URL.test(String(url ?? ''))) throw new Error('不允许的外部链接');
  if (openUrlAvailable()) {
    try { if (window.ksu.openUrl(url) !== false) return; } catch { /* fall through */ }
  }
  try {
    const result = await exec(`am start --user 0 -a android.intent.action.VIEW -d ${shellArg(url)}`);
    if (Number(result?.errno) === 0) return;
  } catch { /* fall through */ }
  await copyText(url);
  toast(`未能直接跳转浏览器，已复制${label}`);
}

// ---------------------------------------------------------- feedback ----
// In-app feedback: the page only collects four fields and hands them to
// scripts/feedback-submit.sh through the Root shell. The App's loopback control
// client lives in native code, so webroot/ never performs direct network
// requests itself. The sheet is a native <dialog> outside the page fragment so
// typing and re-renders never close it.
const FEEDBACK_KINDS = [['ad_leak', '广告漏拦'], ['false_positive', '页面误杀'], ['network_conflict', '断网 / 代理冲突'], ['other', '其他建议']];
const FEEDBACK_MAX_BYTES = 65536;
const FEEDBACK_RECEIPT = /^FB-[A-Za-z0-9-]{1,40}$/;
function feedbackKindValid(kind = state.feedbackKind) { return FEEDBACK_KINDS.some(([id]) => id === kind); }
function feedbackTextValid(text = state.feedbackText) { return String(text ?? '').trim().length >= 6; }
function parseFeedbackReply(stdout) {
  const line = String(stdout ?? '').trim().split(/\r?\n/).filter(Boolean).pop() || '';
  try {
    const doc = JSON.parse(line);
    return doc && typeof doc === 'object' ? doc : null;
  } catch { return null; }
}
function feedbackPayloadJson() {
  return JSON.stringify({
    schema_version: 1,
    kind: state.feedbackKind,
    description: String(state.feedbackText ?? '').trim(),
    contact: String(state.feedbackContact ?? '').trim(),
    include_diag: Boolean(state.feedbackIncludeDiag),
  });
}
function feedbackCommand(mode) {
  const encoded = value => shellArg(encodeTextBase64(String(value ?? '').trim()));
  return `${COMMAND} --feedback ${mode} --kind ${shellArg(state.feedbackKind)} --description ${encoded(state.feedbackText)} --contact ${encoded(state.feedbackContact)} --diag ${state.feedbackIncludeDiag ? '1' : '0'}`;
}
function unreadFeedbackCount() {
  return (state.feedbackTickets || []).reduce((sum, t) => sum + Math.max(0, (Number(t.knownDevCount) || 0) - (Number(t.seenDevCount) || 0)), 0);
}
function saveNewFeedbackTicket(id, replyToken, kind, description) {
  const preview = String(description || '').trim().replace(/\s+/g, ' ').slice(0, 80);
  const fresh = {
    id,
    replyToken: String(replyToken || ''),
    kind,
    preview,
    createdAt: Date.now(),
    issueState: 'open',
    seenDevCount: 0,
    knownDevCount: 0,
    remainingFollowups: 5,
    replies: [],
  };
  state.feedbackTickets = [fresh, ...(state.feedbackTickets || []).filter(t => t.id !== id)].slice(0, 20);
  saveFeedbackTickets();
}
function applyFeedbackTicketStatus(id, st, markRead = false) {
  const replies = Array.isArray(st?.replies) ? st.replies.filter(r => r && typeof r.body === 'string' && r.body.trim()) : [];
  const devCount = replies.filter(r => r.role !== 'user').length;
  state.feedbackTickets = (state.feedbackTickets || []).map(t => {
    if (t.id !== id) return t;
    const known = Math.max(Number(t.knownDevCount) || 0, devCount);
    const seen = markRead ? known : Math.min(Number(t.seenDevCount) || 0, known);
    return {
      ...t,
      issueState: st.issue_state === 'closed' ? 'closed' : 'open',
      knownDevCount: known,
      seenDevCount: seen,
      remainingFollowups: Number.isFinite(Number(st.remaining_followups)) ? Math.max(0, Number(st.remaining_followups)) : 5,
      replies,
    };
  });
  saveFeedbackTickets();
}
function markFeedbackTicketsRead() {
  let changed = false;
  state.feedbackTickets = (state.feedbackTickets || []).map(t => {
    const known = Number(t.knownDevCount) || 0;
    const seen = Number(t.seenDevCount) || 0;
    if (known > seen) { changed = true; return { ...t, seenDevCount: known }; }
    return t;
  });
  if (changed) { saveFeedbackTickets(); renderDiagnostics(); }
  syncNavFeedbackBadge();
}
function feedbackHeaderMarkup() {
  const unread = unreadFeedbackCount();
  const count = (state.feedbackTickets || []).length;
  const historyLabel = unread > 0 ? `我的记录 (${unread} 未读)` : `我的记录 (${count})`;
  const tab = (id, label) => `<button type="button" class="segment${state.feedbackTab === id ? ' selected' : ''}" role="tab" aria-selected="${state.feedbackTab === id}" data-action="feedback-tab" data-tab="${id}">${label}</button>`;
  return `<div class="sheet-handle" aria-hidden="true"></div><header class="feedback-sheet-head">
    <div><h2 id="feedback-title" class="feedback-sheet-title">问题反馈</h2><p class="feedback-sheet-sub">直接提交给开发者，无需登录 GitHub</p></div>
    <button type="button" class="feedback-close" data-action="feedback-close" aria-label="关闭问题反馈">×</button>
  </header>
  <div class="segmented feedback-tabs" role="tablist">${tab('new', '新建反馈')}${tab('history', historyLabel)}</div>`;
}
function feedbackFailureMarkup() {
  const exported = state.feedbackExportPath ? `<p class="field-help diag-path feedback-export-path">已导出：<code>${esc(state.feedbackExportPath)}</code></p>` : '';
  return `<div class="notice warn feedback-failure" role="alert">
    <span>提交失败，内容已保留：${esc(state.feedbackError)}</span>
    <div class="feedback-failure-actions"><button type="button" class="btn btn-primary" data-action="feedback-submit"${state.feedbackBusy ? ' disabled' : ''}>重试提交</button><button type="button" class="btn" data-action="feedback-export"${state.feedbackExportBusy ? ' disabled' : ''}>导出本地诊断包（含本次描述）</button></div>
    ${exported}
  </div>`;
}
function feedbackReceiptMarkup() {
  return `<div class="feedback-sheet-scroll">${feedbackHeaderMarkup()}
    <div class="feedback-receipt-view" role="status">
      <span class="feedback-receipt-check">${icon('check')}</span>
      <h3>已收到你的反馈</h3>
      <p class="field-help">开发者回复后将同步到「我的记录」，无需外加联系方式。</p>
      <div class="feedback-receipt-code"><code>${esc(state.feedbackReceiptId)}</code><button type="button" class="btn" data-action="feedback-copy-receipt">${icon('copy')} 复制编号</button></div>
      <div class="feedback-failure-actions" style="width:100%"><button type="button" class="btn" data-action="feedback-tab" data-tab="history">查看进度</button><button type="button" class="btn btn-primary" data-action="feedback-reset">返回继续反馈</button></div>
    </div>
  </div>`;
}
function feedbackHistoryMarkup() {
  const tickets = state.feedbackTickets || [];
  const hasTracked = tickets.some(t => t.replyToken);
  const kindLabel = k => (FEEDBACK_KINDS.find(([id]) => id === k)?.[1]) || '其他建议';
  const cards = tickets.length ? tickets.map(t => {
    const isClosed = t.issueState === 'closed';
    const hasDev = Array.isArray(t.replies) && t.replies.some(r => r.role !== 'user');
    const pill = isClosed ? '<span class="tag">已关闭</span>' : hasDev ? '<span class="tag green">有回复</span>' : '<span class="tag">处理中</span>';
    const date = t.createdAt ? new Date(t.createdAt).toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' }) : '';
    const replies = (t.replies || []).map(r => `<div class="feedback-reply-bubble ${r.role === 'user' ? 'is-user' : 'is-dev'}"><b>${r.role === 'user' ? '我的补充' : '开发者回复'}</b><p>${esc(r.body)}</p></div>`).join('');
    const canFollowup = t.replyToken && !isClosed && (Number(t.remainingFollowups) || 0) > 0;
    const draft = String((state.feedbackFollowupDrafts || {})[t.id] || '');
    const err = (state.feedbackFollowupErrors || {})[t.id] || '';
    const followupBox = canFollowup ? `${err ? `<p class="notice warn">${esc(err)}</p>` : ''}<div class="feedback-followup-row"><input class="field" data-feedback-followup="${esc(t.id)}" maxlength="1500" placeholder="补充说明（剩余 ${t.remainingFollowups} 次）" value="${esc(draft)}" ${state.feedbackFollowupSending === t.id ? 'disabled' : ''}><button type="button" class="btn" data-action="feedback-send-followup" data-ticket-id="${esc(t.id)}" ${state.feedbackFollowupSending ? 'disabled' : ''}>${state.feedbackFollowupSending === t.id ? '发送中' : '发送'}</button></div>` : '';
    const legacy = !t.replyToken ? '<p class="field-help">旧版回执不支持在线进度查询</p>' : '';
    return `<article class="feedback-ticket"><div class="feedback-ticket-head"><strong>${esc(kindLabel(t.kind))}</strong><span class="field-help">${esc(date)}</span>${pill}</div><div class="feedback-ticket-id"><code>${esc(t.id)}</code></div>${t.preview ? `<p class="feedback-ticket-preview">${esc(t.preview)}</p>` : ''}${replies ? `<div class="feedback-reply-list">${replies}</div>` : ''}${legacy}${followupBox}</article>`;
  }).join('') : '<div class="empty-state">暂无本机反馈记录；提交后可在此查看开发者回复与状态。</div>';
  return `<div class="feedback-sheet-scroll">${feedbackHeaderMarkup()}<div class="feedback-history-toolbar"><span class="field-help">仅保存本机提交记录与回复</span><button type="button" class="btn" data-action="feedback-refresh-history" ${state.feedbackHistoryRefreshing || !hasTracked ? 'disabled' : ''}>${state.feedbackHistoryRefreshing ? '刷新中…' : '刷新进度'}</button></div><div class="feedback-ticket-list">${cards}</div></div>`;
}
function feedbackFormMarkup() {
  const kinds = FEEDBACK_KINDS.map(([id, label]) => {
    const selected = state.feedbackKind === id;
    return `<button type="button" class="feedback-chip${selected ? ' is-selected' : ''}" data-action="feedback-kind" data-kind="${id}" aria-pressed="${selected ? 'true' : 'false'}">${selected ? icon('check') : ''}<span>${label}</span></button>`;
  }).join('');
  const count = String(state.feedbackText ?? '').length;
  const previewOpen = Boolean(state.feedbackPreviewOpen);
  const exported = state.feedbackExportPath && !state.feedbackError
    ? `<p class="field-help diag-path feedback-export-path">已导出：<code>${esc(state.feedbackExportPath)}</code></p>` : '';
  return `<div class="feedback-sheet-scroll">${feedbackHeaderMarkup()}
    ${state.feedbackError ? feedbackFailureMarkup() : ''}
    <div class="feedback-form">
      <div class="feedback-section">
        <span class="feedback-label">反馈类型</span>
        <div class="feedback-kind-grid" role="group" aria-label="反馈类型">${kinds}</div>
      </div>
      <div class="feedback-card feedback-text-card">
        <label class="feedback-field" for="feedback-text">
          <span class="feedback-label-row"><span>发生了什么</span><span id="feedback-counter" class="feedback-counter">${count} / 2000</span></span>
          <textarea class="field" id="feedback-text" maxlength="2000" placeholder="如：打开 XX App 仍有开屏广告" aria-required="true">${esc(state.feedbackText)}</textarea>
        </label>
        <p class="field-help feedback-attach-hint">暂不支持直接附截图；如需附图可留联系方式或在 GitHub Issue 补充。</p>
        <label class="feedback-field" for="feedback-contact">
          <span class="feedback-label-row"><span>联系方式</span><span class="feedback-optional">选填 · 仅开发者可见</span></span>
          <input class="field" id="feedback-contact" type="text" maxlength="120" autocomplete="off" value="${esc(state.feedbackContact)}" placeholder="酷安 ID / 邮箱，方便回访">
        </label>
      </div>
      <div class="feedback-card feedback-diag-card">
        <div class="feedback-diag-head">
          <div><strong>附带脱敏诊断摘要</strong><p class="field-help">仅附加脱敏后的系统与运行摘要，可随时关闭。</p></div>
          <label class="switch"><input type="checkbox" id="feedback-diag" aria-label="附带脱敏诊断摘要"${state.feedbackIncludeDiag ? ' checked' : ''}><span class="track"></span></label>
        </div>
        <div class="feedback-privacy" aria-label="脱敏说明"><span>${icon('check')}已剔除密码与密钥</span><span>${icon('check')}不含查询记录</span><span>${icon('check')}不含个人名单与 Wi-Fi 名</span></div>
        <div class="feedback-preview">
          <button type="button" class="feedback-preview-toggle" data-action="feedback-preview-toggle" aria-expanded="${previewOpen ? 'true' : 'false'}" aria-controls="feedback-preview-text">预览将发送的脱敏内容${icon('chevron')}</button>
          <div class="feedback-preview-wrap${previewOpen ? ' is-open' : ''}" id="feedback-preview-box">
            <div class="feedback-preview-inner"><pre id="feedback-preview-text">${esc(state.feedbackPreview || '展开后由本机生成，不上传原始日志。')}</pre></div>
          </div>
        </div>
      </div>
      <button type="button" class="btn btn-primary feedback-submit" data-action="feedback-submit"${state.feedbackBusy ? ' disabled' : ''}>${state.feedbackBusy ? '正在提交…' : '一键提交反馈'}</button>
      <button type="button" class="feedback-export-link" data-action="feedback-export"${state.feedbackExportBusy ? ' disabled' : ''}>${state.feedbackExportBusy ? '正在导出本地诊断包…' : '离线或仅导出本地诊断包'}</button>
      ${exported}
    </div>
  </div>`;
}
function feedbackMarkup() {
  if (state.feedbackTab === 'history') return feedbackHistoryMarkup();
  return state.feedbackReceiptId ? feedbackReceiptMarkup() : feedbackFormMarkup();
}
function renderFeedbackSheet() {
  const host = $('#feedback-sheet');
  if (host) host.innerHTML = feedbackMarkup();
}
function openFeedbackSheet() {
  state.feedbackOpen = true;
  if (unreadFeedbackCount() > 0) state.feedbackTab = 'history';
  renderFeedbackSheet();
  const sheet = $('#feedback-sheet');
  if (sheet && !sheet.open) {
    try { sheet.showModal(); } catch { /* already open */ }
  }
  if (sheet) setModalOpen(true);
  if (state.feedbackTab === 'history') {
    markFeedbackTicketsRead();
    void refreshFeedbackHistory(true);
  } else if (state.feedbackPreviewOpen && feedbackKindValid() && feedbackTextValid()) {
    void loadFeedbackPreview();
  }
}
async function refreshFeedbackHistory(markRead = true) {
  const targets = (state.feedbackTickets || []).filter(t => t.replyToken).slice(0, 5);
  if (!targets.length || state.feedbackHistoryRefreshing) return;
  state.feedbackHistoryRefreshing = true;
  if (state.feedbackOpen && state.feedbackTab === 'history') renderFeedbackSheet();
  try {
    for (const t of targets) {
      const result = await exec(`${COMMAND} --feedback status --id ${shellArg(t.id)} --token ${shellArg(t.replyToken)}`);
      const reply = parseFeedbackReply(result?.stdout);
      if (Number(result?.errno) === 0 && reply && reply.ok === true) {
        applyFeedbackTicketStatus(t.id, reply, markRead);
      }
    }
    if (markRead) markFeedbackTicketsRead();
    renderDiagnostics();
  } finally {
    state.feedbackHistoryRefreshing = false;
    syncNavFeedbackBadge();
    if (state.feedbackOpen && state.feedbackTab === 'history') renderFeedbackSheet();
  }
}
async function sendFeedbackFollowup(id) {
  const t = (state.feedbackTickets || []).find(item => item.id === id);
  const draft = String((state.feedbackFollowupDrafts || {})[id] || '').trim();
  if (!t || !t.replyToken || draft.length < 2 || state.feedbackFollowupSending) return;
  state.feedbackFollowupSending = id;
  state.feedbackFollowupErrors = { ...(state.feedbackFollowupErrors || {}), [id]: '' };
  renderFeedbackSheet();
  try {
    const res = await exec(`${COMMAND} --feedback reply --id ${shellArg(t.id)} --token ${shellArg(t.replyToken)} --description ${shellArg(encodeTextBase64(draft))}`);
    const parsed = parseFeedbackReply(res?.stdout);
    if (Number(res?.errno) !== 0 || !parsed || parsed.ok !== true) {
      throw new Error(parsed?.message || textOf(res) || '发送失败');
    }
    state.feedbackFollowupDrafts = { ...(state.feedbackFollowupDrafts || {}), [id]: '' };
    const stRes = await exec(`${COMMAND} --feedback status --id ${shellArg(t.id)} --token ${shellArg(t.replyToken)}`);
    const stParsed = parseFeedbackReply(stRes?.stdout);
    if (Number(stRes?.errno) === 0 && stParsed?.ok === true) applyFeedbackTicketStatus(t.id, stParsed, true);
    toast('补充说明已发送');
  } catch (error) {
    state.feedbackFollowupErrors = { ...(state.feedbackFollowupErrors || {}), [id]: String(error?.message || error) || '发送失败' };
  } finally {
    state.feedbackFollowupSending = '';
    renderFeedbackSheet();
  }
}
function closeFeedbackSheet() {
  state.feedbackOpen = false;
  const sheet = $('#feedback-sheet');
  if (sheet?.open) sheet.close();
  syncModalOpenClass();
}
function resetFeedbackForm() {
  state.feedbackReceiptId = '';
  state.feedbackError = '';
  state.feedbackExportPath = '';
  renderFeedbackSheet();
}
function invalidateFeedbackPreview() {
  state.feedbackPreview = '';
  const host = $('#feedback-preview-text');
  if (host && state.feedbackPreviewOpen) host.textContent = '内容已修改，重新展开后可刷新预览。';
}
function toggleFeedbackPreview() {
  state.feedbackPreviewOpen = !state.feedbackPreviewOpen;
  const box = $('#feedback-preview-box');
  if (box?.classList) box.classList.toggle('is-open', state.feedbackPreviewOpen);
  const button = $('[data-action="feedback-preview-toggle"]');
  if (button) button.setAttribute('aria-expanded', state.feedbackPreviewOpen ? 'true' : 'false');
  if (!state.feedbackPreviewOpen) return;
  if (feedbackKindValid() && feedbackTextValid()) { void loadFeedbackPreview(); return; }
  state.feedbackPreview = '请先选择反馈类型并填写至少 6 个字的描述。';
  const host = $('#feedback-preview-text');
  if (host) host.textContent = state.feedbackPreview;
}
async function submitFeedbackForm() {
  if (state.feedbackBusy) return;
  if (!feedbackKindValid()) { state.feedbackError = '请选择反馈类型'; renderFeedbackSheet(); return; }
  if (!feedbackTextValid()) { state.feedbackError = '描述至少 6 个字'; renderFeedbackSheet(); return; }
  if (new TextEncoder().encode(feedbackPayloadJson()).length > FEEDBACK_MAX_BYTES) {
    state.feedbackError = '反馈内容超过 64 KB，请精简描述'; renderFeedbackSheet(); return;
  }
  state.feedbackBusy = true;
  state.feedbackError = '';
  state.feedbackReceiptId = '';
  state.feedbackExportPath = '';
  renderFeedbackSheet();
  try {
    const result = await exec(feedbackCommand('submit'));
    const reply = parseFeedbackReply(result?.stdout);
    if (Number(result?.errno) !== 0 || !reply || reply.ok !== true || !FEEDBACK_RECEIPT.test(String(reply.id ?? ''))) {
      throw new Error(reply?.message || textOf(result).split(/\r?\n/).filter(Boolean).join(' ').slice(0, 300) || '网络不可用或超时');
    }
    state.feedbackReceiptId = String(reply.id);
    saveNewFeedbackTicket(String(reply.id), String(reply.reply_token || ''), state.feedbackKind, state.feedbackText);
    state.feedbackText = '';
    state.feedbackContact = '';
    state.feedbackPreview = '';
    state.feedbackPreviewOpen = false;
    toast(`反馈已提交：${state.feedbackReceiptId}`);
  } catch (error) {
    state.feedbackError = String(error?.message || error) || '网络不可用或超时';
    toast('提交失败，内容已保留');
  } finally {
    state.feedbackBusy = false;
    renderFeedbackSheet();
  }
}
async function loadFeedbackPreview() {
  if (state.feedbackPreviewBusy) return;
  state.feedbackPreviewBusy = true;
  const host = $('#feedback-preview-text');
  if (host) host.textContent = '正在生成本机脱敏预览…';
  try {
    const result = await exec(feedbackCommand('preview'));
    const text = String(result?.stdout ?? '').trim();
    if (Number(result?.errno) !== 0 || !text) {
      const reply = parseFeedbackReply(result?.stdout);
      throw new Error(reply?.message || textOf(result) || '预览生成失败');
    }
    state.feedbackPreview = text.slice(0, FEEDBACK_MAX_BYTES);
  } catch (error) {
    state.feedbackPreview = `无法生成预览：${String(error?.message || error) || '未知错误'}`;
  } finally {
    state.feedbackPreviewBusy = false;
    if (host) host.textContent = state.feedbackPreview;
  }
}
async function exportFeedbackBundle() {
  if (state.feedbackExportBusy) return;
  if (!feedbackKindValid() || !feedbackTextValid()) {
    state.feedbackError = '请先填写问题类型和至少 6 个字的问题描述';
    renderFeedbackSheet();
    return;
  }
  state.feedbackExportBusy = true;
  state.feedbackError = '';
  renderFeedbackSheet();
  try {
    const result = await exec(feedbackCommand('export'));
    const reply = parseFeedbackReply(result?.stdout);
    if (Number(result?.errno) !== 0 || !reply || reply.ok !== true || !reply.path) {
      throw new Error(reply?.message || textOf(result) || '诊断包导出失败');
    }
    state.feedbackExportPath = String(reply.path);
    let shared = false;
    try { shared = window.ksu?.shareFile?.(state.feedbackExportPath) === true; } catch { shared = false; }
    toast(shared ? '诊断包已导出并打开分享面板' : `诊断包已导出：${state.feedbackExportPath}`);
  } catch (error) {
    state.feedbackError = String(error?.message || error) || '诊断包导出失败';
    toast(state.feedbackError);
  } finally {
    state.feedbackExportBusy = false;
    renderFeedbackSheet();
  }
}
async function copyFeedbackReceipt() {
  if (!state.feedbackReceiptId) { toast('没有可复制的编号'); return; }
  try { await copyText(state.feedbackReceiptId); toast('反馈编号已复制'); }
  catch (error) { toast(error.message || '复制失败'); }
}
function selfCheckVerdictMeta(verdict) {
  switch (verdict) {
    case 'ok': return { label: '链路正常', tone: 'green' };
    case 'bootstrap_blocked': return { label: '引导 DNS 不可达', tone: 'bad' };
    case 'degraded_with_fallback': return { label: '主上游异常，备用可用', tone: 'warn' };
    case 'upstream_failed': return { label: '上游全部不可达', tone: 'bad' };
    case 'local_listener_failed': return { label: '本地监听无响应', tone: 'bad' };
    default: return { label: '状态未知', tone: 'warn' };
  }
}
function selfCheckResultMarkup() {
  if (!state.selfCheckBusy && !state.selfCheckResult && !state.selfCheckError) return '';
  if (state.selfCheckBusy) return '<div class="self-check-card"><p class="field-help" role="status">正在探测本地监听、引导 DNS 与加密上游…</p></div>';
  if (state.selfCheckError) return `<div class="self-check-card"><p class="notice warn" role="alert">${esc(state.selfCheckError)}</p></div>`;
  const r = state.selfCheckResult;
  const meta = selfCheckVerdictMeta(r.verdict);
  const failedOf = map => Object.entries(map && typeof map === 'object' ? map : {})
    .filter(([, v]) => String(v || '').toLowerCase() !== 'ok')
    .slice(0, 3)
    .map(([srv, err]) => `${srv} (${err})`)
    .join(' · ');
  const hops = [
    ['本地监听', r.local_dns?.ok ? `正常 · ${fmt(r.local_dns.latency_ms || 0)} ms` : (r.local_dns?.error || '无响应'), Boolean(r.local_dns?.ok)],
    ['引导 DNS', r.bootstrap_total ? `${r.bootstrap_ok || 0}/${r.bootstrap_total} 可用` : '未配置', !r.bootstrap_total || (r.bootstrap_ok || 0) > 0, failedOf(r.bootstrap)],
    ['主上游', r.upstream_total ? `${r.upstream_ok || 0}/${r.upstream_total} 可用` : '未配置', !r.upstream_total || (r.upstream_ok || 0) > 0, failedOf(r.upstream)],
    ['备用上游', r.fallback_total ? `${r.fallback_ok || 0}/${r.fallback_total} 可用` : '未配置', !r.fallback_total || (r.fallback_ok || 0) > 0, failedOf(r.fallback)],
  ];
  return `<div class="self-check-card"><div class="self-check-head"><strong>最近链路自检</strong>${tag(meta.label, meta.tone)}</div><div class="self-check-rows">${hops.map(([name, val, good, detail]) => `<div class="self-check-row"><span>${name}</span><strong class="${good ? 'status-good' : 'status-bad'}">${esc(val)}</strong></div>${detail ? `<p class="field-help self-check-err">${esc(detail)}</p>` : ''}`).join('')}</div></div>`;
}
async function runSelfCheck() {
  if (state.selfCheckBusy) return;
  state.selfCheckBusy = true;
  state.selfCheckError = '';
  renderDiagnostics();
  try {
    const result = await exec(`${JOB} self-check`);
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '链路自检失败');
    const parsed = JSON.parse(String(result.stdout || '').trim() || '{}');
    if (!parsed || typeof parsed !== 'object' || typeof parsed.verdict !== 'string') throw new Error('自检返回格式无效');
    state.selfCheckResult = parsed;
    toast(selfCheckVerdictMeta(parsed.verdict).label);
  } catch (e) {
    state.selfCheckError = e?.message || '链路自检失败';
    toast(state.selfCheckError);
  } finally {
    state.selfCheckBusy = false;
    renderDiagnostics();
  }
}
function diagnosticsMarkup() {
  const unread = unreadFeedbackCount();
  const feedbackSub = unread > 0 ? `收到 ${unread} 条开发者新回复，点击查看` : '反馈漏拦、误杀或断网问题，自动附带脱敏日志';
  const feedbackEnd = unread > 0 ? `<span class="tag red">${unread} 未读</span>` : '';
  return `<section>
    <h2 class="section-title group-title">诊断与反馈</h2>
    <div class="action-list m3-group">
      ${actionRow('shield', '链路自检', state.selfCheckBusy ? '正在探测本地监听与上游…' : '秒级实测本地监听、引导与上游连通性', 'data-action="self-check"')}
      ${actionRow('activity', '运行诊断', '检查 DNS 服务和当前接管', 'data-action="diagnose"')}
      ${actionRow('send', '问题反馈', feedbackSub, 'data-action="feedback-open" aria-haspopup="dialog"', false, feedbackEnd)}
    </div>${selfCheckResultMarkup()}</section>`;
}
function renderDiagnostics() {
  const host = $('#diag-section');
  if (host) host.innerHTML = diagnosticsMarkup();
  syncNavFeedbackBadge();
}
function backupMarkup() {
  if (!state.backupOpen) return '';
  return `<section class="panel settings-subpage"><div class="panel-head"><div><h2 class="section-title">备份与恢复</h2><p class="section-sub">导出、恢复或恢复默认设置</p></div><button type="button" class="btn" data-action="backup-close">收起</button></div>
        <div class="action-list m3-group">
          ${actionRow('download', '导出完整备份', '保存至 Download/AdBlock Pro', 'data-action="backup-export"')}
          <details id="backup-disclosure" class="m3-row group-disclosure"${state.backupDisclosureOpen ? ' open' : ''}>
            <summary class="action-row">${icon('server')}<span class="action-text"><strong>恢复所选备份</strong><small>输入备份文件名</small></span>${icon('chevron')}</summary>
            <div class="disclosure-body backup-restore">
              <label for="backup-filename" class="field-label">备份文件名</label>
              <div class="btn-row"><input class="field" id="backup-filename" type="text" autocomplete="off" placeholder="AdBlock-Pro-config-20261129-123456.tar.gz"><button class="btn" data-action="backup-restore">恢复所选备份</button></div>
              <p class="field-help">文件需为 Download/AdBlock Pro 中的 AdBlock-Pro-config-YYYYMMDD-HHMMSS[-PID].tar.gz。PID 为可选的 1–10 位数字。</p>
            </div>
          </details>
        </div>
        <div class="backup-danger-zone">
          <div class="backup-danger-title">危险操作区</div>
          <div class="action-list m3-group">
            ${actionRow('refresh', '恢复默认设置', '清空配置与名单，恢复前请先导出', 'data-action="restore-defaults"', true)}
          </div>
        </div>
        <p class="field-help settings-help">备份含 AdBlockPro DNS 账号和 AI 密钥。只恢复你信任来源的备份文件。恢复默认设置会清空名单、订阅、密钥、账号、日志与历史，并恢复默认 DNS 接管设置。恢复默认设置不会自动备份，请先导出。</p>
      </section>`;
}

// ------------------------------------------------------ trusted Wi-Fi ----
// The trusted SSID list lives in settings.conf and is read/written only
// through bindhosts.sh, so the page needs no location permission and never
// touches the network itself.
const TRUSTED_WIFI_MAX = 32;
const TRUSTED_WIFI_MAX_LENGTH = 64;
let trustedWifiRequestId = 0;

function trustedWifiSummary() {
  const count = state.trustedWifiList.length;
  return count ? `已添加 ${count} 个 Wi-Fi · 命中时自动暂停接管` : '未配置';
}
function parseTrustedWifiList(stdout) {
  const seen = new Set();
  const list = [];
  for (const raw of String(stdout ?? '').split(/[,\r\n]+/)) {
    const trimmed = raw.trim();
    const entry = trimmed.length >= 2 && /^["']/.test(trimmed) && /["']$/.test(trimmed) ? trimmed.slice(1, -1) : trimmed;
    if (!entry || entry.length > TRUSTED_WIFI_MAX_LENGTH || /[\u0000-\u001f]/.test(entry) || seen.has(entry)) continue;
    seen.add(entry);
    list.push(entry);
    if (list.length >= TRUSTED_WIFI_MAX) break;
  }
  return list;
}
function trustedWifiMarkup() {
  if (!state.trustedWifiOpen) return '';
  const current = state.trustedWifiCurrent;
  const loading = state.trustedWifiLoading;
  const currentAdded = Boolean(current) && state.trustedWifiList.includes(current);
  const addDisabled = state.trustedWifiBusy || loading || !state.trustedWifiLoaded || !current || currentAdded;
  const listDisabled = state.trustedWifiBusy || !state.trustedWifiLoaded;
  const rows = state.trustedWifiList.map(name => `<div class="trusted-wifi-item"><span class="trusted-wifi-name">${esc(name)}${name === current ? ' <span class="tag">当前</span>' : ''}</span><button type="button" class="btn" data-action="trusted-wifi-remove" data-ssid="${esc(name)}"${listDisabled ? ' disabled' : ''}>移除</button></div>`).join('');
  const listBody = rows
    ? `<div class="trusted-wifi-list">${rows}</div>`
    : `<p class="trusted-wifi-empty">${state.trustedWifiError ? esc(state.trustedWifiError) : state.trustedWifiLoaded ? '尚未添加信任 Wi-Fi。' : '正在读取信任 Wi-Fi…'}</p>`;
  return `<section id="trusted-wifi-editor" class="panel settings-subpage">
    <div class="panel-head"><div><h2 class="section-title">信任 Wi-Fi</h2><p class="section-sub">连接信任的 Wi-Fi 时自动暂停 DNS 接管，断开后恢复。</p></div><button type="button" class="btn" data-action="trusted-wifi-close">收起</button></div>
    <div class="rows m3-group">${row('wifi', '当前 Wi-Fi', loading ? '正在读取…' : current || '未连接 Wi-Fi', `<button type="button" class="btn" data-action="trusted-wifi-add-current"${addDisabled ? ' disabled' : ''}>添加当前 Wi-Fi</button>`)}</div>
    <div class="trusted-wifi-add"><input class="field" id="trusted-wifi-input" type="text" maxlength="${TRUSTED_WIFI_MAX_LENGTH}" value="${esc(state.trustedWifiInput)}" placeholder="手动输入 Wi-Fi 名称" aria-label="手动输入 Wi-Fi 名称" autocomplete="off" autocapitalize="none" spellcheck="false"><button type="button" class="btn btn-primary" data-action="trusted-wifi-add"${listDisabled ? ' disabled' : ''}>添加</button></div>
    ${state.trustedWifiError && rows ? `<p class="notice warn">${esc(state.trustedWifiError)}</p>` : ''}
    ${listBody}
    <p class="field-help">仅保存 Wi-Fi 名称，不申请定位权限；SSID 由 Root 只读查询，配置写入本机 settings.conf。</p>
  </section>`;
}
function renderTrustedWifi() {
  pageFragments.delete('manage');
  const node = $('#trusted-wifi-panel');
  if (node) node.innerHTML = trustedWifiMarkup();
  const summary = $('[data-action="trusted-wifi-open"] small');
  if (summary && summary.textContent !== trustedWifiSummary()) summary.textContent = trustedWifiSummary();
}
async function loadTrustedWifi(withCurrent = false) {
  if (state.trustedWifiBusy) return;
  const requestId = ++trustedWifiRequestId;
  state.trustedWifiLoading = true;
  state.trustedWifiError = '';
  renderTrustedWifi();
  try {
    const result = await exec(`${COMMAND} --get-trusted-wifi`);
    if (requestId !== trustedWifiRequestId) return;
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '无法读取信任 Wi-Fi 列表');
    state.trustedWifiList = parseTrustedWifiList(result.stdout);
    state.trustedWifiLoaded = true;
  } catch (error) {
    if (requestId !== trustedWifiRequestId) return;
    state.trustedWifiLoaded = false;
    state.trustedWifiError = `${error.message || '读取失败'}；未修改信任 Wi-Fi。`;
  }
  if (requestId !== trustedWifiRequestId) return;
  if (withCurrent) {
    try {
      const result = await exec(`${COMMAND} --current-wifi-ssid`);
      if (requestId !== trustedWifiRequestId) return;
      state.trustedWifiCurrent = Number(result.errno) === 0 ? String(result.stdout || '').trim().slice(0, TRUSTED_WIFI_MAX_LENGTH) : '';
    } catch { if (requestId === trustedWifiRequestId) state.trustedWifiCurrent = ''; }
  }
  if (requestId !== trustedWifiRequestId) return;
  state.trustedWifiLoading = false;
  renderTrustedWifi();
}
function closeTrustedWifiPanel() {
  state.trustedWifiOpen = false;
  trustedWifiRequestId += 1;
  state.trustedWifiLoading = false;
  pageFragments.delete('manage');
  render(true);
}
async function saveTrustedWifi(next, message) {
  if (state.trustedWifiBusy) return;
  if (!state.trustedWifiLoaded) { toast('请先等待信任 Wi-Fi 列表读取完成'); return; }
  const list = parseTrustedWifiList(next.join(','));
  state.trustedWifiBusy = true;
  state.trustedWifiError = '';
  renderTrustedWifi();
  try {
    const result = await exec(`${COMMAND} --set-trusted-wifi ${shellArg(list.join(','))}`);
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '保存信任 Wi-Fi 失败');
    state.trustedWifiList = list;
    state.trustedWifiInput = '';
    toast(message);
  } catch (error) {
    state.trustedWifiError = `${error.message || '保存失败'}；列表保持原状。`;
    toast(state.trustedWifiError);
  } finally {
    state.trustedWifiBusy = false;
    renderTrustedWifi();
  }
}
async function addTrustedWifi(value) {
  if (state.trustedWifiBusy) return;
  if (!state.trustedWifiLoaded) { toast('正在读取信任 Wi-Fi，请稍后重试'); return; }
  const name = String(value ?? '').replace(/[\r\n\t]+/g, ' ').trim();
  if (!name) { toast('请输入 Wi-Fi 名称'); return; }
  if (name.length > TRUSTED_WIFI_MAX_LENGTH || /[,\u0000-\u001f]/.test(name)) { toast(`Wi-Fi 名称需为 1–${TRUSTED_WIFI_MAX_LENGTH} 个字符，且不能包含逗号`); return; }
  if (state.trustedWifiList.includes(name)) { toast('该 Wi-Fi 已在信任列表中'); return; }
  if (state.trustedWifiList.length >= TRUSTED_WIFI_MAX) { toast(`最多只能添加 ${TRUSTED_WIFI_MAX} 个 Wi-Fi`); return; }
  await saveTrustedWifi([...state.trustedWifiList, name], `已添加「${name}」，连接时将自动暂停接管`);
}
async function addTrustedWifiFromInput() {
  const node = $('#trusted-wifi-input');
  await addTrustedWifi(node && typeof node.value === 'string' ? node.value : state.trustedWifiInput);
}
async function addCurrentTrustedWifi() {
  if (!state.trustedWifiCurrent) { toast('当前未连接 Wi-Fi'); return; }
  await addTrustedWifi(state.trustedWifiCurrent);
}
async function removeTrustedWifi(name) {
  if (state.trustedWifiBusy || !state.trustedWifiLoaded) return;
  const target = String(name ?? '').trim();
  if (!state.trustedWifiList.includes(target)) return;
  await saveTrustedWifi(state.trustedWifiList.filter(item => item !== target), `已移除「${target}」`);
}

function vpnCompatWarnMarkup(s) {
  return s && s.vpn_compat === 'off'
    ? `<div class="notice warn settings-warning">${icon('info')}<span>已关闭 VPN/TUN 自动兼容，开启代理时可能影响联网。</span></div>`
    : '';
}
function managePage() {
  const s = state.status;
  return `${heading('设置')}
    <div class="stack settings-stack">
      <section><h2 class="section-title group-title">运行与接管</h2>
        <div class="rows m3-group">
          ${row('globe', 'DNS 接管', '让模块处理系统 DNS 请求', toggle('takeover', s?.dns_takeover === 'on', 'DNS 接管'))}
          ${row('shield', 'VPN/TUN 自动兼容', '检测到 VPN、NetProxy TUN 或非 Direct 模式时暂停接管', toggle('vpn-compat', s?.vpn_compat === 'on', 'VPN/TUN 自动兼容'))}
          ${actionRow('wifi', '信任 Wi-Fi', trustedWifiSummary(), `data-action="trusted-wifi-open" aria-expanded="${state.trustedWifiOpen}" aria-controls="trusted-wifi-panel"`)}
          ${row('power', '开机启动 DNS 核心', '', toggle('autostart', s?.autostart !== 'off', '开机启动 DNS 核心'))}
          ${row('refresh', '每日更新规则', '下载已启用的规则，失败时重试', toggle('auto-update', s?.auto_update !== 'off', '每日更新规则'))}
          ${statusNotificationAvailable() ? row('bell', '通知栏状态卡片', '可选，事件驱动零后台耗电', toggle('status-notification', statusNotificationEnabled(), '通知栏状态卡片')) : ''}
        </div>
        <div id="trusted-wifi-panel">${trustedWifiMarkup()}</div>
        <div id="vpn-compat-warn-host">${vpnCompatWarnMarkup(s)}</div>
        <details class="more-help"><summary>VPN/TUN 自动兼容说明</summary><p>VPN/TUN 自动兼容默认开启。检测到 TUN/WireGuard 接口、NetProxy TUN 或非 Direct 模式的 NetProxy eBPF 会旁路本模块的整机 DNS 接管，核心继续运行；仅已验证的 NetProxy eBPF（Direct）且无活动 TUN/WireGuard 接口时保持共存。代理停止稳定约 15 秒后恢复。分应用 VPN 也会旁路；启用 IPv6 DNS 接管/阻断时，对应规则会临时移除再重建。即使代理仍在运行，关闭自动兼容也会立即按 DNS 接管开关恢复重定向。私人 DNS 和应用内 DoH/DoT 仍可能绕过模块。</p></details>
      </section>
      <section>
        <h2 class="section-title group-title">DNS 与分流</h2>
        <div class="action-list m3-group">
          ${actionRow('rules', '选择应用', appFilterScopeSummary(), `data-action="app-filter-open" aria-expanded="${state.appFilterOpen}" aria-controls="app-filter-panel"`)}
          ${actionRow('globe', 'DNS 上游设置', '设置上游、备用和引导 DNS', `data-action="dns-settings" aria-expanded="${state.dnsOpen}"`)}
          ${actionRow('refresh', '拦截与缓存策略', dnsPolicySummary(), `data-action="dns-policy-open" aria-expanded="${state.dnsPolicyOpen}" aria-controls="dns-policy-panel"`)}
        </div>
        <div id="app-filter-panel">${appFilterMarkup()}</div>
        <div id="dns-settings-panel">${dnsSettingsMarkup()}</div>
        <div id="dns-policy-panel">${state.dnsPolicyOpen ? dnsPolicyMarkup() : ''}</div>
      </section>
      <section class="settings-appearance">
        <h2 class="section-title group-title">外观与个性化</h2>
        <div class="action-list m3-group">
          ${appearanceRow('themeMode', 'sun', '外观模式', '浅色、深色或跟随系统')}
          ${appearanceRow('accent', 'palette', '主题色', '自定义界面强调色')}
          ${appearanceRow('fontScale', 'type', '字号大小', '调整界面文字显示尺寸')}
        </div>
        <div data-appearance-overlay>${appearanceMenuMarkup()}</div>
      </section>
      <div id="diag-section">${diagnosticsMarkup()}</div>
      <section>
        <h2 class="section-title group-title">维护与工具</h2>
        <div class="action-list m3-group">
          ${actionRow('download', '备份与恢复', '导出、恢复与恢复默认设置', `data-action="backup-open" aria-expanded="${state.backupOpen}" aria-controls="backup-panel"`)}
          ${actionRow('settings', 'AI 域名分析', 'DeepSeek 或自定义兼容接口', `data-action="ai-settings" aria-expanded="${state.aiSettingsOpen}" aria-controls="ai-settings-panel"`)}
          ${actionRow('refresh', '重启 DNS 核心', '重新启动本机过滤服务', 'data-action="restart"')}
          ${actionRow('power', '紧急解除接管', '让系统 DNS 恢复原有路径', 'data-action="disable-takeover"', true)}
        </div>
        <div id="backup-panel">${backupMarkup()}</div>
        <div id="ai-settings-panel">${aiSettingsMarkup()}</div>
      </section>
      <section><h2 class="section-title group-title">关于</h2><div class="action-list m3-group">
        ${companionAboutRowMarkup()}
        ${actionRow('info', 'AdBlock Pro 项目', '作者 Ccmra404', 'data-action="open-project-link"')}
        ${actionRow('refresh', '检查模块更新', updateCheckSummary(), 'data-action="check-module-update"' + (state.updateCheckBusy ? ' disabled' : ''))}
      </div><div id="about-update-status">${aboutUpdateMarkup()}</div>
      <div class="panel about-star">
        <div class="about-star-head">
          <span class="about-star-icon" aria-hidden="true">${icon('star')}</span>
          <div class="about-star-copy">
            <strong>喜欢这个项目？</strong>
            <p class="field-help">开源免费、持续维护，欢迎点亮 Star 或支持项目。</p>
          </div>
        </div>
        <div class="btn-row about-star-actions">
          <button type="button" class="btn btn-primary about-star-btn" data-action="open-project-link">${icon('star')} 去 GitHub 点个 Star</button>
          <button type="button" class="btn about-support-btn" data-action="open-support-link">${icon('heart')} 支持项目维护</button>
        </div>
      </div></section>
    </div>`;
}
const actionNames = { '--apply-personal': '应用个人名单', '--sync-shared': '同步共享规则', 'import-lists': '导入个人名单', 'import-personal': '导入规则', 'export-rules': '导出规则', '--update': '规则更新', '--pause': '暂停过滤核心', '--resume': '启动过滤核心', '--rollback': '恢复规则', '--rollback-history': '恢复历史规则', '--filtering': '过滤开关', '--takeover': 'DNS 接管', '--restart': '重启 DNS 核心', '--dns-policy': 'DNS 引擎策略', '--factory-reset': '恢复默认设置', '--diagnose': '环境诊断', '--observe': '域名观察', 'clear-app-cache': '清理应用缓存', diagnose: '环境诊断', 'set-mode': '切换过滤模式', 'set-source': '切换规则来源', 'add-source': '导入规则来源', 'remove-source': '删除规则来源', 'add-whitelist': '添加白名单', 'remove-whitelist': '删除白名单', 'add-blacklist': '添加黑名单', 'remove-blacklist': '删除黑名单', 'auto-update': '自动更新设置', autostart: '开机运行设置' };
actionNames['app-filter-set'] = '应用过滤设置';
actionNames['per-app-tproxy'] = '分应用 TPROXY 接管';
actionNames['notice'] = '维护公告设置';
actionNames['--backup-export'] = '导出完整备份';
actionNames['--backup-restore'] = '恢复完整备份';
actionNames['httpdns'] = 'HTTPDNS 快速降级';
actionNames['--set-httpdns'] = 'HTTPDNS 快速降级';
actionNames['sni-block'] = '零 MitM SNI/QUIC 防绕过';
actionNames['--set-sni-block'] = '零 MitM SNI/QUIC 防绕过';
actionNames['ipv6-dns'] = 'IPv6 DNS 双栈接管';
actionNames['--set-ipv6-dns'] = 'IPv6 DNS 双栈接管';
function logDate(id) {
  const timestamp = Number(id);
  return new Date(timestamp > 0 ? timestamp : NaN);
}
let parsedLogsCache = { source: null, entries: [] };
let renderedLogState = null;
const LOG_PREFIX = /^\[(成功|结果|进度|完成|提醒|!)\]\s*/;
const LOG_TRANSLATIONS = [
  [/^dns filtering on\b/i, '已开启广告过滤'],
  [/^dns filtering off\b/i, '已关闭广告过滤'],
  [/rules updated/i, '规则更新完成'],
  [/obs(?:ervation)? completed/i, '域名观察完成'],
  [/diagnostic (?:complete|completed)/i, '环境诊断完成'],
  [/core stopped/i, 'DNS 核心已停止'],
  [/core started/i, 'DNS 核心已启动'],
  [/settings saved/i, '设置已保存'],
];
function humanizeLogSummary(entry) {
  let text = String(entry.summary || '').trim().replace(LOG_PREFIX, '').trim();
  if (!text) return entry.status === 'failure' ? '操作未完成，请展开查看详情' : entry.status === 'running' ? '正在执行…' : '操作已完成';
  const memory = text.match(/(?:diag_|dns_)?mem_rss(?:_kb)?\s*=\s*(\d+)/i) || text.match(/dns_rss_kb\s*=\s*(\d+)/i);
  if (memory) return `环境诊断完成 · 核心内存 ${(Number(memory[1]) / 1024).toFixed(1)} MB`;
  if (/^diag_[a-z0-9_]+=/i.test(text) || /(?:^|\s)diag_mem_pid=/i.test(text)) return '环境诊断完成';
  for (const [pattern, message] of LOG_TRANSLATIONS) if (pattern.test(text)) return message;
  // Never dump unknown English/debug output in the list; the raw output stays in the detail panel.
  if (/^[\x20-\x7e]+$/.test(text) && /[a-z]{3,}/i.test(text)) return entry.status === 'failure' ? '操作未完成，请展开查看详情' : entry.status === 'running' ? '正在执行…' : '操作已完成';
  return text;
}
function parsedLogs() {
  if (parsedLogsCache.source === state.logs) return parsedLogsCache.entries;
  const entries = state.logs.map(line => {
    const [id, status, action, argument, summary] = String(line).split('\t');
    const validId = /^\d{1,20}$/.test(id || '');
    const date = validId ? logDate(id) : new Date(NaN);
    const validDate = !Number.isNaN(date.getTime());
    const fullTime = validDate ? date.toLocaleString() : '日期未知 时间未知';
    const displaySummary = humanizeLogSummary({ status, action, argument, summary });
    const pad2 = n => String(n).padStart(2, '0');
    const timeLabel = validDate ? `${pad2(date.getHours())}:${pad2(date.getMinutes())}` : '';
    const dayLabel = validDate ? `${pad2(date.getMonth() + 1)}/${pad2(date.getDate())}` : '日期未知';
    return {
      id, status, action, argument, summary, validId, displaySummary,
      iso: validDate ? date.toISOString() : '',
      timeLabel,
      dayLabel,
      searchText: `${actionNames[action] || action} ${argument} ${summary} ${displaySummary} ${fullTime}`.toLowerCase(),
    };
  });
  parsedLogsCache = { source: state.logs, entries };
  return entries;
}
function logRow(entry) {
  const statusLabel = entry.status === 'failure' ? '提醒' : entry.status === 'running' ? '进行中' : '';
  const badge = statusLabel ? `<span class="log-tag">${statusLabel}</span>` : '';
  const time = entry.iso
    ? `<time datetime="${entry.iso}">${esc(entry.timeLabel)}</time>`
    : '<span>时间未知</span>';
  return `<article class="log-event ${esc(entry.status)}">
    <span class="log-icon" aria-hidden="true">${entry.status === 'success' ? '✓' : entry.status === 'failure' ? '!' : 'i'}</span>
    <div class="log-event-copy">
      <div class="log-event-head"><h4>${esc(actionNames[entry.action] || '模块操作')}</h4>${badge}${time}</div>
      <div class="log-event-summary">${esc(entry.displaySummary || entry.summary || entry.argument || '操作已记录')}</div>
    </div>
    <details class="log-command-details" data-log-id="${esc(entry.id)}">
      <summary class="log-detail-button" title="查看命令输出"><span class="visually-hidden">查看命令输出</span>${icon('chevron')}</summary>
      <pre class="log-command-output">展开后读取</pre>
      <button type="button" class="btn" data-action="logs-copy-output" hidden>复制命令输出</button>
    </details>
  </article>`;
}
function matchingLogs() {
  const query = state.logSearch.trim().toLowerCase();
  return parsedLogs().filter(entry => {
    if (!entry.validId || (state.logFilter !== 'all' && entry.status !== state.logFilter)) return false;
    return !query || entry.searchText.includes(query);
  });
}
function logsDomDirty() {
  return !renderedLogState ||
    renderedLogState.logs !== state.logs ||
    renderedLogState.filter !== state.logFilter ||
    renderedLogState.search !== state.logSearch ||
    renderedLogState.page !== state.logPage ||
    renderedLogState.loaded !== state.logsLoaded ||
    renderedLogState.error !== state.logsError;
}
function markLogsRendered() {
  renderedLogState = {
    logs: state.logs,
    filter: state.logFilter,
    search: state.logSearch,
    page: state.logPage,
    loaded: state.logsLoaded,
    error: state.logsError,
  };
}
function logListMarkup() {
  if (!state.logsLoaded && !state.logs.length) {
    markLogsRendered();
    return `<div class="empty-state">${esc(state.logsError || '正在读取日志…')}</div>`;
  }
  const matches = matchingLogs();
  if (!matches.length) {
    markLogsRendered();
    return `<div class="empty-state">${esc(state.logsError || (state.logs.length ? '没有符合条件的日志' : '暂无操作记录'))}</div>`;
  }
  const pageCount = Math.ceil(matches.length / LOG_PAGE_SIZE);
  state.logPage = Math.min(state.logPage, pageCount - 1);
  const start = state.logPage * LOG_PAGE_SIZE;
  const visible = matches.slice(start, start + LOG_PAGE_SIZE);
  const days = new Map();
  for (const entry of visible) {
    if (!days.has(entry.dayLabel)) days.set(entry.dayLabel, []);
    days.get(entry.dayLabel).push(logRow(entry));
  }
  const groups = [...days].map(([day, rows]) => `<section class="log-day"><h3 class="log-day-title">${esc(day)}</h3><div class="log-day-rows m3-group">${rows.join('')}</div></section>`).join('');
  markLogsRendered();
  return `${groups}${paginationNav('logs-page', state.logPage, pageCount, `第 ${state.logPage + 1} / ${pageCount} 页 · ${start + 1}–${start + visible.length} 条，共 ${matches.length} 条`, '日志分页')}`;
}
function renderLogList() {
  const list = $('#log-list');
  if (list) list.innerHTML = logListMarkup();
}
function domainInList(domain, list) {
  const entries = Array.isArray(list) ? list : [];
  if (entries.length < 64) return entries.some(item => domain === item || domain.endsWith(`.${item}`));
  // loadList replaces these canonical arrays when server data changes.
  let index = domainListIndexes.get(entries);
  if (!index) { index = new Set(entries); domainListIndexes.set(entries, index); }
  for (let candidate = domain; ; ) {
    if (index.has(candidate)) return true;
    const dot = candidate.indexOf('.');
    if (dot < 0) return false;
    candidate = candidate.slice(dot + 1);
  }
}
const domainListIndexes = new WeakMap();
// Conservative, offline pre-labels for common ad/analytics SDK domains. They
// never change classification, selection or personal rules; matching is on
// whole domain suffixes so ordinary service domains are not swept in.
const SDK_SIGNATURES = [
  { name: '字节穿山甲/巨量', category: '广告', reason: '字节跳动穿山甲/巨量广告 SDK 常见域名', suffixes: ['pangolin-sdk-toutiao.com', 'pangolin-sdk-toutiao1.com', 'pangolin-sdk-toutiao-b.com', 'pglstatp-toutiao.com', 'pglstatp-toutiao-b.com', 'csjplatform.com', 'pangolin-dsp-toutiao.com'] },
  { name: '字节跳动统计接口', category: '统计', reason: '字节系应用统计/火山引擎监测常见域名', suffixes: ['zijieapi.com', 'ctobsnssdk.com', 'mssdk.volces.com'] },
  { name: '腾讯广点通', category: '广告', reason: '腾讯广点通广告投放/素材/监测常见域名', suffixes: ['gdt.qq.com', 'ugdtimg.com', 'gdtimg.com', 'sdk.e.qq.com'] },
  { name: '腾讯灯塔/统计', category: '统计', reason: '腾讯灯塔/Bugly/MDT 统计与监测常见域名', suffixes: ['beacon.qq.com', 'btrace.qq.com', 'h.trace.qq.com', 'oth.eve.mdt.qq.com', 'oth.str.mdt.qq.com', 'bugly.qq.com'] },
  { name: '友盟统计', category: '统计', reason: '友盟移动统计/分析 SDK 常见域名', suffixes: ['umeng.com', 'umengcloud.com'] },
  { name: '快手联盟', category: '广告', reason: '快手广告联盟投放/素材/点击监测常见域名', suffixes: ['ad.kuaishou.com', 'adserver.kuaishou.com', 'e.kuaishou.com', 'union.kuaishou.com', 'adx.kuaishou.com', 'adukwai.com', 'gdfp.gifshow.com'] },
  { name: '百度联盟/移动广告', category: '广告', reason: '百度广告联盟/移动广告 SDK 常见域名', suffixes: ['cpro.baidu.com', 'pos.baidu.com', 'cbjs.baidu.com', 'mobads.baidu.com', 'mobads-logs.baidu.com', 'eclick.baidu.com'] },
  { name: '百度统计', category: '统计', reason: '百度统计/分析常见域名', suffixes: ['hm.baidu.com'] },
  { name: '阿里广告/统计', category: '广告', reason: '阿里妈妈/TanX 广告投放及移动统计常见域名', suffixes: ['tanx.com', 'alimama.com', 'mmstat.com'] },
  { name: '京东广告/埋点', category: '广告', reason: '京东广告投放与移动埋点常见域名', suffixes: ['x.jd.com', 'janapi.jd.com', 'mars.jd.com', 'uranus.jd.com'] },
  { name: '小米广告 SDK', category: '广告', reason: '小米系统与生态广告 SDK 常见域名', suffixes: ['ad.xiaomi.com', 'ad.mi.com', 'adapi.xiaomi.com'] },
  { name: '华为鲸鸿动能', category: '广告', reason: '华为鲸鸿动能/PPS 广告 SDK 常见域名', suffixes: ['ads.hicloud.com', 'pps.hicloud.com', 'adx-drcn.op.dbankcloud.cn'] },
  { name: 'OPPO/一加/真我广告', category: '广告', reason: '欢太/OPPO/一加/真我广告 SDK 常见域名', suffixes: ['ads.oppomobile.com', 'adsfs.heytapimage.com', 'bdapi-ads.realmemobile.com'] },
  { name: 'vivo 广告 SDK', category: '广告', reason: 'vivo 商业化广告 SDK 常见域名', suffixes: ['adreq.vivo.com.cn', 'adlog.vivo.com.cn', 'stsdk.vivo.com.cn', 'vcardsdk.vivo.com.cn'] },
  { name: 'Mintegral 汇量广告', category: '广告', reason: 'Mintegral 聚合广告 SDK 常见域名', suffixes: ['rayjump.com', 'mbridge.com', 'mintegral.com'] },
  { name: 'TopOn 聚合广告', category: '广告', reason: 'TopOn 聚合广告 SDK 常见域名', suffixes: ['anythinktech.com'] },
  { name: 'Sigmob 聚合广告', category: '广告', reason: 'Sigmob 聚合广告 SDK 常见域名', suffixes: ['sigmob.cn'] },
  { name: '倍孜广告 SDK', category: '广告', reason: '倍孜移动广告 SDK 常见域名', suffixes: ['beizi.biz'] },
  { name: '泛橙广告 DSP', category: '广告', reason: '泛橙广告 DSP/SDK 常见域名', suffixes: ['fancydsp.com', 'fancyapi.com'] },
  { name: 'Menta 广告 SDK', category: '广告', reason: 'Menta 广告 SDK 常见域名', suffixes: ['mentamob.com'] },
  { name: '旺脉广告 SDK', category: '广告', reason: '旺脉广告 SDK 常见域名', suffixes: ['adwangmai.com'] },
  { name: '瑞狮广告联盟', category: '广告', reason: '瑞狮广告联盟常见域名', suffixes: ['vlion.cn', 'advlion.com'] },
  { name: 'Google 广告 SDK', category: '广告', reason: 'Google AdMob/AdSense 等广告 SDK 常见域名', suffixes: ['doubleclick.net', 'googlesyndication.com', 'googleadservices.com'] },
  { name: 'Firebase/Google 分析', category: '统计', reason: 'Firebase/Google Analytics 统计 SDK 常见域名', suffixes: ['app-measurement.com', 'google-analytics.com'] },
  { name: 'AppsFlyer', category: '追踪', reason: '移动归因/追踪 SDK 常见域名', suffixes: ['appsflyer.com'] },
  { name: 'Adjust', category: '追踪', reason: '移动归因/追踪 SDK 常见域名', suffixes: ['adjust.com'] }
];
function matchSdkSignature(domain) {
  const value = String(domain || '').trim().toLowerCase().replace(/\.$/, '');
  if (!validObservedDomain(value)) return null;
  for (const signature of SDK_SIGNATURES) {
    for (const suffix of signature.suffixes) {
      if (value === suffix || value.endsWith(`.${suffix}`)) return { ...signature, matched: suffix };
    }
  }
  return null;
}
function sdkBadgeMarkup(signature) {
  return signature ? `<span class="tag sdk-hint" title="${esc(signature.reason)}">疑似广告/统计 SDK（${esc(signature.name)}）</span>` : '';
}
function sdkReasonText(signature) {
  return `本地预标注：${signature.category} · ${signature.reason}（匹配 ${signature.matched}）`;
}
function classifyObservedDomain(item) {
  const domain = item.domain;
  if (domainInList(domain, state.lists.whitelist)) return { label: '白名单', tone: 'yellow', add: false };
  if (domainInList(domain, state.lists.blacklist)) return { label: '个人规则', tone: 'green', add: false };
  const reason = String(item.reason || '');
  const policyLabels = { FilteredSafeBrowsing: '安全浏览拦截', FilteredParental: '家长控制拦截', FilteredInvalid: '无效域名', FilteredSafeSearch: '安全搜索已改写', FilteredBlockedService: '服务策略拦截' };
  if (Object.prototype.hasOwnProperty.call(policyLabels, reason)) return { label: policyLabels[reason], tone: 'yellow', add: false };
  if (/^Filtered/i.test(reason) || (Number(item.filterId) > 0 && !/^NotFiltered/i.test(reason))) return { label: '已命中过滤规则', tone: 'green', add: false };
  const adHint = /(^|[.-])(ad|ads|advert|advertising|adserver|gdt|ssp|dsp|tracker|tracking|track|analytics|telemetry|beacon|promotion|promo|click|stat|metrics)([.-]|$)/i.test(domain);
  return adHint ? { label: '疑似广告/跟踪', tone: 'yellow', add: true } : { label: '未识别，需核对', tone: '', add: true };
}
function selectedObservationDomains() {
  const domains = state.observationDomains;
  let observed = observationDomainIndexes.get(domains);
  if (!observed) {
    observed = new Set(domains.map(item => item.domain));
    observationDomainIndexes.set(domains, observed);
  }
  return [...new Set(state.selectedObservationDomains || [])].filter(domain => validObservedDomain(domain) && observed.has(domain));
}
const observationDomainIndexes = new WeakMap();
function isBlockedObservationDomain(item) {
  const reason = String(item?.reason || '');
  return reason !== 'FilteredSafeSearch' && (/^Filtered/i.test(reason) || (Number(item?.filterId) > 0 && !/^NotFiltered/i.test(reason)));
}
function filteredObservationDomains() {
  const query = state.observationSearch.trim().toLowerCase();
  return state.observationDomains.filter(item => {
    const blocked = isBlockedObservationDomain(item);
    const matchFilter = state.observationFilter === 'blocked' ? blocked : state.observationFilter === 'allowed' ? !blocked : true;
    return (!query || item.domain.toLowerCase().includes(query)) && matchFilter;
  });
}
function reverseCandidateDomains() {
  const blocked = state.observationDomains.filter(item => validObservedDomain(item.domain) && isBlockedObservationDomain(item));
  const target = String(state.observation?.appPackage || state.selectedApp?.packageName || '');
  const index = typeof uidPackageIndex === 'undefined' ? null : uidPackageIndex;
  if (!target || !index) return blocked.map(item => item.domain);
  const targetUids = new Set();
  let targetKnown = false;
  for (const [uid, pkg] of index) {
    if (pkg === target) { targetUids.add(uid); targetKnown = true; }
  }
  if (!targetKnown) return blocked.map(item => item.domain);
  const anyUid = blocked.some(item => Array.isArray(item.uids) && item.uids.length);
  if (!anyUid) return blocked.map(item => item.domain);
  return blocked.filter(item => Array.isArray(item.uids) && item.uids.some(uid => targetUids.has(uid))).map(item => item.domain);
}
function observationExportText() {
  const selected = selectedObservationDomains();
  return selected.length ? `${selected.join('\n')}\n` : '';
}
function observationSelectionTools(selected = selectedObservationDomains()) {
  const selectedSet = new Set(selected);
  const start = state.observationPage * OBSERVATION_PAGE_SIZE;
  const filtered = filteredObservationDomains();
  const visible = filtered.slice(start, start + OBSERVATION_PAGE_SIZE).map(item => item.domain).filter(validObservedDomain);
  const allVisibleSelected = visible.length > 0 && visible.every(domain => selectedSet.has(domain));
  const disabled = selected.length ? '' : 'disabled';
  const aiDisabled = state.aiBusy || !selected.length || selected.length > 50;
  const aiLabel = state.aiBusy ? 'AI 分析中…' : selected.length > 50 ? 'AI 一次最多 50 个' : `AI 分析所选（${selected.length}）`;
  const reverseAiLabel = state.aiBusy ? 'AI 分析中…' : selected.length > 50 ? '误杀排查一次最多 50 个' : `AI 误杀排查（${selected.length}）`;
  const reverseCandidates = reverseCandidateDomains();
  const reverseSelect = reverseCandidates.length ? `<button class="btn" data-action="observe-select-reverse" ${state.aiBusy ? 'disabled' : ''}>选择误杀候选（${reverseCandidates.length}）</button>` : '';
  const primaryActions = `${reverseSelect}<button class="btn" data-action="ai-open" ${aiDisabled ? 'disabled' : ''}>${aiLabel}</button><button class="btn" data-action="ai-reverse-open" ${aiDisabled ? 'disabled' : ''}>${reverseAiLabel}</button>${state.aiResults.length ? '<button class="btn" data-action="ai-view-results">查看 AI 结果</button>' : ''}<button class="btn" data-action="observe-import-personal" ${disabled}>导入个人拦截规则</button><button class="btn" data-action="observe-allow-personal" ${disabled}>批量放行</button>`;
  const secondaryActions = `<button class="btn" data-action="observe-copy-domains" ${disabled}>复制域名</button><button class="btn" data-action="observe-export" ${disabled}>导出 TXT</button><button class="btn" data-action="observe-copy-ai" ${disabled}>复制给外部 AI</button>`;
  return `<div class="observe-selection-tools"><div class="observe-selection-head"><b>${fmt(selected.length)} 个已选</b><button class="btn" data-action="observe-select-all" ${filtered.length ? '' : 'disabled'}>${state.observationSearch || state.observationFilter !== 'all' ? '全选筛选结果' : '全选全部'}</button><button class="btn" data-action="observe-select-visible" ${visible.length ? '' : 'disabled'}>${allVisibleSelected ? '取消本页选择' : '全选本页'}</button><button class="btn" data-action="observe-clear-selection" ${disabled}>取消全选</button></div><div class="btn-row observe-export-actions">${primaryActions}</div><div class="btn-row observe-export-actions observe-export-secondary"${selected.length ? '' : ' hidden'}>${secondaryActions}</div><p class="field-help">筛选不会清除已选域名；复制、导出和导入只处理已选域名。提交共享候选请前往共享规则库。</p></div>`;
}
function observationAIPrompt() {
  return `请分析下面这些在短时 DNS 观察中出现的候选域名。观察期间可能混入后台应用请求，请将每项谨慎分为“疑似广告/跟踪”“疑似正常服务”“无法判断”，说明判断依据，不要声称仅凭域名可以确定。只返回输入中已有的域名，不要编造域名。最后只输出可导入的纯文本，不要代码围栏、解释文字或列表标记：\n[拦截名单]\n<仅放入有较强广告/跟踪证据的域名>\n\n[放行名单]\n<确认属于必要服务且用户希望放行的域名>\n\n候选域名：\n${selectedObservationDomains().join('\n')}`;
}
function communityIssueUrl(domains = selectedObservationDomains()) {
  if (!domains.length) throw new Error('请先在域名观察结果中选择候选域名');
  const title = `[规则候选] ${domains.length} 个域名`;
  const body = `## 候选域名\n\n每行一个完整域名。请只提交你愿意公开的域名。\n\n\`\`\`text\n${domains.join('\n')}\n\`\`\`\n\n## 观察说明\n\n来自短时 DNS 域名观察的候选，可能混入后台请求，尚待人工核验。\n\n## 隐私确认\n\n- [ ] 我检查过内容，只包含我愿意公开的域名与说明。\n- [ ] 我没有附上原始 DNS 查询日志、应用名称、设备标识、IP 地址、账号信息或其他个人数据。\n\n维护者会检查格式、重复项、误拦截风险及必要服务影响；未经审核的候选不会进入共享规则，也不会影响其他用户。`;
  return `https://github.com/Ccmra404/AdBlock-Pro/issues/new?template=shared-rule-candidate.md&title=${encodeURIComponent(title)}&body=${encodeURIComponent(body)}`;
}
async function copyText(text) {
  if (!text) throw new Error('没有可复制的内容');
  if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
    try { await navigator.clipboard.writeText(text); return; } catch { /* Fall through for older WebView hosts. */ }
  }
  const field = document.createElement('textarea');
  field.value = text; field.setAttribute('readonly', ''); field.style.position = 'fixed'; field.style.opacity = '0';
  document.body.appendChild(field); field.select();
  const copied = document.execCommand('copy'); field.remove();
  if (!copied) throw new Error('当前宿主无法复制，请长按选择文本后重试');
}
function renderObservationSelection() {
  const selected = selectedObservationDomains();
  const selectedSet = new Set(selected);
  $$('[data-observation-domain]').forEach(input => { input.checked = selectedSet.has(input.dataset.observationDomain); });
  const tools = $('#observation-selection-tools'); if (tools) tools.innerHTML = observationSelectionTools(selected);
  if (state.aiOpen) renderAI();
}
function observationRows() {
  if (!state.observationDomains.length) return `<div class="empty-state">本次没有记录到经过 AdBlockPro DNS 的 DNS 域名；旧域名再次查询会显示。</div>`;
  const filtered = filteredObservationDomains();
  if (!filtered.length) return '<div class="empty-state">没有符合条件的域名，请调整搜索或筛选条件。</div>';
  const candidateCount = filtered.length;
  const pageCount = Math.ceil(candidateCount / OBSERVATION_PAGE_SIZE);
  state.observationPage = Math.min(state.observationPage, pageCount - 1);
  const start = state.observationPage * OBSERVATION_PAGE_SIZE;
  const visible = filtered.slice(start, start + OBSERVATION_PAGE_SIZE);
  const selected = new Set(selectedObservationDomains());
  return `${visible.map(item => {
    const classification = classifyObservedDomain(item);
    const sdkHint = matchSdkSignature(item.domain);
    const action = `<div class="btn-row">${classification.add ? `<button class="btn" data-action="observe-add" data-domain="${esc(item.domain)}">拦截</button>` : ''}${!domainInList(item.domain, state.lists.whitelist) ? `<button class="btn" data-action="observe-allow" data-domain="${esc(item.domain)}">放行</button>` : ''}</div>`;
    return `<div class="observe-row"><label class="observe-select"><input type="checkbox" data-observation-domain="${esc(item.domain)}" aria-label="选择 ${esc(item.domain)}" ${selected.has(item.domain) ? 'checked' : ''}></label><div class="observe-copy"><div class="observe-domain-line"><strong>${esc(item.domain)}</strong>${observationAppBadge(item)}${observationSourceBadge(item)}${sdkBadgeMarkup(sdkHint)}</div><small>${fmt(item.count)} 次请求${item.filterId ? ` · 规则 ${esc(item.filterId)}` : ''}</small>${sdkHint ? `<small class="sdk-reason">${esc(sdkReasonText(sdkHint))}</small>` : ''}${item.ruleText ? `<small>命中规则：${esc(item.ruleText)}</small>` : ''}</div>${tag(classification.label, classification.tone)}${action}</div>`;
  }).join('')}<nav class="observe-pagination logs-pagination" aria-label="观察结果分页"><button class="btn" data-action="observe-page" data-page="${state.observationPage - 1}" ${state.observationPage === 0 ? 'disabled' : ''}>上一页</button><span>第 ${state.observationPage + 1} / ${pageCount} 页 · ${start + 1}–${start + visible.length} 条，共 ${candidateCount} 条</span><button class="btn" data-action="observe-page" data-page="${state.observationPage + 1}" ${state.observationPage >= pageCount - 1 ? 'disabled' : ''}>下一页</button></nav>`;
}
function observationPanel() {
  const observation = state.observation;
  const active = observation?.active && state.job?.action === '--observe';
  const remaining = active ? Math.max(0, Math.ceil((observation.startedAt + observation.duration * 1000 - Date.now()) / 1000)) : 0;
  const sniSupported = state.status?.sni_supported === '1';
  const sniInput = `<label class="observe-sni-label"><input type="checkbox" id="observe-sni" data-sni-observe ${state.sniObserveChecked && sniSupported ? 'checked' : ''} ${sniSupported && !active ? '' : 'disabled'}><span>同时嗅探 HTTPS 首包 SNI（实验）</span></label>${sniSupported ? '' : '<p class="field-help observe-sni-hint">当前内核不支持 NFQUEUE</p>'}`;
  const status = active ? `<div id="observe-progress" class="notice observe-progress" role="status">${icon('activity')}<div style="flex:1;min-width:0"><span>记录中 · 约 ${remaining} 秒后分析。${esc(observation.appLabel || '目标应用')}已重新打开，请复现广告，然后返回此页。</span><div class="progress-track"><span class="progress-bar"></span></div></div></div>` : '';
  const error = state.observationError ? `<div class="notice warn observe-error">${icon('info')}<span>${esc(state.observationError)}${observation?.id ? ` <button class="btn btn-plain" data-action="observe-retry">重试读取</button>` : ''}</span></div>` : '';
  const truncation = state.observationTruncated ? '<div class="notice warn" role="status">请求量较高或后续分页读取失败，本次最多读取 2,000 条 DNS 记录，结果可能不完整。</div>' : '';
  const debugNotice = DEBUG_BUILD && observation && !active ? `<p class="field-help">${state.debugSaveError ? esc(state.debugSaveError) : '调试版会在本机保留脱敏后的域名摘要 24 小时，供电脑通过 ADB 读取；不保存原始 DNS 日志。'}</p>` : '';
  const results = observation && !active && !state.observationError ? `<details id="observe-results" class="observe-results${state.aiOpen && (state.aiBusy || state.aiResults.length) ? ' hidden' : ''}" ${state.observationResultsOpen ? 'open' : ''}><summary class="observe-results-head"><b>观察结果</b><span class="tag">${fmt(state.observationDomains.length)} 个域名</span></summary><p class="field-help">${esc(observation.appLabel || '本次观察')} · 重复请求合并计数；以前出现过的域名再次查询也会显示。</p>${truncation}${debugNotice}<div class="btn-row"><label>搜索域名<input id="observation-search" class="field" type="search" placeholder="输入域名" value="${esc(state.observationSearch)}"></label><label>结果筛选<select id="observation-filter" class="field"><option value="all" ${state.observationFilter === 'all' ? 'selected' : ''}>全部域名</option><option value="blocked" ${state.observationFilter === 'blocked' ? 'selected' : ''}>已拦截</option><option value="allowed" ${state.observationFilter === 'allowed' ? 'selected' : ''}>未拦截</option></select></label></div><div id="observation-selection-tools">${observationSelectionTools()}</div><div id="observation-list" class="observe-list">${observationRows()}</div></details>` : '';
  const closeBtn = active ? '' : `<button type="button" class="btn" data-action="observe-close">收起</button>`;
  return `<section id="domain-observation" class="panel observation-card" tabindex="-1" aria-labelledby="domain-observation-title"><div class="panel-head observation-head"><span class="observation-icon">${icon('globe')}</span><div class="entry-copy"><h2 id="domain-observation-title" class="section-title">域名观察</h2><p class="section-sub">开始时会重开应用</p></div><div class="observation-head-actions"><button type="button" class="btn" data-action="apps-refresh" ${state.busy || state.appsLoading ? 'disabled' : ''}>${state.appsLoading ? '读取中…' : '刷新应用'}</button>${closeBtn}</div></div><div class="observe-controls"><label class="observe-app-label">本机应用<input id="observe-app" class="field" maxlength="255" placeholder="例如：酷安" autocomplete="off" value="${esc(state.appQuery)}"></label><label class="observe-duration-label">观察时长<select id="observe-duration" class="field">${['5','10','15','30'].map(n => `<option value="${n}" ${state.observeDuration === n ? 'selected' : ''}>${n} 秒</option>`).join('')}</select></label><button class="btn btn-primary" data-action="observe-start" ${active || state.appsLoading || !state.selectedApp ? 'disabled' : ''}>${active ? '观察中…' : '开始并打开应用'}</button></div><div class="observe-sni">${sniInput}</div><div id="observe-app-results" class="app-results">${applicationResults()}</div><details class="more-help"><summary>记录范围与隐私</summary><p>只记录经过 AdBlockPro DNS 的 DNS 请求，来自整台设备，可能混入后台应用请求；缓存、应用自带 DoH/HTTPDNS 或 VPN 可能不可见。结果不会自动上传；复制或导出只含所选域名，不含应用名、设备标识或原始 DNS 日志。AI 分析需另行确认。</p></details>${status}${error}${results}<div id="ai-panel">${aiPanelMarkup()}</div></section>`;
}
function aiSettingsMarkup() {
  if (!state.aiSettingsOpen) return '';
  const c = state.aiConfig;
  const saved = c?.configured ? `<div class="notice ai-config-status" role="status"><span><b>当前配置已保存</b><br>接口：${esc(c.endpoint)}<br>模型：${esc(c.model)}<br>API 密钥：${c.has_key === false ? '未设置' : '已保存（不回显）'}</span></div>` : '<div class="notice ai-config-status" role="status">尚未配置 AI 接口。</div>';
  const settings = state.aiSettingsOpen ? `<form id="ai-config-form" class="ai-form"><label>服务商预设<select class="field" id="ai-provider-preset"><option value="">选择后填入接口地址</option><option value="deepseek">DeepSeek</option><option value="siliconflow">硅基流动</option><option value="openrouter">OpenRouter</option><option value="openai">OpenAI</option><option value="ollama">Ollama（本机）</option></select></label><label>接口地址<input class="field" name="endpoint" type="url" required maxlength="2048" value="${esc(c?.endpoint || 'https://api.deepseek.com/chat/completions')}" placeholder="https://…/v1/chat/completions"></label><label>模型名称<input class="field" name="model" required maxlength="120" value="${esc(c?.model || 'deepseek-flash')}" placeholder="服务商提供的模型 ID"></label><label>API 密钥<input class="field" name="key" type="password" maxlength="4096" autocomplete="new-password" placeholder="${c?.configured ? '留空保留原密钥；换接口需重新填写' : '在本机填写，不要发到聊天或 GitHub'}"></label><p class="field-help">填写模型 ID；本机或局域网 IP 可用 HTTP，密钥可留空。公网接口需使用 HTTPS 和密钥。请求会发送所选域名到配置的服务。</p><div class="btn-row dns-primary-actions"><button class="btn btn-primary" ${state.aiBusy ? 'disabled' : ''}>保存配置</button><button class="btn" type="button" data-action="ai-deepseek" ${state.aiBusy ? 'disabled' : ''}>填入 DeepSeek 预设</button></div><div class="btn-row dns-secondary-actions"><button class="btn btn-danger" type="button" data-action="ai-clear" ${!c?.configured || state.aiBusy ? 'disabled' : ''}>删除密钥与配置</button></div></form>` : '';
  return `<section class="panel ai-settings"><div class="panel-head"><div><h2 class="section-title">AI 接口设置</h2><p class="section-sub">配置一次，在名单页分析或误杀排查选中的域名</p></div><button type="button" class="btn" data-action="ai-settings-close">收起</button></div>${saved}${settings}<p class="field-help">密钥不会回显；留空保存时保留原密钥。保存后返回「名单 → 域名观察」操作。不会自动发送域名或调用付费接口。</p></section>`;
}
function renderAISettings() {
  pageFragments.delete('manage');
  const panel = $('#ai-settings-panel'); if (panel) panel.innerHTML = aiSettingsMarkup();
  const trigger = $('[data-action="ai-settings"]');
  if (trigger) trigger.setAttribute('aria-expanded', String(state.aiSettingsOpen));
}
function revealAI(selector = '#ai-panel') {
  const panel = $(selector);
  panel?.scrollIntoView?.({ block: 'start', behavior: 'smooth' });
}
function aiResultSelectable(r) {
  return state.aiMode === 'false_positive' ? r.verdict !== 'keep_blocked' : r.verdict !== 'essential';
}
function aiPanelMarkup() {
  if (!state.aiOpen) return '';
  const reverse = state.aiMode === 'false_positive';
  const selected = selectedAIResults();
  const total = state.aiResults.length, pages = Math.max(1, Math.ceil(total / 10));
  state.aiPage = Math.max(0, Math.min(state.aiPage, pages - 1));
  const labels = reverse
    ? { false_positive: '疑似误杀', likely_normal: '可能正常', keep_blocked: '仍应拦截', unknown: '无法判断' }
    : { ad: '疑似广告/跟踪', essential: '疑似正常服务', unknown: '无法判断' };
  const tones = reverse
    ? { false_positive: 'yellow', likely_normal: 'yellow', keep_blocked: 'green', unknown: '' }
    : { ad: 'yellow', essential: '', unknown: '' };
  const resultHelp = reverse ? '仅凭域名无法确认误杀，默认不勾选。仍应拦截不提供加入白名单。' : '仅凭域名无法确定广告来源，默认不勾选。正常服务不提供批量拦截。';
  const selectAllLabel = reverse ? '全选可加入白名单项' : '全选可选项';
  const results = total ? `<p class="field-help">${resultHelp}</p><div class="observe-selection-head"><b>${selected.length} 个已选</b><button class="btn" data-action="ai-select-all" ${state.aiResults.some(r => aiResultSelectable(r) && validObservedDomain(r.domain)) ? '' : 'disabled'}>${selectAllLabel}</button><button class="btn" data-action="ai-clear-selection" ${selected.length ? '' : 'disabled'}>取消全选</button></div><div class="ai-results">${state.aiResults.slice(state.aiPage * 10, state.aiPage * 10 + 10).map(r => {
    const sdkHint = matchSdkSignature(r.domain);
    const savedNote = reverse
      ? (domainInList(r.domain, state.lists.whitelist) ? ' · 已在个人白名单' : '')
      : (domainInList(r.domain, state.lists.blacklist) ? ' · 已保存到个人名单' : '');
    return `<label class="observe-row"><input type="checkbox" data-ai-domain="${esc(r.domain)}" aria-label="选择 ${esc(r.domain)}" ${aiResultSelectable(r) ? '' : 'disabled'} ${selected.includes(r.domain) ? 'checked' : ''}><span class="observe-copy"><span class="observe-domain-line"><strong>${esc(r.domain)}</strong>${sdkBadgeMarkup(sdkHint)}</span><small>${esc(r.reason)}${savedNote}${sdkHint ? ` · ${esc(sdkReasonText(sdkHint))}` : ''}</small></span>${tag(labels[r.verdict], tones[r.verdict] || '')}</label>`;
  }).join('')}</div><nav class="observe-pagination logs-pagination" aria-label="AI 结果分页"><button class="btn" data-action="ai-page" data-page="${state.aiPage - 1}" ${state.aiPage === 0 ? 'disabled' : ''}>上一页</button><span>第 ${state.aiPage + 1} / ${pages} 页 · 共 ${total} 条</span><button class="btn" data-action="ai-page" data-page="${state.aiPage + 1}" ${state.aiPage >= pages - 1 ? 'disabled' : ''}>下一页</button></nav><div class="btn-row">${reverse ? `<button class="btn" data-action="ai-import" ${selected.length ? '' : 'disabled'}>加入个人白名单（${selected.length}）</button>` : `<button class="btn" data-action="ai-import" ${selected.length ? '' : 'disabled'}>加入个人拦截（${selected.length}）</button><button class="btn" data-action="ai-submit" ${selected.length ? '' : 'disabled'}>提交共享候选</button>`}</div>` : '';
  const heading = reverse ? 'AI 误杀排查结果' : 'AI 分析结果';
  const subtitle = state.aiBusy ? (reverse ? '正在进行误杀排查…' : '正在分析所选域名…') : `本轮 ${total} 个域名 · 结果仅供核对`;
  const status = state.aiBusy ? '后台任务运行中，可切换页面，返回后查看结果。' : (reverse ? '加入个人白名单后自动应用，无需更新订阅；结果仅供核对，不会自动修改规则。' : '加入个人名单后自动应用，无需更新订阅；仍有广告需继续观察实际来源。');
  return `<div class="ai-panel" aria-live="polite"><div class="panel-head"><div><h3>${heading}</h3><p class="section-sub">${subtitle}</p></div><div class="btn-row"><button class="btn" data-action="ai-back-observation" ${state.aiBusy ? 'disabled' : ''}>返回观察结果</button><button class="btn" data-action="ai-settings" ${state.aiBusy ? 'disabled' : ''}>接口设置</button></div></div><p class="field-help" role="status">${status}</p>${state.aiError ? `<div class="notice warn" role="alert">${esc(state.aiError)}</div>` : ''}${results}</div>`;
}
function renderAI() {
  pageFragments.delete('lists');
  const tools = $('#observation-selection-tools'); if (tools) tools.innerHTML = observationSelectionTools();
  const panel = $('#ai-panel'); if (panel) panel.innerHTML = aiPanelMarkup();
  $('#observe-results')?.classList?.toggle('hidden', Boolean(state.aiOpen && (state.aiBusy || state.aiResults.length)));
  setBusy(state.busy);
}
function aiPayload(value) { return btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(value)))); }
async function aiCall(action, ...args) {
  const r = await exec(`${JOB} ai-${action}${args.length ? ' ' + args.map(shellArg).join(' ') : ''}`);
  if (Number(r.errno)) throw new Error(textOf(r) || 'AI 操作失败，请检查接口设置');
  try { return JSON.parse(r.stdout); } catch { throw new Error('AI 组件返回格式无效，请升级模块'); }
}
let aiOpening = false;
async function openAI(settings = false, mode = 'analyze') {
  if (state.aiBusy) { revealAI(); return; }
  if (aiOpening) return;
  aiOpening = true;
  try {
    state.aiConfig = await aiCall('status');
    if (settings || !state.aiConfig.configured) {
      if (state.backupOpen) return;
      closeSettingsPanels(['backupOpen']);
      state.aiSettingsOpen = true; pageFragments.delete('manage');
      if (state.page !== 'manage') navigate('manage'); else render(true);
      renderAISettings(); revealAI('#ai-settings-panel');
      if (!settings) toast('请先保存 AI 接口配置，再返回名单页分析');
      return;
    }
    requestAIAnalysis(mode);
  } catch (e) {
    state.aiOpen = true; state.aiError = e.message; renderAI(); revealAI();
  } finally { aiOpening = false; }
}
function openAIReverse() { return openAI(false, 'false_positive'); }
function normalizeAIEndpoint(raw) {
  const u = new URL(String(raw).trim());
  if (!['https:', 'http:'].includes(u.protocol) || u.username || u.password || u.search || u.hash) throw new Error('请填写不含账号或参数的 HTTP 或 HTTPS 接口地址');
  if (u.protocol === 'http:' && u.hostname !== 'localhost' && !/^\d+\.\d+\.\d+\.\d+$/.test(u.hostname) && !/^\[[0-9a-f:]+\]$/i.test(u.hostname)) throw new Error('HTTP 仅可用于 localhost 或局域网 IP');
  u.pathname = u.pathname.replace(/\/+$/, '');
  if (!u.pathname.endsWith('/chat/completions')) u.pathname += '/chat/completions';
  return u.href;
}
async function saveAIConfig(form) {
  const data = new FormData(form), key = form.querySelector('[name="key"]');
  const c = { endpoint: normalizeAIEndpoint(data.get('endpoint')), model: String(data.get('model') || '').trim(), key: String(data.get('key') || '').trim() };
  try { state.aiConfig = await aiCall('config', aiPayload(c)); state.aiError = ''; toast('AI 配置已保存；返回名单页分析所选域名'); }
  finally { if (key) key.value = ''; c.key = ''; }
  renderAISettings();
}
function selectedAIResults() {
  const allowed = new Set(state.aiResults.filter(aiResultSelectable).map(r => r.domain));
  return [...new Set(state.aiSelected)].filter(d => allowed.has(d) && validObservedDomain(d));
}
function validateAIResult(j, mode = 'analyze') {
  if (!Array.isArray(j.domains) || !j.domains.length || j.domains.length > 50 || j.domains.some(d => typeof d !== 'string' || !validObservedDomain(d)) || new Set(j.domains).size !== j.domains.length) throw new Error('AI 候选格式无效，未修改名单');
  const verdicts = mode === 'false_positive' ? ['false_positive', 'likely_normal', 'keep_blocked', 'unknown'] : ['ad', 'essential', 'unknown'];
  if (!Array.isArray(j.results) || j.results.length !== j.domains.length || new Set(j.results.map(r => r.domain)).size !== j.domains.length || j.results.some(r => !j.domains.includes(r.domain) || !verdicts.includes(r.verdict) || typeof r.reason !== 'string' || [...r.reason].length > 240)) throw new Error('AI 结果与候选不匹配，未修改名单');
  return j.results;
}
let aiMonitoring = false;
async function monitorAI(id) {
  if (aiMonitoring) return;
  aiMonitoring = true; state.aiBusy = true;
  try {
    for (let attempt = 0; attempt < 55; attempt++) {
      const j = await aiCall('poll', id);
      if (typeof j?.mode === 'string' && j.mode) state.aiMode = j.mode === 'false_positive' ? 'false_positive' : 'analyze';
      if (j.status === 'success') { state.aiResults = validateAIResult(j, state.aiMode); state.aiSelected = []; state.aiPage = 0; state.aiError = ''; return; }
      if (j.status === 'failed') throw new Error(j.error || 'AI 分析失败，未修改名单');
      if (!['queued','running'].includes(j.status)) throw new Error('AI 任务状态无效');
      await sleep(2000);
    }
    throw new Error('AI 分析未完成，请稍后重新分析');
  } catch (e) { state.aiError = e.message; }
  finally { state.aiBusy = false; aiMonitoring = false; localStorage.removeItem(AI_PENDING_KEY); renderAI(); }
}
function requestAIAnalysis(mode = 'analyze') {
  if (state.aiBusy) return;
  const reverse = mode === 'false_positive';
  const domains = selectedObservationDomains(), c = state.aiConfig;
  if (domains.length > 50) { toast(reverse ? '误杀排查一次最多 50 个域名，请减少选择' : 'AI 一次最多分析 50 个域名，请减少选择'); return; }
  if (!c?.configured || !domains.length) { toast('请配置接口并选择域名'); return; }
  // Freeze the consent snapshot before confirming an external request.
  const target = reverse ? { domains, endpoint: c.endpoint, model: c.model, mode: 'false_positive' } : { domains, endpoint: c.endpoint, model: c.model };
  const title = reverse ? '发送域名给 AI 误杀排查？' : '发送域名给 AI？';
  const message = reverse
    ? `将 ${domains.length} 个所选域名发送到 ${c.endpoint}，模型 ${c.model}，按“可能被误杀/正常服务”方向复核。服务商会收到这些域名，可能产生 API 费用。不会发送应用名、IP、设备标识或完整日志，也不会自动修改名单。`
    : `将 ${domains.length} 个所选域名发送到 ${c.endpoint}，模型 ${c.model}。服务商会收到这些域名，可能产生 API 费用。不会发送完整日志，也不会自动修改名单。`;
  confirm(title, message, reverse ? '确认并排查' : '确认并分析', async () => {
    if (state.aiBusy) return;
    const id = nextJobId(); state.aiOpen = true; state.aiBusy = true; state.aiMode = reverse ? 'false_positive' : 'analyze'; state.aiError = ''; state.aiResults = []; state.aiSelected = []; state.aiPage = 0; renderAI(); revealAI();
    try { await aiCall('start', id, aiPayload(target)); localStorage.setItem(AI_PENDING_KEY, id); void monitorAI(id); }
    catch (e) { state.aiBusy = false; state.aiError = e.message; renderAI(); }
  });
}
async function importAIResults() {
  const domains = selectedAIResults(); if (!domains.length) return;
  const reverse = state.aiMode === 'false_positive';
  await ensurePersonalListsReady(true);
  const preview = preparePersonalImport(reverse ? { blacklist: [], whitelist: domains } : { blacklist: domains, whitelist: [] });
  const count = preview.lists[reverse ? 'whitelist' : 'blacklist'].length;
  if (!count) {
    const details = domains.map(domain => {
      for (const [kind, label] of [['blacklist', '拦截'], ['whitelist', '放行']]) {
        const match = (state.lists[kind] || []).find(item => domain === item || domain.endsWith('.' + item) || item.endsWith('.' + domain));
        if (match) return `${domain} 与${label}名单 ${match} 重叠`;
      }
      return `${domain} 无法导入`;
    });
    state.aiError = `未修改名单：${details.slice(0, 3).join('；')}${details.length > 3 ? `；另有 ${details.length - 3} 项` : ''}。`;
    renderAI();
    return;
  }
  state.aiError = '';
  if (reverse) {
    confirm('加入个人白名单？', `合并导入 ${count} 个域名到放行名单；保留已有名单并跳过冲突项。AI 可能误判，请核对后操作。保存后自动应用个人名单，无需更新订阅。`, '合并导入', async () => {
      try { await importPersonalLists(preview.lists, `已加入个人白名单，共 ${count} 个域名`); state.aiSelected = []; renderAI(); } catch (e) { toast(e.message); }
    });
    return;
  }
  confirm('加入个人拦截名单？', `合并导入 ${count} 个域名；保留已有名单并跳过放行项。AI 可能误判，请核对后操作。保存后自动应用个人名单，无需更新订阅。`, '合并导入', async () => {
    try { await importPersonalLists(preview.lists); state.aiSelected = []; renderAI(); } catch (e) { toast(e.message); }
  });
}

function logsPage() {
  const filters = [['all', '全部'], ['running', '进行中'], ['failure', '提醒'], ['success', '成功']];
  const tools = [['refresh', '刷新', 'refresh'], ['copy', '复制日志', 'copy'], ['export', '导出', 'download'], ['clear', '清空日志', 'trash']];
  return `${heading('运行日志')}
    <div class="stack">
      <div class="log-tools">
        <div class="search-field">${icon('search')}<input id="log-search" class="field" type="search" aria-label="搜索操作日志" placeholder="搜索操作日志" value="${esc(state.logSearch)}"></div>
        <div class="log-filters" role="group" aria-label="日志状态">${filters.map(([key, label]) => `<button class="log-filter ${state.logFilter === key ? 'selected' : ''}" data-filter="${key}" aria-pressed="${state.logFilter === key}">${label}</button>`).join('')}</div>
      </div>
      <section aria-labelledby="log-records-title">
        <div class="log-panel-head">
          <h2 id="log-records-title" class="section-title group-title">操作记录</h2>
          <div class="log-head-actions">${tools.map(([action, label, symbol]) => `<button type="button" class="btn log-icon-button${action === 'clear' ? ' btn-danger' : ''}" aria-label="${label}" title="${label}" data-action="logs-${action}">${icon(symbol)}</button>`).join('')}</div>
        </div>
        <p class="section-sub log-retention">仅保留最近 120 条操作，不含 DNS 请求详情。</p>
        <div id="log-list" class="log-list">${logListMarkup()}</div>
      </section>
    </div>`;
}
function render(preservePageCache = false) {
  // Full state changes invalidate detached pages; ordinary navigation retains them.
  if (!preservePageCache) pageFragments.clear();
  const page = { home: homePage, rules: rulesPage, lists: personalRulesPage, manage: managePage, logs: logsPage }[state.page]();
  layout(page);
  syncStatusView();
  if (state.busy) setBusy(true);
  if (state.page === 'rules' && state.progress) drawProgress();
}


function setText(selector, value, root = document) {
  const el = $(selector, root);
  if (el && el.textContent !== String(value)) el.textContent = String(value);
}
function updateChromeStatus() {
  if (!$('#app .app')) return;
  const sideLoading = !state.status && !state.error;
  const sideDot = !state.error && !watchdogFuseActive(state.status) && state.status?.state === 'active' ? 'on' : sideLoading ? 'loading' : 'warn';
  const sideState = sideStateText();
  const sideLabel = $('.side-footer strong');
  if (sideLabel) {
    const dot = $('.dot', sideLabel);
    if (dot) dot.className = 'dot ' + sideDot;
    if (sideLabel.lastChild?.nodeType === 3) sideLabel.lastChild.textContent = ' ' + sideState;
  }
  setText('.side-footer p', state.error ? '请通过支持 Root 接口的管理器或 WebUI 宿主打开本模块。' : '状态来自模块与 AdBlockPro DNS 后端实时查询。');
  syncDeviceTag();
}
function updateTag(el, value, good) {
  if (!el) return;
  if (el.textContent !== value) el.textContent = value;
  el.classList.toggle('accent', good);
  el.classList.toggle('yellow', !good);
}
function syncStatusView() {
  updateChromeStatus();
  const s = state.status;
  if (state.page === 'home') {
    const [title, subtitle, tone] = summaryText();
    const stats = s?.dns_stats_json || null;
    const kind = statusIcon(tone);
    const blockedCount = blockedTotal(stats);
    const showBlocked = tone === 'active' && blockedCount !== null;
    const titleEl = $('.hero-title');
    if (titleEl) {
      if (titleEl.textContent !== title) titleEl.textContent = title;
      titleEl.classList?.toggle('hero-title-sr', showBlocked);
    }
    const description = $('.hero-sub');
    if (description) {
      if (description.textContent !== subtitle) description.textContent = subtitle;
      description.hidden = !subtitle;
    }
    const hero = $('.hero');
    if (hero && hero.dataset.tone !== tone) hero.dataset.tone = tone;
    const symbol = $('.hero-symbol');
    if (symbol) {
      if (symbol.dataset.kind !== kind) { symbol.innerHTML = heroCrest(kind); symbol.dataset.kind = kind; }
    }
    const stormSlot = $('[data-retry-storm-slot]');
    if (stormSlot) {
      const stormHtml = retryStormBanner(s);
      if (stormSlot.innerHTML !== stormHtml) stormSlot.innerHTML = stormHtml;
    }
    const badge = $('[data-hero-badge]');
    const badgeLabel = heroBadgeLabel(tone);
    if (badge && badge.textContent !== badgeLabel) badge.textContent = badgeLabel;
    const stat = $('[data-hero-stat]');
    if (stat) {
      stat.hidden = !showBlocked;
      const hasTop = topBlockedDomains(stats).length > 0;
      stat.classList?.toggle('hero-stat-clickable', hasTop);
      if (hasTop) stat.setAttribute?.('data-action', 'top-blocked-open');
      else stat.removeAttribute?.('data-action');
      const value = showBlocked ? fmt(blockedCount) : '';
      const strong = $('strong', stat);
      if (strong && strong.textContent !== value) strong.textContent = value;
    }
    const chipsEl = $('[data-hero-chips]');
    if (chipsEl) {
      const chips = heroChipsMarkup(s);
      chipsEl.hidden = !chips;
      if (chipsEl.innerHTML !== chips) chipsEl.innerHTML = chips;
    }
    const filtering = $('[data-toggle="filtering"]');
    if (filtering && !state.busy && !filtering.disabled) filtering.checked = s?.filtering_enabled === 'true';
    const values = $$('.metrics .metric-value');
    const count = queryTotal(s?.dns_stats_json);
    const memory = memoryView(s);
    const valueTexts = [count === null ? '—' : fmt(count), memory.value + ' MB'];
    values.forEach((el, index) => { if (index < valueTexts.length && el.textContent.trim() !== valueTexts[index]) {
      if (index === 1) el.innerHTML = memory.value + ' <span class="metric-unit">MB</span>';
      else el.textContent = valueTexts[index];
    } });
    const metricFeet = $$('.metrics .metric-foot');
    const queryFoot = blockRateText(s?.dns_stats_json);
    if (metricFeet[0] && metricFeet[0].textContent !== queryFoot) metricFeet[0].textContent = queryFoot;
    if (metricFeet[1] && metricFeet[1].textContent !== memory.label) metricFeet[1].textContent = memory.label;
    const serviceRows = $$('#page-content [data-service-status] .rowitem');
    updateTag($('.tag', serviceRows[0]), coreRunning(s) ? '运行中' : s ? '已停止' : '未知', coreRunning(s));
    updateTag($('.tag', serviceRows[1]), takeoverText(s), s?.dns_redirect === '1');
    setText('[data-recent-update]', s ? when(s.last_update) : '读取中');
  } else if (state.page === 'manage') {
    if (state.dnsPolicyOpen) {
      const hasSniRow = Boolean($('[data-toggle="sni-block"]'));
      const wantSniRow = s?.sni_block_supported === '1';
      if (hasSniRow !== wantSniRow) renderDNSPolicy();
    }
    const policySummary = $('[data-action="dns-policy-open"] small');
    if (policySummary) policySummary.textContent = dnsPolicySummary();
    for (const [key, on] of [['takeover', s?.dns_takeover === 'on'], ['vpn-compat', s?.vpn_compat === 'on'], ['autostart', s?.autostart !== 'off'], ['auto-update', s?.auto_update !== 'off'], ['httpdns', s?.block_httpdns === 'on'], ['sni-block', s?.sni_block === 'on']]) {
      const input = $('[data-toggle="' + key + '"]');
      if (input && !state.busy && !input.disabled) input.checked = Boolean(s && on);
    }
    const ipv6Select = $('[data-ipv6-mode]');
    if (ipv6Select && !state.busy && !ipv6Select.disabled && document.activeElement !== ipv6Select) {
      ipv6Select.value = s?.ipv6_dns_mode || 'off';
    }
    const vpnWarnHost = $('#vpn-compat-warn-host');
    if (vpnWarnHost) {
      const nextWarn = vpnCompatWarnMarkup(s);
      if (vpnWarnHost.innerHTML !== nextWarn) vpnWarnHost.innerHTML = nextWarn;
    }
  } else if (state.page === 'rules') {
    setText('[data-rule-count]', loadedRuleCount(s));
    setText('[data-rules-subtitle]', subscriptionHeaderSubtitle(s));
    syncRulesSummaryMetrics();
    updateExternalSubscriptionsView();
    const select = $('#history-select');
    const history = (s?.history || []).join(',');
    if (select && select.dataset.history !== history && document.activeElement !== select) {
      const oldValue = select.value;
      select.innerHTML = '<option value="">选择历史版本</option>' + (s?.history || []).map(item => {
        const parts = item.split(':');
        const key = parts[0];
        return '<option value="' + esc(key) + '">' + esc(key.slice(0,4)+'-'+key.slice(4,6)+'-'+key.slice(6,8)+' '+key.slice(8,10)+':'+key.slice(10,12)) + ' · ' + fmt(parts[1]) + ' 条</option>';
      }).join('');
      if ([...select.options].some(option => option.value === oldValue)) select.value = oldValue;
      select.dataset.history = history;
    }
  }
}
function updateSourcesView() {
  if (state.page !== 'rules') return;
  updateExternalSubscriptionsView();
  const addHost = $('#subscription-add-host');
  if (addHost) {
    const mode = state.subscriptionAddMode || '';
    const catalogSig = mode === 'catalog' ? sigHash(JSON.stringify([state.catalog?.revision || 0, state.catalogLoading, state.catalogError, [...buildUnifiedSubscriptions().knownUrls]])) : '';
    if (mode !== 'custom' || addHost.dataset?.addMode !== mode || !addHost.innerHTML) {
      if (addHost.dataset?.addMode !== mode || (mode === 'catalog' && addHost.dataset?.catalogSig !== catalogSig)) {
        addHost.innerHTML = subscriptionAddMarkup();
        if (addHost.dataset) {
          addHost.dataset.addMode = mode;
          addHost.dataset.catalogSig = catalogSig;
        }
      }
    }
  }
  if (state.busy) setBusy(true);
}
function updateRulesMorePanel() {
  if (state.page !== 'rules') return;
  const host = $('#rules-more-host');
  if (!host) return;
  host.innerHTML = rulesMoreToolMarkup();
  if (state.rulesMoreTool === 'history') syncStatusView();
  if (state.busy) setBusy(true);
}
function updateExternalSubscriptionsView() {
  setText('[data-rules-subtitle]', subscriptionHeaderSubtitle());
  syncRulesSummaryMetrics();
  const panel = $('#external-subscriptions');
  if (!panel) return;
  const sig = externalSubscriptionsSignature();
  if (panel.dataset?.subSig === sig) return;
  const markup = externalSubscriptionsMarkup();
  if (panel.outerHTML === markup) return;
  panel.outerHTML = markup;
}
function syncListsView() {
  if (state.page !== 'lists') return;
  for (const kind of ['blacklist', 'whitelist']) {
    const total = state.lists[kind].length;
    setText('[data-list-total="' + kind + '"]', fmt(total) + ' 条');
    setText('[data-list-count="' + kind + '"]', fmt(total));
  }
  renderListResults(state.listTab === 'whitelist' ? 'whitelist' : 'blacklist');
  const blocked = state.lists.blacklist.length, allowed = state.lists.whitelist.length;
  const counts = $$('.personal-counts strong');
  if (counts[0]) counts[0].textContent = fmt(blocked);
  if (counts[1]) counts[1].textContent = fmt(allowed);
  if (state.rulesView === 'local' && state.observation && !state.observation.active && !state.observationError && $('#observation-list')) {
    $('#observation-list').innerHTML = observationRows();
    renderObservationSelection();
  } else if (state.rulesView === 'local' && state.aiOpen && state.aiResults.length && $('#ai-panel')) {
    renderAI();
  }
}

function parseStatus(text) {
  const fields = Object.fromEntries(text.split(/\r?\n/).map(line => { const i = line.indexOf('='); return i < 0 ? ['', ''] : [line.slice(0, i), line.slice(i + 1)]; }).filter(([key]) => key));
  const first = (fields.state || '').match(/^([^ ]+) blocked=(\d+) mode=(\S+)/);
  if (first) { fields.state = first[1]; fields.blocked = first[2]; fields.mode = first[3]; }
  fields.history = fields.history ? fields.history.split(',').filter(item => /^\d{14}-\d+:\d+$/.test(item)) : [];
  for (const key of ['dns_filter_json', 'dns_stats_json']) { try { fields[key] = JSON.parse(fields[key] || '{}'); } catch { fields[key] = null; } }
  return fields;
}

async function refreshStatus(silent = false, fresh = false) {
  if (statusPending && !fresh) return statusPending.promise;
  const requestId = ++statusRequestId;
  const promise = (async () => {
    try {
      const result = await exec(`${COMMAND} --status`);
      if (requestId !== statusRequestId) return;
      if (Number(result.errno) !== 0) throw new Error(textOf(result) || '读取状态失败');
      state.status = parseStatus(result.stdout || '');
      pruneDismissedStormKeys(state.status);
      state.error = '';
      syncStatusView();
      scheduleStatusRecovery();
      if (!silent) toast('设备状态已刷新');
    } catch (error) {
      if (requestId !== statusRequestId) return;
      state.error = String(error.message || error);
      syncStatusView();
      scheduleStatusRecovery();
      if (!silent) toast('读取状态失败：' + (error.message || error));
    }
  })();
  statusPending = { requestId, promise };
  try { return await promise; }
  finally { if (statusPending?.requestId === requestId) statusPending = null; }
}
async function runConfig(action, ...values) {
  const id = nextJobId();
  const args = [action, ...values.map(shellArg)];
  if (!action.startsWith('list-')) args.push(id);
  const result = await exec(`${JOB} config ${args.join(' ')}`);
  if (Number(result.errno) !== 0) throw new Error(textOf(result) || '设置失败');
  return result;
}
function shellArg(value) { return `'${String(value).replace(/'/g, "'\\''")}'`; }

let sourceRequestId = 0;
function invalidateSources() {
  sourceCache.clear(); sourceCacheTime.clear();
  ++sourceRequestId;
  sourcePending = null;
}
async function loadSources() {
  const key = 'all';
  const cached = sourceCache.get(key);
    if (cached && Date.now() - (sourceCacheTime.get(key) || 0) < SOURCE_CACHE_MS) {
    ++sourceRequestId;
    state.sources = [...cached.sources];
    state.pendingSourceAdds = [...cached.pendingAdds];
    state.pendingSourceReplaces = [...cached.pendingReplaces];
    state.pendingSourceRemoves = [...cached.pendingRemoves];
    state.sourcesLoaded = true;
    state.sourceError = '';
    sourcesDisplayed = true;
    updateSourcesView();
    return;
  }
  if (sourcePending?.requestId === sourceRequestId) {
    return sourcePending.promise;
  }
  const requestId = ++sourceRequestId;
  const keepVisible = sourcesDisplayed && state.sources.length > 0;
  if (cached) {
    state.sources = [...cached.sources];
    state.pendingSourceAdds = [...cached.pendingAdds];
    state.pendingSourceReplaces = [...cached.pendingReplaces];
    state.pendingSourceRemoves = [...cached.pendingRemoves];
  } else if (!keepVisible) {
    state.sources = [];
    state.pendingSourceAdds = [];
    state.pendingSourceReplaces = [];
    state.pendingSourceRemoves = [];
  }
  state.sourceError = cached || keepVisible ? '' : '正在读取规则来源…';
  if (!keepVisible) updateSourcesView();

  const pending = (async () => {
    try {
      const result = await exec(`${JOB} config list-sources`);
      if (requestId !== sourceRequestId) return;
      if (Number(result.errno) !== 0) throw new Error(textOf(result) || '读取来源失败');
      const lines = (result.stdout || '').split(/\r?\n/).filter(Boolean);
      const rows = lines.map(line => line.split('\t'));
      const sources = rows.filter(row => row[0] === 'source').map(row => ({ id: row[1], label: row[2], url: row[3], enabled: row[4], configured: row[5], removable: row[6], listType: row[7] === 'rewrite' ? 'rewrite' : 'block' }));
      const pendingAdds = rows.filter(row => row[0] === 'pending_add' && row[1]).map(row => row[1]);
      const pendingReplaces = rows.filter(row => row[0] === 'pending_replace' && row[1] && row[2]).map(row => ({ oldUrl: row[1], newUrl: row[2] }));
      const pendingRemoves = rows.filter(row => row[0] === 'pending_remove' && row[1]).map(row => row[1]);
      sourceCache.set(key, { sources, pendingAdds, pendingReplaces, pendingRemoves });
      sourceCacheTime.set(key, Date.now());
      state.sources = sources;
      state.pendingSourceAdds = pendingAdds;
      state.pendingSourceReplaces = pendingReplaces;
      state.pendingSourceRemoves = pendingRemoves;
      state.sourcesLoaded = true;
      state.sourceError = '';
      sourcesDisplayed = true;
    } catch (error) {
      if (requestId !== sourceRequestId) return;
      if (cached) {
        state.sources = [...cached.sources];
        state.pendingSourceAdds = [...cached.pendingAdds];
        state.pendingSourceReplaces = [...cached.pendingReplaces];
        state.pendingSourceRemoves = [...cached.pendingRemoves];
      }
      state.sourceError = error.message || '无法连接设备后端';
    }
    updateSourcesView();
  })();
  sourcePending = { requestId, promise: pending };
  try { return await pending; }
  finally { if (sourcePending?.requestId === requestId) sourcePending = null; }
}
let catalogRequestId = 0;
let catalogAutoRefreshed = false;
async function loadRuleCatalog(refresh = false, { silent = false } = {}) {
  const requestId = ++catalogRequestId;
  const prevRev = state.catalog?.revision || 0;
  if (!silent) {
    state.catalogLoading = true;
    state.catalogError = '';
    updateSourcesView();
  }
  try {
    const result = await exec(refresh ? `${JOB} config rule-catalog refresh` : `${JOB} config rule-catalog`);
    if (requestId !== catalogRequestId) return;
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '读取推荐规则目录失败');
    const next = parseCatalogJson(result.stdout || '');
    state.catalog = next;
    if (refresh) catalogAutoRefreshed = true;
    if (refresh && !silent) toast(next.revision > prevRev && prevRev > 0 ? `推荐目录已更新至修订 ${next.revision}` : `推荐目录已是最新（修订 ${next.revision}）`);
    else if (refresh && silent && next.revision > prevRev && prevRev > 0) toast(`推荐目录已更新至修订 ${next.revision}`);
  } catch (error) {
    if (requestId !== catalogRequestId) return;
    if (!silent) state.catalogError = error.message || '读取推荐规则目录失败';
  } finally {
    if (requestId === catalogRequestId) {
      state.catalogLoading = false;
      updateSourcesView();
    }
  }
}
async function openRuleCatalog() {
  if (!state.catalog && !state.catalogLoading) await loadRuleCatalog(false);
  if (!catalogAutoRefreshed && state.subscriptionAddMode === 'catalog') void loadRuleCatalog(true, { silent: true });
}
const listPending = {};
async function loadList(kind, force = false) {
  if (!Object.prototype.hasOwnProperty.call(listRequestIds, kind)) throw new Error('Unsupported list');
  if (!force && Date.now() - listCacheTime[kind] < LIST_CACHE_MS && !state.listErrors[kind]) return;
  const requestId = ++listRequestIds[kind];
  const pending = (async () => {
    try {
      const result = await runConfig(`list-${kind}`);
      if (requestId !== listRequestIds[kind]) return await listPending[kind];
      state.lists[kind] = [...new Set((result.stdout || '').split(/\r?\n/).map(x => x.trim().toLowerCase()).filter(x => x && !x.startsWith('#')))];
      listCacheTime[kind] = Date.now();
      delete state.listErrors[kind];
    } catch (error) {
      if (requestId !== listRequestIds[kind]) return await listPending[kind];
      state.listErrors[kind] = error.message || '无法连接设备后端';
    } finally {
      if (listRequestIds[kind] === requestId) delete listPending[kind];
    }
    syncListsView();
  })();
  listPending[kind] = pending;
  return await pending;
}
async function ensurePersonalListsReady(force = false) {
  await Promise.all([loadList('whitelist', force), loadList('blacklist', force)]);
  if (state.listErrors.whitelist || state.listErrors.blacklist) {
    throw new Error('请先刷新本机名单，避免覆盖已有规则');
  }
}
let logsGeneration = 0;
let logsRequestGeneration = 0;
let lastLogsStdout = null;
function loadLogs(force = false) {
  if (state.logsPromise) {
    if (logsRequestGeneration === logsGeneration) return state.logsPromise;
    // A task completed during the previous read. Wait, then coalesce callers
    // into one fresh query instead of accepting a pre-completion snapshot.
    return state.logsPromise.catch(() => {}).then(() => loadLogs(force));
  }
  if (!force && state.logsLoaded && Date.now() - state.logsLoadedAt < LOG_CACHE_MS) return Promise.resolve();
  const generation = logsGeneration;
  logsRequestGeneration = generation;
  state.logsPromise = (async () => {
    let changed = false;
    try {
      const result = await exec(`${JOB} recent`);
      if (generation !== logsGeneration) return;
      if (Number(result.errno) !== 0) throw new Error(textOf(result) || '读取日志失败');
      const stdout = result.stdout || '';
      const sameData = state.logsLoaded && !state.logsError && stdout === lastLogsStdout;
      if (!sameData) {
        lastLogsStdout = stdout;
        state.logs = stdout.split(/\r?\n/).filter(Boolean);
        state.logPage = 0;
        changed = true;
      }
      if (!state.logsLoaded || state.logsError) changed = true;
      state.logsLoaded = true; state.logsLoadedAt = Date.now(); state.logsError = '';
    } catch (error) {
      if (generation !== logsGeneration) return;
      state.logsError = error.message || '无法连接设备后端';
      if (!state.logsLoaded) { state.logs = []; lastLogsStdout = null; }
      changed = true;
      throw error;
    } finally {
      state.logsPromise = null;
      if (changed && generation === logsGeneration && state.page === 'logs' && logsDomDirty()) renderLogList();
    }
  })();
  return state.logsPromise;
}
let logSearchFrame = 0;
const listSearchFrames = { whitelist: 0, blacklist: 0 };
function filterLogs() {
  state.logSearch = $('#log-search')?.value || '';
  state.logPage = 0;
  if (logSearchFrame) cancelAnimationFrame(logSearchFrame);
  logSearchFrame = requestAnimationFrame(() => {
    logSearchFrame = 0;
    if (state.page === 'logs') renderLogList();
  });
}
function filterLists(field) {
  const kind = field.dataset.searchList;
  if (!['whitelist', 'blacklist'].includes(kind)) return;
  state.listSearch[kind] = field.value;
  state.listPage[kind] = 0;
  if (listSearchFrames[kind]) cancelAnimationFrame(listSearchFrames[kind]);
  listSearchFrames[kind] = requestAnimationFrame(() => {
    listSearchFrames[kind] = 0;
    if (state.page === 'lists') renderListResults(kind);
  });
}
async function withButtonPending(button, action) {
  if (!button || button.dataset.uiPending === '1') return;
  button.dataset.uiPending = '1';
  button.disabled = true;
  try { return await action(); }
  finally {
    if (button.isConnected) {
      delete button.dataset.uiPending;
      if (!state.busy) button.disabled = false;
      else button.dataset.jobDisabled = '1';
    }
  }
}
function setBusy(busy) {
  state.busy = busy;
  const controls = $$('.btn:not([data-action="job-retry"]):not([data-action="job-abandon"]), .choice, .action-row[data-action]:not([data-action="observe-shortcut"]), .source-actions button, [data-toggle], [data-sub-toggle], [data-app-filter], [data-policy-field], [data-ipv6-mode], form input, form textarea, form select, form button');
  for (const control of controls) {
    if (busy) {
      if (!control.disabled) {
        control.dataset.jobDisabled = '1';
        control.disabled = true;
      }
    } else if (control.dataset.jobDisabled === '1') {
      control.disabled = false;
      delete control.dataset.jobDisabled;
    }
  }
  syncDomainCheck(false);
}
function drawProgress() {
  const card = $('#update-progress');
  if (!card || !state.progress) return;
  const { stage, elapsed, result } = state.progress;
  card.classList.remove('hidden', 'running', 'done', 'failed');
  card.classList.add(result);
  setText('#update-stage', stage);
  setText('#update-elapsed', elapsed);
}
function progress(stage, elapsed, result = 'running') {
  state.progress = { stage, elapsed, result };
  drawProgress();
}
function abandonPendingJob(action, message) {
  state.jobStalled = false;
  state.jobStallReason = '';
  jobStallResolve = null;
  localStorage.removeItem('abp-pending-job');
  if (action === '--observe') {
    localStorage.removeItem(OBSERVE_SESSION_KEY);
    state.observation = null;
    state.observationError = message;
  }
  state.job = null;
  syncJobBanner();
  setBusy(false);
  syncStatusView();
  toast(message);
}
function jobBannerMarkup() {
  const isTimeout = state.jobStallReason === 'timeout';
  const title = isTimeout ? '等待已超过 10 分钟，原任务可能仍在后台运行' : '与后台通信暂时中断，原任务可能仍在运行';
  const desc = isTimeout
    ? '已暂停自动刷新任务进度，界面保持锁定以避免重复提交。可重新检查状态继续等待；若确认不再等待，再放弃等待并到运行日志核对结果。'
    : '已暂停自动刷新任务进度，界面保持锁定以避免重复提交。可重新检查状态；若确认无法恢复，再放弃等待并到运行日志核对结果。';
  return `<div class="notice warn" role="alert"><div><strong>${title}</strong><p class="field-help">${desc}</p></div></div><div class="btn-row"><button type="button" class="btn" data-action="job-retry">重新检查状态</button><button type="button" class="btn btn-plain" data-action="job-abandon">放弃等待并解锁</button></div>`;
}
function syncJobBanner() {
  const el = $('#job-banner');
  if (!el) return;
  if (state.jobStalled) { el.innerHTML = jobBannerMarkup(); el.hidden = false; }
  else { el.innerHTML = ''; el.hidden = true; }
}
function retryPendingJob() {
  if (!state.job || !state.jobStalled || !jobStallResolve) return false;
  const resolve = jobStallResolve; jobStallResolve = null;
  resolve('retry');
  return true;
}
function forceAbandonPendingJob() {
  const job = state.job;
  if (!job) return false;
  if (state.jobStalled) {
    const resolve = jobStallResolve; jobStallResolve = null;
    state.jobStalled = false;
    state.jobStallReason = '';
    syncJobBanner();
    if (resolve) { resolve('abandon'); return true; }
  }
  if (job.action === '--observe' && state.sniObserve) {
    state.sniObserve = false;
    exec(`${COMMAND} --sni-observe off`).catch(() => {});
  }
  abandonPendingJob(job.action, '已解除锁定，请前往日志确认原任务是否仍在运行或已完成');
  if (job.action === '--observe') render();
  return true;
}
async function handlePollStall(action, reason = 'disconnect') {
  const isTimeout = reason === 'timeout';
  state.jobStalled = true;
  state.jobStallReason = reason;
  syncJobBanner();
  const notice = isTimeout ? '等待已超过 10 分钟，原任务可能仍在后台运行' : '与后台通信暂时中断，原任务可能仍在运行';
  toast(notice);
  if (action === '--update') progress(notice, '可重新检查状态');
  const decision = await new Promise(resolve => { jobStallResolve = resolve; });
  jobStallResolve = null;
  state.jobStalled = false;
  state.jobStallReason = '';
  syncJobBanner();
  if (decision === 'retry') return 'retry';
  if (action === '--observe' && state.sniObserve) {
    state.sniObserve = false;
    await exec(`${COMMAND} --sni-observe off`).catch(() => {});
  }
  abandonPendingJob(action, '已解除锁定，请前往日志确认原任务是否仍在运行或已完成');
  if (action === '--observe') render();
  return 'abandon';
}
async function monitorJob(id, action) {
  let start = Date.now();
  let pollFailures = 0;
  while (true) {
    if (Date.now() - start >= 10 * 60 * 1000) {
      if (await handlePollStall(action, 'timeout') !== 'retry') return -1;
      start = Date.now(); pollFailures = 0;
      continue;
    }
    const elapsed = Date.now() - start;
    await sleep(document.hidden ? 6000 : elapsed < 20000 ? 1500 : elapsed < 90000 ? 2500 : 4500);
    let result;
    try { result = await exec(`${JOB} poll ${id}`); } catch (error) {
      pollFailures += 1;
      if (pollFailures >= JOB_POLL_FAIL_LIMIT) {
        if (await handlePollStall(action, 'disconnect') !== 'retry') return -1;
        start = Date.now(); pollFailures = 0;
        continue;
      }
      if (action === '--update') progress('读取进度遇到连接错误，后台任务可能仍在运行', '稍后可在日志中查看');
      continue;
    }
    if (Number(result.errno) !== 0) {
      pollFailures += 1;
      if (pollFailures >= JOB_POLL_FAIL_LIMIT) {
        if (await handlePollStall(action, 'disconnect') !== 'retry') return -1;
        start = Date.now(); pollFailures = 0;
        continue;
      }
      if (action === '--update') progress('暂时无法读取任务进度，正在重试', '后台任务仍可能运行');
      continue;
    }
    pollFailures = 0;
    const body = result.stdout || '';
    const invalid = body.match(/(?:^|\n)JOB_INVALID=([a-z-]+)\s*$/);
    if (invalid) {
      if (action === '--observe' && state.sniObserve) {
        state.sniObserve = false;
        await exec(`${COMMAND} --sni-observe off`).catch(() => {});
      }
      abandonPendingJob(action, '后台任务已结束或记录已失效，已解除界面锁定；请查看运行日志。');
      if (action === '--observe') render();
      return -1;
    }
    if (action === '--observe') {
      const started = body.match(/OBSERVE_START_EPOCH=(\d+)/);
      if (started && state.observation) {
        state.observation.startedAt = Number(started[1]) * 1000;
        localStorage.setItem(OBSERVE_SESSION_KEY, JSON.stringify(state.observation));
      }
    }
    const done = body.match(/\nJOB_DONE=(\d+)\s*$/);
    if (done) {
      if (action !== '--observe') localStorage.removeItem('abp-pending-job');
      logsGeneration += 1;
      state.logsLoadedAt = 0;
      const needsSourceReload = action === '--update' || action === '--rollback' || action === '--rollback-history';
      if (needsSourceReload) invalidateSources();
      await Promise.allSettled([refreshStatus(true, true), loadLogs(true), ...(needsSourceReload ? [loadSources()] : [])]);
      const code = Number(done[1]);
      const configurationReplaced = code === 0 && (action === '--factory-reset' || action === '--backup-restore');
      if (action === '--update' || action === '--sync-shared') {
        state.sharedLoaded = false;
        if (state.page === 'lists' && state.rulesView === 'shared') await loadSharedRules(true);
      }
      if (configurationReplaced) {
        invalidateDomainCheck();
        resetAppFilter();
        if (state.appFilterOpen) await loadAppFilter();
        invalidateSources();
        state.sources = []; state.pendingSourceAdds = []; state.pendingSourceReplaces = []; state.pendingSourceRemoves = []; state.sourcesLoaded = false; state.sourceError = ''; sourcesDisplayed = false;
        state.subscriptionManageKey = ''; state.subscriptionDetailKey = ''; state.subscriptionRenameKey = ''; state.subscriptionEditKey = ''; state.subscriptionAddMode = ''; state.rulesMoreTool = '';
        state.catalog = null; state.catalogError = ''; catalogAutoRefreshed = false;
        state.lists = { whitelist: [], blacklist: [] };
        state.listErrors = {}; listCacheTime.whitelist = 0; listCacheTime.blacklist = 0;
        resetListView('blacklist'); resetListView('whitelist');
        state.sharedLoaded = false;
        state.sharedRules = []; state.sharedError = ''; state.aiConfig = null;
        state.aiSettingsOpen = false;
        state.aiResults = []; state.aiSelected = []; state.aiError = ''; state.aiOpen = false; state.aiMode = 'analyze';
        state.observation = null; state.observationDomains = []; state.selectedObservationDomains = [];
        state.observationError = ''; state.observationResultsOpen = false; state.observationOpen = true;
        state.sniObserve = false; state.sniObserveChecked = false;
        state.listTab = 'blacklist'; state.dnsPolicyOpen = false; state.backupOpen = false;
        localStorage.removeItem(AI_PENDING_KEY); localStorage.removeItem(OBSERVE_SESSION_KEY);
        ++dnsRequestId;
        Object.assign(state, { dnsLoading: false, dnsBusy: false, dnsInfo: null, dnsDraft: null, dnsResults: [], dnsError: '', dnsMessage: '', dnsPolicyLoaded: false, dnsPolicyInfo: null, dnsPolicyDraft: null, dnsPolicyError: '', dnsPolicyMessage: '' });
        const reloads = [loadSources(), loadList('blacklist', true), loadList('whitelist', true)];
        if (state.dnsOpen) reloads.push(loadDNS());
        if (state.page === 'manage') reloads.push(loadDNSPolicy());
        if (state.page === 'lists' && state.rulesView === 'shared') reloads.push(loadSharedRules(true));
        await Promise.allSettled(reloads);
      }
      if (action === '--observe') {
        if (state.sniObserve) {
          state.sniObserve = false;
          await exec(`${COMMAND} --sni-observe off`).catch(() => {});
        }
        state.observationOpen = true;
        if (code === 0) {
          try { await loadObservationResult(id); localStorage.removeItem('abp-pending-job'); }
          catch (error) { state.observationError = `${error.message} 结果会在设备上短暂保留，可重试读取。`; }
        } else {
          localStorage.removeItem('abp-pending-job');
          localStorage.removeItem(OBSERVE_SESSION_KEY);
          state.observation = null;
          const outputLines = body.split(/\r?\n/).filter(Boolean).filter(line => !line.startsWith('JOB_DONE='));
          state.observationError = outputLines.find(line => line.startsWith('[!]')) || outputLines.at(-1) || '观察失败，请查看运行日志。';
        }
      }
      if (action === '--update') progress(code === 0 ? '规则更新完成' : '更新失败，请查看日志', `耗时 ${Math.floor((Date.now() - start) / 1000)} 秒`, code === 0 ? 'done' : 'failed');
      if (action === '--apply-personal') {
        state.personalApplyError = code !== 0;
        state.personalApplyMessage = code === 0 ? (state.status?.filtering_enabled === 'false' ? '个人名单已应用；过滤当前关闭，开启过滤后生效。' : '个人名单已应用，未更新其他订阅。') : '名单已保存，但应用失败；可点“应用名单”重试，详情见运行日志。';
        pageFragments.delete('lists');
      }
      state.job = null; state.jobStalled = false; state.jobStallReason = ''; syncJobBanner(); setBusy(false);
      if (action === '--dns-save' || action === '--dns-restore') {
        state.dnsMessage = code === 0 ? (action === '--dns-save' ? 'DNS 设置已保存，已保留操作前恢复点。' : '已恢复上次 DNS 配置。') : 'DNS 操作未完成，请查看运行日志；当前配置将重新读取。';
        await loadDNS(code !== 0);
      }
      if (action === '--dns-policy') {
        state.dnsPolicyMessage = code === 0 ? (coreRunning() ? 'DNS 引擎策略已生效。' : 'DNS 引擎策略已保存，将在下次启动 DNS 核心时生效。') : '策略未能应用；已尽量恢复原配置，请查看运行日志。';
        state.dnsPolicyLoaded = false;
        if (state.page === 'manage') await loadDNSPolicy();
        else { state.dnsPolicyInfo = null; state.dnsPolicyDraft = null; }
        renderDNSPolicy();
      }
      syncStatusView();
      if (action === '--observe' || configurationReplaced || action === '--set-per-app-tproxy' || (action === '--apply-personal' && state.page === 'lists') || (state.page === 'lists' && state.rulesView === 'shared')) render();
      toast(action === '--apply-personal' ? state.personalApplyMessage : action === '--observe' ? (code !== 0 ? '域名观察失败' : state.observationError ? '观察已结束，但结果读取失败；请重试读取' : `观察完成，记录 ${fmt(state.observationDomains.length)} 个域名`) : action === '--factory-reset' ? (code === 0 ? '已恢复默认设置' : '恢复默认设置失败；请查看运行日志') : action === '--set-per-app-tproxy' ? (code === 0 ? '分应用接管方式已切换' : '切换失败，请查看运行日志') : (code === 0 ? '操作已完成' : '操作失败，请查看运行日志'));
      return code;
    }
    if (action === '--update') {
      const stages = [...body.matchAll(/\[进度\]\s*([^\r\n]+)/g)];
      progress(stages.length ? stages.at(-1)[1] : '规则更新任务已启动', `已等待 ${Math.floor((Date.now() - start) / 1000)} 秒`);
    } else if (action === '--observe') {
      const progressNode = $('#observe-progress span');
      if (progressNode && state.observation) {
        const remaining = Math.max(0, Math.ceil((state.observation.startedAt + state.observation.duration * 1000 - Date.now()) / 1000));
        progressNode.textContent = `记录中 · 约 ${remaining} 秒后分析。${state.observation.appPackage ? '已打开' : '请打开'}${state.observation.appLabel || '目标应用'}并复现广告，然后返回此页。`;
      }
    }
  }
}
async function startJob(action, argument = '', metadata = {}) {
  if (state.job || jobStarting) throw new Error('已有后台任务正在运行，请先等待当前操作完成');
  jobStarting = true;
  const id = nextJobId();
  let result;
  try { result = await exec(`${JOB} start ${id} ${action}${argument ? ` ${shellArg(argument)}` : ''}${action === '--observe' && metadata.appPackage ? ` ${shellArg(metadata.appPackage)}` : ''}`); }
  finally { jobStarting = false; }
  if (Number(result.errno) !== 0) throw new Error(textOf(result) || '无法启动后台任务');
  if (action === '--observe') {
    state.observation = { id, startedAt: Date.now(), duration: Number(argument), appLabel: String(metadata.appLabel || ''), appPackage: String(metadata.appPackage || ''), active: true, sni: Boolean(state.sniObserve) };
    state.observationDomains = []; state.selectedObservationDomains = []; state.observationPage = 0; state.observationSearch = ''; state.observationFilter = 'all'; state.observationError = ''; state.observationTruncated = false; state.observationResultsOpen = false;
    localStorage.setItem(OBSERVE_SESSION_KEY, JSON.stringify(state.observation));
  }
  state.job = { id, action }; localStorage.setItem('abp-pending-job', `${id}:${action}`);
  if (['--update', '--sync-shared', '--apply-personal', '--rollback', '--rollback-history', '--factory-reset', '--filtering', '--restart', '--resume', '--pause', '--dns-policy'].includes(action)) invalidateDomainCheck();
  setBusy(true);
  if (action === '--update') progress('任务已提交，等待下载进度', '正在启动');
  if (action === '--observe') render();
  void monitorJob(id, action);
}
async function startDiagnosis() {
  await startJob('--diagnose');
  toast('诊断已提交，可在运行日志查看结果');
}
function validObservedDomain(value) {
  return value.length <= 253 && /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$/i.test(value);
}
// Exact app attribution: client_uid is the Linux UID of the socket that sent
// the query. Resolve it once against the package manager (UID -> package) and
// reuse the label catalogue for the Chinese name; the icon is served by the
// Companion App host only. Everything stays on-device through exec(), so the
// WebUI keeps its no-direct-network contract.
let uidPackageIndex = null;
let uidPackagePromise = null;
const UID_PACKAGE_LINE = /^package:([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+)\s+uid:(\d{1,10})$/;
async function loadUidPackageIndex() {
  if (uidPackageIndex) return uidPackageIndex;
  if (uidPackagePromise) return uidPackagePromise;
  uidPackagePromise = (async () => {
    try {
      const result = await exec('pm list packages -U --user 0');
      if (Number(result.errno) === 0) {
        const map = new Map();
        for (const line of String(result.stdout || '').split(/\r?\n/)) {
          const match = line.trim().match(UID_PACKAGE_LINE);
          if (match) map.set(Number(match[2]), match[1]);
        }
        uidPackageIndex = map;
      }
    } catch { /* Keep the numeric UID fallback below. */ }
    return uidPackageIndex;
  })();
  try { return await uidPackagePromise; }
  finally { uidPackagePromise = null; }
}
function observationAppBadge(item) {
  const uids = Array.isArray(item?.uids) ? item.uids.filter(uid => Number.isInteger(uid) && uid > 0) : [];
  if (!uids.length) return '';
  const pkg = uidPackageIndex ? uids.map(uid => uidPackageIndex.get(uid)).find(Boolean) : '';
  if (!pkg) return `<span class="app-badge app-badge-uid">UID ${uids[0]}</span>`;
  const app = state.apps.find(entry => entry.packageName === pkg);
  const label = app && app.label && app.label !== pkg ? app.label : pkg;
  return `<span class="app-badge" title="${esc(pkg)}">${appIcon(pkg)}<span>${esc(label)}</span></span>`;
}
// Compact provenance: SNI rows are highlighted; DNS rows get a muted tag only
// while SNI observation was requested for this session.
function observationSourceBadge(item) {
  if (String(item?.source || '').toLowerCase() === 'sni') return '<span class="source-badge source-badge-sni">SNI</span>';
  if (state.observation?.sni || state.sniObserve) return '<span class="source-badge source-badge-dns">DNS</span>';
  return '';
}
function parseObservationSnapshot(raw, startedAt) {
  let snapshot = String(raw || ''), truncated = false;
  const meta = snapshot.match(/\n__ABP_META__truncated=(0|1)\s*$/);
  if (meta) { truncated = meta[1] === '1'; snapshot = snapshot.slice(0, meta.index); }
  const entries = snapshot.split(/\n__ABP_PAGE__\n/).flatMap(page => {
    const payload = JSON.parse(page);
    if (Array.isArray(payload)) return payload;
    if (Array.isArray(payload?.data)) return payload.data;
    throw new Error('观察结果格式无效，请重试读取。');
  });
  const domains = new Map();
  for (const entry of entries) {
    const time = Date.parse(entry?.time || '');
    if (!Number.isFinite(time) || time < startedAt) continue;
    const question = entry?.question;
    const domain = String(question?.name || question?.host || '').trim().toLowerCase().replace(/\.$/, '');
    if (!validObservedDomain(domain)) continue;
    const current = domains.get(domain) || { domain, count: 0, time: 0, reason: '', filterId: '', uids: [], source: '' };
    current.count += 1; current.time = Math.max(current.time, time);
    const source = String(entry?.source || '').toLowerCase();
    if (source === 'sni' || source === 'dns') current.source = source;
    const uid = Number(entry?.client_uid);
    if (Number.isInteger(uid) && uid > 0 && uid <= 2147483647 && !current.uids.includes(uid)) {
      if (current.uids.length < 8) current.uids.push(uid);
    }
    if (/^Filtered/i.test(String(entry?.reason || ''))) current.reason = String(entry.reason);
    else if (!current.reason) current.reason = String(entry?.reason || '');
    const rules = Array.isArray(entry?.rules) ? entry.rules : [];
    const matchedRule = rules.find(rule => Number.isSafeInteger(rule?.filter_list_id) && rule.filter_list_id !== 0) || rules.find(rule => typeof rule?.text === 'string' && rule.text.trim());
    const ruleId = entry?.filterId || matchedRule?.filter_list_id;
    if (ruleId) current.filterId = String(ruleId);
    const ruleText = typeof matchedRule?.text === 'string' ? matchedRule.text : '';
    if (ruleText) current.ruleText = ruleText.slice(0, 300);
    domains.set(domain, current);
  }
  return { domains: [...domains.values()].sort((a, b) => b.count - a.count || b.time - a.time), truncated };
}
function observationDebugText(domains, startedAt, sourceTruncated = false) {
  const validDomains = domains.filter(item => validObservedDomain(String(item?.domain || '')));
  const included = validDomains.slice(0, 200);
  const lines = [
    `captured_at\t${Math.floor(Date.now() / 1000)}`,
    `started_at\t${Math.floor(Number(startedAt) / 1000)}`,
    `domain_count\t${validDomains.length}`,
    `included_count\t${included.length}`,
    `source_truncated\t${sourceTruncated ? 1 : 0}`,
    'domain\trequests\tlast_seen\treason\tfilter_id',
  ];
  for (const item of included) {
    const count = Math.max(0, Math.floor(Number(item.count) || 0));
    const lastSeen = Math.max(0, Math.floor(Number(item.time) / 1000) || 0);
    const reason = /^[A-Za-z0-9_-]{0,64}$/.test(String(item.reason || '')) ? String(item.reason || '') : '';
    const filterId = /^[0-9]{1,12}$/.test(String(item.filterId || '')) ? String(item.filterId) : '';
    lines.push(`${item.domain}\t${count}\t${lastSeen}\t${reason}\t${filterId}`);
  }
  return `${lines.join('\n')}\n`;
}
async function saveObservationDebug(domains, startedAt, sourceTruncated = false) {
  if (!DEBUG_BUILD) return;
  const payload = observationDebugText(domains, startedAt, sourceTruncated);
  const encoded = btoa(payload);
  if (encoded.length > 100000) throw new Error('本次观察结果过大，未保存调试摘要');
  const result = await exec(`${JOB} debug-save ${shellArg(encoded)}`);
  if (Number(result.errno)) throw new Error(textOf(result) || '调试摘要保存失败');
}
async function loadObservationResult(id) {
  const result = await exec(`${JOB} observe-result ${id}`);
  if (Number(result.errno)) throw new Error(textOf(result) || '无法读取观察结果');
  const saved = state.observation || JSON.parse(localStorage.getItem(OBSERVE_SESSION_KEY) || '{}');
  if (!Number.isFinite(Number(saved.startedAt))) throw new Error('观察时间信息已丢失，请重新观察。');
  const snapshot = parseObservationSnapshot(result.stdout || '', Number(saved.startedAt));
  state.observationDomains = snapshot.domains;
  if (snapshot.domains.some(item => Array.isArray(item.uids) && item.uids.length)) {
    // Attribution needs the UID -> package map and the label catalogue. Both
    // failures only downgrade the badge to "UID <n>", never block results.
    await Promise.allSettled([loadUidPackageIndex(), loadApplications()]);
  }
  state.observationTruncated = snapshot.truncated;
  if (DEBUG_BUILD) {
    state.debugSaveError = '';
    try { await saveObservationDebug(state.observationDomains, saved.startedAt, state.observationTruncated); }
    catch { state.debugSaveError = '调试摘要保存失败；页面观察结果仍可正常查看。'; }
  }
  state.selectedObservationDomains = [];
  state.observationPage = 0;
  state.observationResultsOpen = false;
  state.observation = { ...saved, id, active: false };
  state.observationError = '';
  localStorage.removeItem(OBSERVE_SESSION_KEY);
  localStorage.removeItem('abp-pending-job');
  await exec(`${JOB} observe-clean ${id}`).catch(() => {});
}
async function startObservation() {
  if (state.aiBusy) throw new Error('请先等待当前 AI 分析结束');
  if (state.status?.state !== 'active') {
    const running = state.status?.dns_core_running === '1' || state.status?.state === 'bypassed';
    toast(!running ? 'DNS 核心未运行，请先在总览确认服务状态' : state.status?.dns_takeover === 'off' ? 'DNS 核心正在运行，但接管已关闭；请先开启 DNS 接管再观察' : 'DNS 核心正在运行，但监听或接管异常；请先查看总览或运行诊断');
    return;
  }
  if (!state.selectedApp) { toast('请输入并选择匹配的本机应用'); return; }
  const duration = $('#observe-duration')?.value || '10';
  if (!['5','10','15','30'].includes(duration)) throw new Error('请选择有效观察时长');
  const wantSni = state.status?.sni_supported === '1' && Boolean($('#observe-sni')?.checked);
  state.aiResults = []; state.aiSelected = []; state.aiError = ''; state.aiOpen = false; state.aiMode = 'analyze';
  state.observationOpen = true;
  state.sniObserve = false;
  if (wantSni) {
    const sniResult = await exec(`${COMMAND} --sni-observe on`);
    if (Number(sniResult.errno) !== 0) { toast(textOf(sniResult) || '开启 SNI 观察失败'); return; }
    state.sniObserve = true;
  }
  try {
    await startJob('--observe', duration, { appLabel: state.selectedApp.label, appPackage: state.selectedApp.packageName });
  } catch (error) {
    if (state.sniObserve) {
      state.sniObserve = false;
      await exec(`${COMMAND} --sni-observe off`).catch(() => {});
    }
    throw error;
  }
}

// Clearing only cache directories plus a force-stop keeps logins and data.
async function clearAppCache() {
  const app = state.selectedApp;
  if (!app) throw new Error('请先选择本机应用');
  haptic('confirm');
  await startJob('clear-app-cache', app.packageName);
}
async function disablePrivateDns() {
  if (state.busy) return;
  setBusy(true);
  try {
    const result = await exec(`${COMMAND} --disable-private-dns`);
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '关闭系统私人 DNS 失败');
    toast('已关闭系统私人 DNS');
    await refreshStatus(true, true);
    if (state.page === 'home') render();
  } catch (error) {
    toast(error.message || '关闭系统私人 DNS 失败');
  } finally { setBusy(false); }
}
// Keep the fixed bottom navigation hidden while a modal <dialog> owns the viewport.
// Android WebView fires close asynchronously and ignores :has(), so drive an explicit
// body class from every showModal/close path instead of relying on focus state alone.
function setModalOpen(open) {
  const body = document.body;
  if (body?.classList) body.classList.toggle('modal-open', Boolean(open));
}
function syncModalOpenClass() {
  const body = document.body;
  if (!body?.classList) return;
  const openDialogs = typeof document.querySelectorAll === 'function' ? document.querySelectorAll('dialog[open]') : null;
  body.classList.toggle('modal-open', Boolean(openDialogs && openDialogs.length));
}
function confirm(title, message, yesLabel, onYes, danger = false) {
  const modal = $('#modal');
  restoreToastToBody();
  modal.innerHTML = `<section class="dialog"><div class="dialog-body"><h2 id="dialog-title">${esc(title)}</h2><p id="dialog-description">${esc(message)}</p></div><div class="dialog-actions"><button type="button" class="btn" data-modal="cancel" autofocus>取消</button><button type="button" class="btn ${danger ? 'btn-danger' : 'btn-primary'}" data-modal="yes">${esc(yesLabel)}</button></div></section>`;
  modal.callback = onYes;
  if (modal.open) $('[data-modal="cancel"]', modal).focus();
  else modal.showModal();
  setModalOpen(true);
}

function openTopBlockedModal() {
  const modal = $('#modal');
  if (!modal) return;
  const items = topBlockedDomains(state.status?.dns_stats_json);
  const maxCount = Math.max(1, ...items.map(x => x.count));
  const rows = items.length
    ? `<div class="top-blocked-list">${items.map((item, idx) => {
        const sdk = matchSdkSignature(item.domain);
        const pct = Math.max(6, Math.round((item.count / maxCount) * 100));
        return `<div class="top-blocked-item">
          <div class="top-blocked-row">
            <span class="top-blocked-rank${idx < 3 ? ' top' : ''}">${idx + 1}</span>
            <div class="top-blocked-copy">
              <strong class="top-blocked-domain">${esc(item.domain)}</strong>
              ${sdk ? `<small class="top-blocked-sdk">${esc(sdk.name)}</small>` : ''}
            </div>
            <span class="top-blocked-count">${fmt(item.count)}</span>
          </div>
          <div class="top-blocked-bar"><span style="width:${pct}%"></span></div>
          <div class="top-blocked-actions">
            <button type="button" class="btn btn-plain" data-action="top-blocked-copy" data-domain="${esc(item.domain)}">复制域名</button>
            <button type="button" class="btn btn-plain" data-action="top-blocked-allow" data-domain="${esc(item.domain)}"${state.busy ? ' disabled' : ''}>加入放行名单</button>
          </div>
        </div>`;
      }).join('')}</div>`
    : '<p class="field-help">本周拦截统计已清空或尚无命中记录。</p>';
  modal.callback = null;
  restoreToastToBody();
  modal.innerHTML = `<section class="dialog top-blocked-dialog"><div class="dialog-body"><h2 id="dialog-title">本周拦截排行</h2><p id="dialog-description">${items.length ? `前 ${items.length} 个高频拦截域名 · 按命中次数降序` : '暂无本周拦截记录'}</p>${rows}</div><div class="dialog-actions"><button type="button" class="btn btn-primary" data-modal="cancel">关闭</button></div></section>`;
  if (!modal.open) modal.showModal();
  setModalOpen(true);
}

function openFormDialog(title, message, formClass, subKey, fieldHtml, submitLabel) {
  const modal = $('#modal');
  if (!modal) return;
  modal.callback = null;
  restoreToastToBody();
  modal.innerHTML = `<section class="dialog"><div class="dialog-head"><h2 id="dialog-title">${esc(title)}</h2><p id="dialog-description">${esc(message)}</p></div><form class="${formClass} dialog-form" data-sub-key="${esc(subKey)}"><div class="dialog-body">${fieldHtml}</div><div class="dialog-actions"><button type="button" class="btn" data-modal="cancel">取消</button><button class="btn btn-primary" type="submit">${esc(submitLabel)}</button></div></form></section>`;
  if (!modal.open) modal.showModal();
  setModalOpen(true);
  const field = $('input, textarea', modal);
  if (field?.focus) {
    field.focus();
    if (typeof field.setSelectionRange === 'function') {
      const len = String(field.value || '').length;
      field.setSelectionRange(len, len);
    }
  }
}

async function perform(action, argument = '') {
  try {
    if (state.busy) return;
    if (action === '--factory-reset' && state.aiBusy) throw new Error('请先等待 AI 分析结束，再恢复默认设置');
    if (action === '--update' && state.page !== 'rules') { state.page = 'rules'; render(); }
    await startJob(action, argument);
  } catch (error) { setBusy(false); syncStatusView(); toast(error.message || String(error)); }
}
async function exportLogs() {
  const rows = state.logs.map(line => {
    const [id, status, action, argument, summary] = line.split('\t');
    const ts = Number(id);
    const time = Number.isFinite(ts) && ts > 0 ? new Date(ts).toISOString() : String(id || '');
    return { time, status, action: actionNames[action] || action, argument, summary };
  });
  const content = JSON.stringify(rows, null, 2);
  const path = await saveExportFile('operation-logs', content, 'AdBlock-Pro-operation-logs.json', 'application/json;charset=utf-8');
  if (path) toast(`日志已导出到：${path}`);
}
async function copyRecentLogs() {
  const result = await exec(`${JOB} recent-full`);
  if (Number(result.errno) !== 0) throw new Error(textOf(result) || '读取日志失败');
  await copyText(result.stdout || '');
  toast('最近任务日志已复制（含命令输出）');
}
async function exportObservedDomains() {
  const text = observationExportText();
  if (!text) throw new Error('请先选择要导出的域名');
  const path = await saveExportFile('observed-domains', text, 'AdBlock-Pro-observed-domains.txt', 'text/plain;charset=utf-8');
  return path;
}
async function exportPersonalRules() {
  if (window.ksu) {
    const result = await runConfig('export-rules', 'local');
    const path = String(result.stdout || '').match(/exported_path=([^\r\n]+)/)?.[1];
    if (!path) throw new Error('未能确认导出文件，请检查下载目录权限');
    toast(`已导出到：${path}`);
    return;
  }
  const lines = ['# AdBlock Pro 个人规则', `# 导出日期：${new Date().toISOString().slice(0, 10)}`, '', '[拦截名单]', ...(state.lists.blacklist || []), '', '[放行名单]', ...(state.lists.whitelist || [])];
  downloadBlob(lines.join('\n') + '\n', 'AdBlock-Pro-personal-rules.txt', 'text/plain;charset=utf-8');
}
function downloadBlob(content, filename, mime) {
  const blob = new Blob([content], { type: mime });
  const url = URL.createObjectURL(blob); const link = document.createElement('a'); link.href = url; link.download = filename; link.click(); setTimeout(() => URL.revokeObjectURL(url), 1000);
}
async function saveExportFile(kind, content, fallbackName, mime) {
  if (!window.ksu) { downloadBlob(content, fallbackName, mime); return ''; }
  const bytes = new TextEncoder().encode(content);
  if (bytes.length > 65536) throw new Error('导出文件不能超过 64 KB');
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000) binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  const payload = btoa(binary);
  const result = await exec(`${JOB} config export-file ${kind} ${nextExportId()} ${shellArg(payload)}`);
  if (Number(result.errno)) throw new Error(textOf(result) || '无法写入下载目录');
  const path = String(result.stdout || '').match(/exported_path=([^\r\n]+)/)?.[1];
  if (!path) throw new Error('未能确认导出文件，请检查下载目录权限');
  return path;
}

let sharedPending = null;
function normalizeSharedRuleEntry(raw) {
  const v = String(raw || '').trim().toLowerCase();
  if (v.startsWith('@@||') && v.endsWith('^')) {
    const d = v.slice(4, -1);
    return validObservedDomain(d) ? `@@||${d}^` : '';
  }
  if (v.startsWith('||') && v.endsWith('^$badfilter')) {
    const d = v.slice(2, -11);
    return validObservedDomain(d) ? `||${d}^$badfilter` : '';
  }
  if (v.startsWith('0.0.0.0 ') && v.endsWith('$badfilter')) {
    const d = v.slice(8, -10);
    return validObservedDomain(d) ? `0.0.0.0 ${d}$badfilter` : '';
  }
  return validObservedDomain(v) ? v : '';
}

async function loadSharedRules(force = false) {
  if (!force && state.sharedLoaded) return;
  if (sharedPending) return sharedPending;
  sharedPending = (async () => {
    try {
      const result = await exec(`${JOB} config shared-rules`);
      if (Number(result.errno)) throw new Error(textOf(result) || '无法读取共享规则');
      const lines = String(result.stdout || '').split(/\r?\n/);
      state.sharedRules = [...new Set(lines.filter(x => x.startsWith('domain\t')).map(x => normalizeSharedRuleEntry(x.slice(7))).filter(Boolean))];
      state.sharedRevision = lines.find(x => x.startsWith('revision='))?.slice(9) || '';
      state.sharedUpdatedAt = Number(lines.find(x => x.startsWith('updated_at='))?.slice(11)) || 0;
      state.sharedLoaded = true; state.sharedError = '';
    } catch (error) { state.sharedError = error.message; }
    if (state.page === 'lists' && state.rulesView === 'shared') render(true);
  })();
  try { await sharedPending; } finally { sharedPending = null; }
}

function parsePersonalImport(text, target = 'block') {
  if (new TextEncoder().encode(text).length > 65536) throw new Error('文件不能超过 64 KB，请拆分后导入');
  const result = { blacklist: [], whitelist: [] };
  const raw = text.replace(/^\uFEFF/, '').trim();
  const blockedHosts = new Set(['0.0.0.0', '127.0.0.1', '::1', '::', '255.255.255.255']);
  const skippedHosts = new Set(['localhost', 'localhost.localdomain', 'local', 'broadcasthost', 'ip6-localhost', 'ip6-loopback', 'ip6-localnet', 'ip6-mcastprefix', 'ip6-allnodes', 'ip6-allrouters', '0.0.0.0', '::', '::1']);
  const normalizeHost = value => {
    const domain = String(value).trim().toLowerCase().replace(/\.$/, '');
    if (!domain || skippedHosts.has(domain) || /^[0-9.]+$/.test(domain) || domain.includes(':')) return '';
    return validObservedDomain(domain) ? domain : '';
  };
  if (raw.startsWith('{')) {
    let data; try { data = JSON.parse(raw); } catch { throw new Error('JSON 格式无效'); }
    if (!data || (data.format && data.format !== 'adblock-pro-personal-rules') || (data.version !== undefined && data.version !== 1) || (!Array.isArray(data.blacklist) && !Array.isArray(data.whitelist))) throw new Error('请使用个人名单 JSON 或导出的 TXT 文件');
    for (const kind of ['blacklist','whitelist']) {
      if (data[kind] !== undefined && !Array.isArray(data[kind])) throw new Error('名单字段必须是数组');
      result[kind] = (data[kind] || []).map(value => {
        if (typeof value !== 'string') throw new Error('名单只能包含域名文本');
        const domain = value.trim().toLowerCase().replace(/\.$/, '');
        if (!validObservedDomain(domain)) throw new Error('名单包含无效域名，请检查文件后重试');
        return domain;
      });
      result[kind] = [...new Set(result[kind])];
    }
  } else {
    let kind = target === 'allow' ? 'whitelist' : 'blacklist';
    for (let line of raw.split(/\r\n?|\n/)) {
      let value = line.trim();
      if (!value || /^[#!]/.test(value)) continue;
      if (value === '[拦截名单]') { kind = 'blacklist'; continue; }
      if (value === '[放行名单]') { kind = 'whitelist'; continue; }
      value = value.replace(/[ \t]+#.*$/, '').trim();
      if (!value) continue;
      if (/##|#@#|#\?#/.test(value)) continue;
      if (value.length > 2 && value.startsWith('/') && value.endsWith('/')) continue;
      // EasyList/AdGuard URL path rules such as /ads/banner.js are not bare
      // domains and cannot be represented in personal lists. Skip them
      // fail-closed, while still rejecting absolute filesystem paths.
      if (/^\/(?:[A-Za-z0-9._~%-]+\/)*[A-Za-z0-9._~%-]+\.[A-Za-z0-9]{1,10}(?:[?#][A-Za-z0-9._~%=+-]*)?$/.test(value) &&
        !value.includes('..') && !value.includes('&&') &&
        !/^\/(?:etc|proc|sys|dev|tmp|var|usr|bin|sbin|boot|root|home)\//.test(value)) continue;
      const dollar = value.indexOf('$');
      let pattern = value;
      if (dollar > 0) {
        pattern = value.slice(0, dollar).trim();
        const modifier = value.slice(dollar + 1).trim().toLowerCase();
        // AdGuard/EasyList modifier rules are not bare domains. Their values
        // may legitimately contain ';' (e.g. $dnsrewrite=NOERROR;A;1.2.3.4),
        // so recognize safe filter syntax and skip unsupported modifiers
        // fail-closed before the shell-safety check below.
        const modifierRule = /^[A-Za-z0-9._:/=,+^|*?~@%!-]+$/.test(pattern) &&
          /^(?:~?[a-z][a-z0-9_-]*(?:=[a-z0-9_.:/,;+^|*?~@%!-]+)?)(?:,~?[a-z][a-z0-9_-]*(?:=[a-z0-9_.:/,;+^|*?~@%!-]+)?)*$/.test(modifier);
        if (modifierRule) {
          if (pattern.includes('../') || pattern.includes('..\\')) throw new Error('名单包含无效域名，请检查文件后重试');
          if (!/^important(?:,important)*$/.test(modifier)) continue;
        }
      }
      if (/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f<>;`"'()\\]/.test(value) || value.includes('../') || value.includes('..\\') || value.includes('&&') || /^(?:\/|\.{1,2}[\\/]|[A-Za-z]:[\\/]|~[\\/])/.test(value) || /(?:^|[\s|])(?:\/|~[\\/])/.test(value)) throw new Error('名单包含无效域名，请检查文件后重试');
      if (dollar >= 0) {
        pattern = value.slice(0, dollar).trim();
        const modifier = value.slice(dollar + 1).trim().toLowerCase();
        // A personal list stores bare domains, so only $important (already
        // implied by the personal priority band) can be represented. Skip
        // other modifiers fail-closed instead of widening scoped rules.
        if (!pattern || !/^important(?:,important)*$/.test(modifier)) continue;
      }
      if (pattern.startsWith('@@||') || pattern.startsWith('||')) {
        const allow = pattern.startsWith('@@||');
        const body = pattern.slice(allow ? 4 : 2);
        if (!body.endsWith('^') || /[ \t]/.test(body)) continue;
        const token = body.slice(0, -1);
        if (!token || /[*/\\]/.test(token)) continue;
        const domain = normalizeHost(token);
        if (domain) result[allow ? 'whitelist' : 'blacklist'].push(domain);
        continue;
      }
      if (pattern.startsWith('|') || pattern.includes('://')) continue;
      const fields = pattern.split(/[ \t]+/).filter(Boolean);
      if (fields.length > 1) {
        if (!blockedHosts.has(fields[0])) continue;
        for (const host of fields.slice(1)) {
          if (host.startsWith('#')) continue;
          const domain = normalizeHost(host);
          if (domain) result[kind].push(domain);
        }
      } else if (fields.length === 1) {
        const token = fields[0];
        if (/[*/\\]/.test(token) || token.startsWith('@@')) continue;
        const domain = normalizeHost(token.endsWith('^') ? token.slice(0, -1) : token);
        if (domain) result[kind].push(domain);
      }
    }
    for (const kind of ['blacklist','whitelist']) result[kind] = [...new Set(result[kind])];
  }
  const allowed = new Set(result.whitelist);
  if (result.blacklist.some(domain => allowed.has(domain))) throw new Error('同一域名不能同时加入拦截和放行名单');
  if (!result.blacklist.length && !result.whitelist.length) throw new Error('文件中没有可导入的域名');
  if (result.blacklist.length + result.whitelist.length > 5000) throw new Error('单次最多导入 5,000 条域名');
  return result;
}
function preparePersonalImport(lists) {
  const prepared = { blacklist: [], whitelist: [] };
  let skipped = 0;
  let maxLength = 0;
  for (const kind of ['blacklist', 'whitelist']) for (const domain of lists[kind]) maxLength = Math.max(maxLength, domain.length);
  if (!lists.blacklist.length && !lists.whitelist.length) return { lists: prepared, skipped };
  // Index only the saved lists so overlapping entries in this batch keep their existing behavior.
  const existing = new Set([...(state.lists.blacklist || []), ...(state.lists.whitelist || [])]);
  const parents = new Set();
  for (const domain of existing) {
    // Longer suffixes cannot match an incoming domain; avoid expanding malformed long saved lines.
    for (let dot = domain.indexOf('.', Math.max(0, domain.length - maxLength - 1)); dot !== -1; dot = domain.indexOf('.', dot + 1)) parents.add(domain.slice(dot + 1));
  }
  function overlaps(domain) {
    if (parents.has(domain)) return true;
    for (let part = domain; ; ) {
      if (existing.has(part)) return true;
      const dot = part.indexOf('.');
      if (dot === -1) return false;
      part = part.slice(dot + 1);
    }
  }
  for (const kind of ['blacklist', 'whitelist']) {
    for (const domain of lists[kind]) {
      if (overlaps(domain)) skipped++;
      else prepared[kind].push(domain);
    }
  }
  return { lists: prepared, skipped };
}
async function applyPersonalRules() {
  if (state.job || jobStarting) throw new Error('已有后台任务正在运行，请等待完成');
  setBusy(true);
  state.personalApplyMessage = '正在应用个人名单，无需下载订阅…';
  state.personalApplyError = false;
  try { await startJob('--apply-personal'); }
  catch (error) {
    setBusy(false);
    state.personalApplyError = true;
    state.personalApplyMessage = '名单已保存，但尚未应用；请稍后点“应用名单”重试。';
    throw new Error(`${state.personalApplyMessage} ${error.message}`);
  } finally { pageFragments.delete('lists'); if (state.page === 'lists') render(); }
}
async function savePersonalDomain(action, domain, kind) {
  setBusy(true);
  try {
    await runConfig(action, domain);
    const changed = action.startsWith('add-') ? ['blacklist', 'whitelist'] : [kind];
    changed.forEach(resetListView);
    await Promise.all(changed.map(name => loadList(name, true)));
  }
  finally { setBusy(false); }
  await applyPersonalRules();
}
async function importPersonalLists(lists, message = '个人名单已合并保存') {
  if (state.busy) throw new Error('请先等待当前操作完成');
  setBusy(true);
  try {
  const wire = [...lists.blacklist.map(x => `B\t${x}`), ...lists.whitelist.map(x => `W\t${x}`)].join('\n') + '\n';
  if (wire.length > 65536) throw new Error('域名数据过大，请拆分后导入');
  await runConfig('import-lists', btoa(wire));
  await Promise.all([loadList('blacklist', true), loadList('whitelist', true)]);
  state.selectedObservationDomains = [];
  render(); toast(message);
  } finally { setBusy(false); }
  await applyPersonalRules();
}
async function importPersonalFile(file) {
  if (!file) return;
  if (file.size > 65536) throw new Error('文件不能超过 64 KB，请拆分后导入');
  const target = $('#personal-import-target')?.value === 'allow' ? 'allow' : 'block';
  const parsed = parsePersonalImport(await file.text(), target);
  await ensurePersonalListsReady();
  const preview = preparePersonalImport(parsed);
  const additions = preview.lists.blacklist.length + preview.lists.whitelist.length;
  if (!additions) throw new Error('没有新域名可导入；现有名单中的重复或冲突项已跳过');
  confirm('确认导入个人名单？', `预览：新增拦截 ${preview.lists.blacklist.length} 个、放行 ${preview.lists.whitelist.length} 个；跳过现有名单重复或冲突项 ${preview.skipped} 个。注释、无效主机和重复项会跳过；不安全或非法格式会在预览前拒绝。`, '确认导入', async () => {
    try { await importPersonalLists(preview.lists, `已导入 ${additions} 个个人规则`); }
    catch (error) { toast(error.message || '导入失败'); }
  });
}

function encodeTextBase64(text) {
  const bytes = new TextEncoder().encode(text);
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000) binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(binary);
}
async function importPastedRules() {
  if (state.busy) throw new Error('请先等待当前操作完成');
  const target = $('#personal-import-target')?.value === 'allow' ? 'allow' : 'block';
  const text = String($('#personal-import-text')?.value || '').replace(/\r\n?/g, '\n').trim();
  if (!text || !text.split('\n').some(line => line.trim() && !/^[#!]/.test(line.trim()))) throw new Error('请粘贴要导入的规则文本');
  if (new TextEncoder().encode(text).length > 1024 * 1024) throw new Error('导入文本不能超过 1 MB，请分批导入');
  setBusy(true);
  state.personalImportError = false;
  state.personalImportMessage = '正在导入规则…';
  try {
    const result = await runConfig('import-personal', target, encodeTextBase64(text));
    const output = textOf(result);
    const match = output.match(/imported=(\d+)\s+skipped=(\d+)/);
    if (!match) throw new Error(output || '导入结果无效');
    const added = Number(match[1]), skipped = Number(match[2]);
    const label = target === 'allow' ? '放行白名单' : '拦截黑名单';
    state.personalImportMessage = added ? `已导入 ${fmt(added)} 个域名到${label}，跳过 ${fmt(skipped)} 个。` : `没有新增域名，跳过 ${fmt(skipped)} 个。`;
    state.personalImportError = added === 0;
    await Promise.all([loadList('blacklist', true), loadList('whitelist', true)]);
    state.personalImportOpen = true;
    if (state.page === 'lists') render();
    toast(state.personalImportMessage);
    if (added) await applyPersonalRules();
  } catch (error) {
    state.personalImportError = true;
    state.personalImportMessage = error.message || '导入失败';
    if (state.page === 'lists') render();
    throw error;
  } finally {
    setBusy(false);
  }
}

let applicationsPending = null;
let applicationCatalogueIndex = null;
let applicationMatchesCache = null;
async function loadApplications(force = false) {
  if (applicationsPending) return applicationsPending;
  if (state.appsLoaded && !force) return;
  state.appsLoading = true; updateApplicationResults(); if (state.appFilterOpen) renderAppFilter();
  applicationsPending = (async () => {
    try { state.apps = await listApplications(); state.appsLoaded = true; state.appsError = ''; }
    catch (error) { state.appsError = error.message || '无法读取应用，请检查宿主权限'; }
    finally { state.appsLoading = false; resolveApplication(); updateApplicationResults(); if (state.appFilterOpen) renderAppFilter(); }
  })();
  try { await applicationsPending; } finally { applicationsPending = null; }
}
function matchingApplications() {
  const query = state.appQuery.trim().normalize('NFKC').toLowerCase();
  if (!query) return [];
  if (!applicationCatalogueIndex || applicationCatalogueIndex.apps !== state.apps) {
    applicationCatalogueIndex = { apps: state.apps, entries: state.apps.map(app => ({
      app, label: app.label.normalize('NFKC').toLowerCase(), packageName: app.packageName.toLowerCase(),
    })) };
    applicationMatchesCache = null;
  }
  if (!applicationMatchesCache || applicationMatchesCache.apps !== state.apps || applicationMatchesCache.query !== query) {
    const entries = applicationCatalogueIndex.entries.filter(x => x.label.includes(query) || x.packageName.includes(query));
    applicationMatchesCache = { apps: state.apps, query, matches: entries.map(x => x.app), exact: entries.filter(x => x.label === query || x.packageName === query).map(x => x.app) };
  }
  return applicationMatchesCache.matches;
}
function resolveApplication() {
  const matches = matchingApplications();
  const query = state.appQuery.trim().normalize('NFKC').toLowerCase();
  const exact = applicationMatchesCache?.apps === state.apps && applicationMatchesCache.query === query ? applicationMatchesCache.exact : [];
  state.selectedApp = exact.length === 1 ? exact[0] : matches.length === 1 ? matches[0] : null;
}
function applicationResults() {
  if (!state.appQuery.trim()) return '<p class="field-help">支持应用名称或包名。</p>';
  if (state.appsLoading) return '<p class="field-help" role="status">正在匹配本机应用…</p>';
  if (state.appsError) return `<p class="field-help">${esc(state.appsError)} <button class="btn" data-action="apps-retry">重试</button></p>`;
  const matches = matchingApplications();
  if (!matches.length) return '<p class="field-help">没有匹配应用。新安装的应用可点「刷新应用」，也可检查名称或输入完整包名。</p>';
  const clear = state.selectedApp
    ? `<div class="btn-row"><button class="btn" data-action="clear-app-cache" ${state.busy ? 'disabled' : ''}>清理该应用缓存并强停</button></div>`
    : '';
  return matches.slice(0,8).map(app => `<button type="button" class="app-match ${state.selectedApp?.packageName === app.packageName ? 'selected' : ''}" data-action="app-select" data-package="${esc(app.packageName)}">${appIcon(app.packageName)}<strong>${esc(app.label)}</strong><small>${esc(app.packageName)}</small></button>`).join('') + (matches.length > 8 ? '<p class="field-help">匹配项较多，请继续输入名称。</p>' : '') + clear;
}
function updateApplicationResults() {
  const node = $('#observe-app-results'); if (node) node.innerHTML = applicationResults();
  const button = $('[data-action="observe-start"]'); if (button) button.disabled = state.busy || state.appsLoading || !state.selectedApp;
  const refresh = $('[data-action="apps-refresh"]'); if (refresh) { refresh.disabled = state.busy || state.appsLoading; refresh.textContent = state.appsLoading ? '读取中…' : '刷新应用'; }
}

async function openExternalUrl(url, label = '链接', { notice = false } = {}) {
  const allowed = notice ? HTTPS_URL.test(String(url ?? '')) : (url === PROJECT_URL || url === RELEASES_URL || url === `${PROJECT_URL}/releases/latest` || url === SUPPORT_URL);
  if (!allowed) throw new Error('不允许的外部链接');
  try {
    const result = await exec(`am start --user 0 -a android.intent.action.VIEW -d ${shellArg(url)}`);
    if (Number(result?.errno) === 0) { toast(`已尝试在浏览器打开${label}`); return; }
  } catch { /* Fall back to clipboard when the host cannot launch an external Activity. */ }
  await copyText(url);
  toast(`未能直接跳转浏览器，已复制${label}`);
}

function parsePositiveCode(value) {
  if (typeof value === 'number') return Number.isSafeInteger(value) && value > 0 ? value : 0;
  if (typeof value === 'string' && /^[1-9][0-9]{0,9}$/.test(value.trim())) {
    const n = Number(value.trim());
    return Number.isSafeInteger(n) && n <= 2147483647 ? n : 0;
  }
  return 0;
}

async function checkModuleUpdate() {
  if (state.updateCheckBusy) return;
  state.updateCheckBusy = true;
  syncUpdateCheckView();
  try {
    const result = await exec('sh /data/adb/modules/bindhosts_personal/webui-config.sh check-update');
    if (Number(result.errno) !== 0) throw new Error(textOf(result) || '无法获取最新版本信息');
    const lines = String(result.stdout || '').trim().split(/\r?\n/);
    const [rawVer = 'unknown', rawCode = '0'] = (lines.shift() || '').split('\t');
    let remote;
    try { remote = JSON.parse(lines.join('\n') || ''); } catch { throw new Error('远端版本信息格式无效'); }
    if (!remote || typeof remote !== 'object' || Array.isArray(remote)) throw new Error('远端版本信息格式无效');
    const currentCode = parsePositiveCode(rawCode);
    const remoteCode = parsePositiveCode(remote.versionCode);
    const remoteVersion = typeof remote.version === 'string' && remote.version.trim() ? remote.version.trim() : '';
    if (!remoteVersion || !remoteCode) throw new Error('远端版本信息格式无效');
    if (!currentCode) {
      state.updateCheck = { currentVersion: rawVer, currentCode: 0, remoteVersion, remoteCode, unknownCurrent: true, error: '' };
      toast('无法确认本地版本编号');
    } else if (remoteCode > currentCode) {
      state.updateCheck = { currentVersion: rawVer, currentCode, remoteVersion, remoteCode, hasUpdate: true, error: '' };
      toast(`发现新版本 ${remoteVersion}`);
    } else if (remoteCode < currentCode) {
      state.updateCheck = { currentVersion: rawVer, currentCode, remoteVersion, remoteCode, localNewer: true, error: '' };
      toast('当前本地版本较新');
    } else {
      state.updateCheck = { currentVersion: rawVer, currentCode, remoteVersion, remoteCode, upToDate: true, error: '' };
      toast('当前已是最新版本');
    }
  } catch (error) {
    state.updateCheck = { error: error.message || '检查更新失败，请稍后重试' };
    toast(state.updateCheck.error);
  } finally {
    state.updateCheckBusy = false;
    syncUpdateCheckView();
  }
}

// Finish the first frame before calling the KernelSU native Shell bridge.
// An earlier tab's scheduled request cannot start after navigation changed.
function schedulePageLoad(page) {
  const epoch = ++navigationEpoch;
  requestAnimationFrame(() => {
    setTimeout(() => {
      if (epoch !== navigationEpoch || state.page !== page) return;
      if (page === 'home' && !state.noticesLoaded) void loadNotices();
      if (page === 'rules') {
        void loadSources();
        if (((!state.status && state.error) || (state.status && !isFilterStatusReadable(state.status.dns_filter_json))) && !state.busy) {
          statusRetryCount = 0;
          void refreshStatus(true, true);
        }
      }
      else if (page === 'lists') { if (state.rulesView === 'shared') void loadSharedRules(); else void Promise.allSettled([loadList('whitelist'), loadList('blacklist')]); }
      else if (page === 'manage') {
        if (!state.dnsPolicyLoaded && !state.busy) void loadDNSPolicy();
        if (!state.trustedWifiLoaded && !state.trustedWifiLoading) void loadTrustedWifi();
      }
      else if (page === 'logs' && (!state.logsLoaded || Date.now() - state.logsLoadedAt >= LOG_CACHE_MS)) void loadLogs().catch(() => {});
    }, 0);
  });
}

let pageAnimationTimer = 0;
// Page transitions only move transform/opacity; the reduced-motion media query
// in style.css disables the animation itself.
function animatePage(host = $('#page-content')) {
  if (!host?.classList) return;
  host.classList.remove('page-enter');
  void host.offsetWidth;
  host.classList.add('page-enter');
  clearTimeout(pageAnimationTimer);
  pageAnimationTimer = setTimeout(() => host.classList.remove('page-enter'), 200);
}
function animateNavPill(page) {
  const button = $(`.mobile-item[data-nav="${page}"]`);
  if (!button?.classList) return;
  button.classList.remove('just-selected');
  void button.offsetWidth;
  button.classList.add('just-selected');
  setTimeout(() => button.classList.remove('just-selected'), 220);
}

function navigate(next) {
  if (typeof clearSubLongPress === 'function') clearSubLongPress();
  if (!pages[next] || next === state.page) return;
  state.openAppearanceMenu = '';
  closeSelectMenu();
  const host = $('#page-content');
  if (host) {
    // Preserve actual DOM and form state rather than reparsing page HTML.
    const fragment = document.createDocumentFragment();
    while (host.firstChild) fragment.appendChild(host.firstChild);
    pageFragments.set(state.page, fragment);
  }
  state.page = next;
  document.documentElement.scrollTop = 0;
  document.body.scrollTop = 0;
  const saved = host && pageFragments.get(next);
  if (saved) {
    host.appendChild(saved);
    pageFragments.delete(next);
    $$('[data-nav]').forEach(button => {
      const selected = button.dataset.nav === next;
      button.classList.toggle('selected', selected);
      button.setAttribute('aria-current', selected ? 'page' : 'false');
    });
    const breadcrumb = $('.breadcrumb b');
    if (breadcrumb) breadcrumb.textContent = pages[next];
    syncStatusView();
    if (next === 'home') syncNoticeBell();
    if (next === 'manage') { applyTheme(); syncUpdateCheckView(); renderDiagnostics(); }
    if (next === 'lists') syncListsView();
    if (next === 'logs' && logsDomDirty()) renderLogList();
    if (next === 'rules') updateSourcesView();
    if (next === 'rules' && state.progress) drawProgress();
    setBusy(state.busy);
  } else {
    render(true);
  }
  animateNavPill(next);
  animatePage();
  schedulePageLoad(next);
}

function openObservationFromHome() {
  state.rulesView = 'local';
  pageFragments.delete('lists');
  state.observationOpen = true;
  navigate('lists');
  const observation = $('#domain-observation');
  observation?.focus?.({ preventScroll: true });
  observation?.scrollIntoView?.({ block: 'start', behavior: 'instant' });
}

document.addEventListener('mousedown', event => {
  const select = resolveFieldSelect(event.target);
  if (select && !select.disabled && !state.busy) event.preventDefault();
});

document.addEventListener('click', async event => {
  if (event.target?.closest?.('[data-select-scrim]')) { closeSelectMenu(); return; }
  const selectOption = event.target?.closest?.('[data-select-option]');
  if (selectOption) {
    const select = activeSelect;
    const option = select?.options?.[Number(selectOption.dataset.selectOption)];
    closeSelectMenu();
    if (select && option && !option.disabled) {
      select.value = option.value;
      if (typeof Event === 'function' && select.dispatchEvent) {
        select.dispatchEvent(new Event('change', { bubbles: true }));
        select.dispatchEvent(new Event('input', { bubbles: true }));
      }
    }
    select?.focus?.();
    return;
  }
  const fieldSelect = resolveFieldSelect(event.target);
  if (fieldSelect && !fieldSelect.disabled && !state.busy) {
    event.preventDefault();
    openSelectMenu(fieldSelect);
    return;
  }
  const navButton = event.target.closest('[data-nav]');
  if (navButton) { navigate(navButton.dataset.nav); return; }
  if (handleNoticeBackdrop(event)) return;
  const appearanceTrigger = event.target.closest('[data-appearance-trigger]');
  if (appearanceTrigger) { toggleAppearanceMenu(appearanceTrigger.dataset.appearanceTrigger); return; }
  if (event.target.closest('[data-appearance-scrim]')) { closeAppearanceMenu(); return; }
  const appearanceOption = event.target.closest('[data-appearance-option]');
  if (appearanceOption) { selectAppearanceOption(appearanceOption.dataset.appearanceOption, appearanceOption.dataset.value); return; }
  const modalButton = event.target.closest('[data-modal]');
  if (modalButton) {
    const modal = $('#modal');
    const callback = modal.callback;
    modal.callback = null;
    const yes = modalButton.dataset.modal === 'yes';
    modal.close();
    if (yes && callback) callback();
    return;
  }
  const button = event.target.closest('[data-action], [data-filter]');
  if (button?.dataset.action === 'observe-shortcut') { openObservationFromHome(); return; }
  const noticeAction = button?.dataset.action === 'notice-bell' || button?.dataset.action === 'notice-ack' || button?.dataset.action === 'notice-link';
  const jobControl = button?.dataset.action === 'job-retry' || button?.dataset.action === 'job-abandon';
  if (!button || (state.busy && button.dataset.action !== 'theme' && !noticeAction && !jobControl && !button.dataset.filter)) return;
  if (button.dataset.filter) {
    state.logFilter = button.dataset.filter;
    state.logPage = 0;
    $$('.log-filter').forEach(filter => {
      filter.classList.toggle('selected', filter === button);
      filter.setAttribute('aria-pressed', String(filter === button));
    });
    renderLogList();
    return;
  }
  switch (button.dataset.action) {
    case 'app-filter-open':
      if (state.appFilterOpen) { closeSettingsPanels(['appFilterOpen']); renderAppFilter(); break; }
      closeOtherSettingsPanels('appFilterOpen');
      state.appFilterOpen = true; renderAppFilter();
      await Promise.allSettled([loadAppFilter(), loadApplications()]);
      break;
    case 'app-filter-close': closeSettingsPanels(['appFilterOpen']); renderAppFilter(); break;
    case 'app-filter-reload': await Promise.allSettled([loadAppFilter(), loadApplications(true)]); break;
    case 'app-filter-page': if (Number.isInteger(Number(button.dataset.page))) { state.appFilterPage = Number(button.dataset.page); renderAppFilterResults(); } break;
    case 'ai-open': void openAI(); break;
    case 'ai-reverse-open': void openAIReverse(); break;
    case 'ai-settings':
      if (state.page === 'manage' && state.aiSettingsOpen) {
        state.aiSettingsOpen = false; pageFragments.delete('manage'); render(true);
        break;
      }
      closeOtherSettingsPanels('aiSettingsOpen');
      void openAI(true); break;
    case 'ai-settings-close': state.aiSettingsOpen = false; pageFragments.delete('manage'); render(true); break;
    case 'ai-view-results': state.aiOpen = true; renderAI(); revealAI(); break;
    case 'ai-back-observation': if (!state.aiBusy) { state.aiOpen = false; state.observationResultsOpen = true; const raw = $('#observe-results'); if (raw) raw.open = true; renderAI(); revealAI('#observe-results'); } break;
    case 'ai-settings-toggle': closeOtherSettingsPanels('aiSettingsOpen'); void openAI(true); break;
    case 'ai-deepseek': { const f = $('#ai-config-form'); if (f) { f.elements.endpoint.value = 'https://api.deepseek.com/chat/completions'; f.elements.model.value = 'deepseek-flash'; f.elements.key.value = ''; } break; }
    case 'ai-clear': confirm('删除 AI 配置？', '删除本机保存的接口密钥，不影响 DNS 或个人规则。', '删除配置', async () => { try { await aiCall('clear'); state.aiConfig = null; state.aiSettingsOpen = true; renderAISettings(); } catch (e) { toast(e.message); } }, true); break;
    case 'ai-analyze': requestAIAnalysis(); break;
    case 'ai-page': state.aiPage = Math.max(0, Number(button.dataset.page) || 0); renderAI(); break;
    case 'ai-select-all': state.aiSelected = [...new Set(state.aiResults.filter(r => aiResultSelectable(r) && validObservedDomain(r.domain)).map(r => r.domain))]; renderAI(); break;
    case 'ai-clear-selection': state.aiSelected = []; renderAI(); break;
    case 'ai-import': importAIResults().catch(e => toast(e.message)); break;
    case 'ai-submit': { const domains = selectedAIResults(); if (domains.length) confirm('准备共享候选草稿？', '所选域名将写入 GitHub 草稿链接。请仅选择愿意公开的域名；需你手动提交，审核通过后才会进入共享规则。', '复制草稿链接', async () => { try { await copyText(communityIssueUrl(domains)); toast('草稿链接已复制，请在浏览器检查并手动提交'); } catch (e) { toast(e.message); } }); break; }
    case 'theme': setThemeMode(state.theme === 'dark' ? 'light' : 'dark'); break;
    case 'disable-private-dns': void disablePrivateDns(); break;
    case 'dismiss-retry-storm': {
      const key = String(button.dataset.stormKey || '');
      if (key) {
        state.dismissedStormKeys.add(key);
        saveDismissedStormKeys();
      }
      const slot = $('[data-retry-storm-slot]');
      if (slot) slot.innerHTML = retryStormBanner(state.status);
      break;
    }
    case 'clear-app-cache': {
      const app = state.selectedApp;
      if (!app) { toast('请先选择本机应用'); break; }
      confirm('清理应用缓存并强制停止？', `将清理「${app.label}」的缓存与代码缓存，并强制停止该应用。只会删除缓存，不会删除登录状态、文件、数据库或偏好设置。`, '清理并强停', () => { clearAppCache().catch(e => toast(e.message)); });
      break;
    }
    case 'personal-rules-export': exportPersonalRules().catch(e => toast(e.message)); break;
    case 'personal-rules-apply': try { await applyPersonalRules(); } catch (e) { toast(e.message); } break;
    case 'personal-rules-import': $('#personal-rules-file')?.click(); break;
    case 'personal-import-paste': importPastedRules().catch(e => toast(e.message || String(e))); break;
    case 'shared-open': state.rulesView = 'shared'; pageFragments.delete('lists'); if (state.page !== 'lists') navigate('lists'); else render(true); void loadSharedRules(); void loadSources(); break;
    case 'shared-back': state.rulesView = 'local'; render(true); schedulePageLoad('lists'); break;
    case 'shared-sync': perform('--sync-shared'); break;
    case 'shared-source-add': {
      try { await runConfig('set-source', 'shared', 'on', 'balanced'); invalidateSources(); await loadSources(); if (state.page === 'lists' && state.rulesView === 'shared') render(true); toast('共享规则来源已启用；执行更新后生效'); }
      catch (e) { toast(e.message); }
      break;
    }
    case 'shared-source-disable': {
      try { await runConfig('set-source', 'shared', 'off'); invalidateSources(); await loadSources(); if (state.page === 'lists' && state.rulesView === 'shared') render(true); toast('共享规则已停用；执行更新后生效'); }
      catch (e) { toast(e.message); }
      break;
    }
    case 'shared-source-remove': {
      confirm('移除共享规则来源？', '移除后下次更新将不再自动加载共享抓包规则，不会删除个人黑白名单。', '移除来源', async () => {
        try { await runConfig('remove-source', 'shared'); invalidateSources(); await loadSources(); if (state.page === 'lists' && state.rulesView === 'shared') render(true); toast('已移除共享规则来源；执行更新后生效'); }
        catch (e) { toast(e.message); }
      });
      break;
    }
    case 'shared-submit-candidate': {
      if (!selectedObservationDomains().length) {
        state.rulesView = 'local'; state.observationResultsOpen = true; render(true); toast('请先在域名观察结果中选择候选域名'); break;
      }
      try { await copyText(communityIssueUrl()); toast('GitHub 候选草稿链接已复制；检查内容后手动提交，审核通过后才会进入共享规则'); }
      catch (e) { toast(e.message); }
      break;
    }
    case 'shared-page': state.sharedPage = Math.max(0, Number(button.dataset.page) || 0); renderSharedResults(); break;
    case 'app-select': {
      const app = state.apps.find(x => x.packageName === button.dataset.package);
      if (app) { state.selectedApp = app; state.appQuery = app.label; const field = $('#observe-app'); if (field) field.value = app.label; updateApplicationResults(); }
      break;
    }
    case 'apps-refresh':
    case 'apps-retry': void loadApplications(true); break;
    case 'open-project-link': try { await openExternalUrl(PROJECT_URL, '项目链接'); } catch (e) { toast(e.message); } break;
    case 'notice-bell': openNoticeFromBell(); break;
    case 'notice-ack': void acknowledgeNotice(button.dataset.noticeId || ''); break;
    case 'notice-link': void followNotice(button.dataset.noticeId || ''); break;
    case 'notice-history-refresh': void loadNoticeHistory(true); break;
    case 'notice-history-close': closeNoticeModal(); break;
    case 'notice-history-link': {
      const url = button.dataset.url || '';
      const id = button.dataset.noticeId || '';
      if (id && state.notices.some(n => n.id === id)) void dismissNotice(id);
      if (HTTPS_URL.test(url)) {
        openExternalUrl(url, '公告链接', { notice: true }).catch(() => toast('无法打开公告链接'));
      }
      break;
    }
    case 'feedback-open': openFeedbackSheet(); break;
    case 'feedback-close': closeFeedbackSheet(); break;
    case 'feedback-reset': resetFeedbackForm(); break;
    case 'feedback-tab': {
      const next = button.dataset.tab === 'history' ? 'history' : 'new';
      state.feedbackTab = next;
      state.feedbackReceiptId = '';
      renderFeedbackSheet();
      if (next === 'history') {
        markFeedbackTicketsRead();
        void refreshFeedbackHistory(true);
      }
      break;
    }
    case 'feedback-refresh-history': void refreshFeedbackHistory(true); break;
    case 'feedback-send-followup': void sendFeedbackFollowup(button.dataset.ticketId || ''); break;
    case 'feedback-preview-toggle': toggleFeedbackPreview(); break;
    case 'feedback-kind': {
      const kind = button.dataset.kind || '';
      if (feedbackKindValid(kind)) { state.feedbackKind = kind; invalidateFeedbackPreview(); renderFeedbackSheet(); if (state.feedbackPreviewOpen) void loadFeedbackPreview(); }
      break;
    }
    case 'feedback-submit': void submitFeedbackForm(); break;
    case 'feedback-export': void exportFeedbackBundle(); break;
    case 'feedback-copy-receipt': void copyFeedbackReceipt(); break;
    case 'open-release-link': try { await openExternalUrl(RELEASES_URL, 'Release 链接'); } catch (e) { toast(e.message); } break;
    case 'open-companion-download': try { await openExternalUrl(`${PROJECT_URL}/releases/latest`, '伴侣 App 下载'); } catch (e) { toast(e.message); } break;
    case 'install-companion-app': void installCompanionApp(); break;
    case 'dismiss-companion-guide':
      if (state.companionUpdateAvailable) {
        state.companionUpdateDismissedVersion = state.companionBundledVersion;
        try { localStorage.setItem(COMPANION_UPDATE_DISMISSED_KEY, String(state.companionBundledVersion || '')); } catch { /* ignore */ }
      } else {
        state.companionGuideDismissed = true;
        try { localStorage.setItem(COMPANION_DISMISSED_KEY, '1'); } catch { /* ignore */ }
      }
      render();
      break;
    case 'open-support-link': try { await openExternalUrl(SUPPORT_URL, '支持项目链接'); } catch (e) { toast(e.message); } break;
    case 'check-module-update': void checkModuleUpdate(); break;
    case 'self-check': void runSelfCheck(); break;
    case 'diagnose': startDiagnosis().catch(e => toast(e.message)); break;
    case 'observe-start': startObservation().catch(e => toast(e.message)); break;
    case 'observe-retry': {
      if (!state.observation?.id) { toast('没有可读取的观察结果'); break; }
      try { await loadObservationResult(state.observation.id); render(); toast(`读取完成，记录 ${fmt(state.observationDomains.length)} 个域名`); }
      catch (e) { state.observationError = `${e.message} 结果会在设备上短暂保留，可重试读取。`; render(); }
      break;
    }
    case 'observe-select-all': state.selectedObservationDomains = [...new Set([...selectedObservationDomains(), ...filteredObservationDomains().map(item => item.domain).filter(validObservedDomain)])]; renderObservationSelection(); break;
    case 'observe-select-reverse': {
      const candidates = reverseCandidateDomains();
      if (!candidates.length) { toast('当前观察会话没有可排查的已拦截域名'); break; }
      state.selectedObservationDomains = candidates;
      renderObservationSelection();
      toast(`已选择 ${candidates.length} 个已拦截候选，点击「AI 误杀排查」确认发送`);
      break;
    }
    case 'observe-select-visible': {
      const start = state.observationPage * OBSERVATION_PAGE_SIZE;
      const visible = filteredObservationDomains().slice(start, start + OBSERVATION_PAGE_SIZE).map(item => item.domain).filter(validObservedDomain);
      const selected = selectedObservationDomains();
      const allSelected = visible.length > 0 && visible.every(domain => selected.includes(domain));
      state.selectedObservationDomains = allSelected ? selected.filter(domain => !visible.includes(domain)) : [...new Set([...selected, ...visible])];
      renderObservationSelection();
      break;
    }
    case 'observe-clear-selection': state.selectedObservationDomains = []; renderObservationSelection(); break;
    case 'observe-copy-domains':
      try { await copyText(selectedObservationDomains().join('\n')); toast('已复制所选域名'); } catch (e) { toast(e.message); }
      break;
    case 'observe-export':
      try { const path = await exportObservedDomains(); toast(path ? `已导出到：${path}` : '已导出所选域名 TXT'); } catch (e) { toast(e.message); }
      break;
    case 'observe-copy-ai':
      try { await copyText(observationAIPrompt()); toast('已复制 AI 分析模板和所选域名'); } catch (e) { toast(e.message); }
      break;
    case 'observe-import-personal':
    case 'observe-allow-personal': {
      const isAllow = button.dataset.action === 'observe-allow-personal';
      const chosen = selectedObservationDomains();
      try { await ensurePersonalListsReady(); } catch (error) { toast(error.message); break; }
      const preview = preparePersonalImport(isAllow ? { blacklist: [], whitelist: chosen } : { blacklist: chosen, whitelist: [] });
      const domains = isAllow ? preview.lists.whitelist : preview.lists.blacklist;
      const skipped = preview.skipped;
      const label = isAllow ? '放行' : '拦截';
      if (!domains.length) { toast('所选域名已存在于个人名单或与现有规则重叠，无需重复导入'); break; }
      confirm(
        `加入个人${label}名单？`,
        `预览：新增 ${domains.length} 个${label}域名，跳过现有黑白名单重复或重叠项 ${skipped} 个。加入后会${label}该域名及其子域名，保存后自动应用，无需更新订阅。`,
        '确认导入',
        async () => {
          const lists = isAllow ? { blacklist: [], whitelist: domains } : { blacklist: domains, whitelist: [] };
          try { await importPersonalLists(lists, `已加入个人${label}名单，共 ${domains.length} 个域名`); }
          catch (error) { toast(error.message || '导入失败'); }
        },
      );
      break;
    }
    case 'observe-add':
    case 'observe-allow': {
      const domain = button.dataset.domain;
      if (!validObservedDomain(domain)) { toast('域名格式无效'); break; }
      const kind = button.dataset.action === 'observe-allow' ? 'whitelist' : 'blacklist';
      const label = kind === 'whitelist' ? '放行' : '拦截';
      confirm(`加入个人${kind === 'whitelist' ? '白' : '黑'}名单？`, `加入后会${label} ${domain} 及其子域名。保存后自动应用个人名单，无需更新订阅。`, `确认${label}`, async () => {
        try { await savePersonalDomain(`add-${kind}`, domain, kind); }
        catch (error) { toast(error.message || '加入失败'); }
      });
      break;
    }
    case 'dns-settings':
      if (state.dnsOpen) { closeSettingsPanels(['dnsOpen']); render(true); break; }
      closeOtherSettingsPanels('dnsOpen');
      state.dnsOpen = true;
      $('[data-action="dns-settings"]')?.setAttribute('aria-expanded', 'true');
      renderDNSSettings();
      await loadDNS();
      if (state.dnsOpen) $('#dns-settings-panel')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      break;
    case 'trusted-wifi-open':
      if (state.trustedWifiOpen) { closeTrustedWifiPanel(); break; }
      closeOtherSettingsPanels('trustedWifiOpen');
      state.trustedWifiOpen = true; pageFragments.delete('manage'); render(true);
      await loadTrustedWifi(true);
      if (state.trustedWifiOpen) $('#trusted-wifi-panel')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      break;
    case 'trusted-wifi-close': closeTrustedWifiPanel(); break;
    case 'trusted-wifi-add': await addTrustedWifiFromInput(); break;
    case 'trusted-wifi-add-current': await addCurrentTrustedWifi(); break;
    case 'trusted-wifi-remove': await removeTrustedWifi(button.dataset.ssid); break;
    case 'dns-close': closeSettingsPanels(['dnsOpen']); renderDNSSettings(); break;
    case 'dns-policy-open':
      if (state.dnsPolicyOpen) { closeSettingsPanels(['dnsPolicyOpen']); render(true); break; }
      closeOtherSettingsPanels('dnsPolicyOpen');
      state.dnsPolicyOpen = true; pageFragments.delete('manage'); render(true);
      await loadDNSPolicy();
      if (state.dnsPolicyOpen) $('#dns-policy-panel')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      break;
    case 'dns-policy-close': closeSettingsPanels(['dnsPolicyOpen']); render(true); break;
    case 'backup-open':
      if (state.backupOpen) { state.backupOpen = false; pageFragments.delete('manage'); render(true); break; }
      closeOtherSettingsPanels('backupOpen');
      state.backupOpen = true; pageFragments.delete('manage'); render(true);
      $('#backup-panel')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      break;
    case 'backup-close': state.backupOpen = false; pageFragments.delete('manage'); render(true); break;
    case 'observe-open': state.observationOpen = true; pageFragments.delete('lists'); render(true); $('#domain-observation')?.scrollIntoView?.({ behavior: 'smooth', block: 'start' }); break;
    case 'observe-close': state.observationOpen = false; pageFragments.delete('lists'); render(true); break;
    case 'list-tab': state.listTab = button.dataset.kind === 'whitelist' ? 'whitelist' : 'blacklist'; state.listPage[state.listTab] = 0; pageFragments.delete('lists'); render(true); break;
    case 'dns-policy-reload': state.dnsPolicyMessage = ''; await loadDNSPolicy(); break;
    case 'dns-cache-clear': clearDNSCache().catch(e => toast(e.message || String(e))); break;
    case 'dns-reload': state.dnsMessage = ''; await loadDNS(); break;
    case 'dns-preset': fillDNSPreset(button.dataset.preset); break;
    case 'dns-test': await testDNS(); break;
    case 'dns-restore': await saveDNS(true); break;
    case 'update': perform('--update'); break;
    case 'restart': confirm('重启 DNS 核心', '会重启本模块的 AdBlockPro DNS 服务，可能短暂中断 DNS 解析。', '重启', () => perform('--restart')); break;
    case 'backup-export': perform('--backup-export'); break;
    case 'backup-restore': {
      const filename = $('#backup-filename')?.value.trim() || '';
      if (!/^AdBlock-Pro-config-\d{8}-\d{6}(?:-\d{1,10})?\.tar\.gz$/.test(filename)) { toast('请输入 Download/AdBlock Pro 中格式为 AdBlock-Pro-config-YYYYMMDD-HHMMSS[-PID].tar.gz 的文件名；PID 为可选的 1–10 位数字'); break; }
      confirm('恢复完整备份？', `将用 Download/AdBlock Pro/${filename} 替换当前完整配置，包括账号和密钥。只恢复可信来源的文件。`, '恢复备份', () => perform('--backup-restore', filename), true); break;
    }
    case 'restore-defaults': confirm('恢复默认设置？', '这会按当前安装包恢复模块默认状态：清除自定义订阅和名称、个人黑白名单、应用排除名单、AI 密钥、AdBlockPro DNS 账号与设置（后台会重新生成随机管理员密码）、规则缓存、共享同步状态、观察结果、日志和历史；过滤及自动运行恢复默认开启，DNS 接管恢复为 IPv4 默认开启，IPv6 仍关闭。请先手动导出备份；此操作不会自动备份。恢复完成后会重启 DNS 核心。', '恢复默认设置', () => perform('--factory-reset'), true); break;
    case 'disable-takeover': confirm('紧急解除 DNS 接管', '只会移除本模块创建的 DNS 重定向规则，AdBlockPro DNS 服务会继续运行。', '解除接管', () => perform('--takeover', 'off'), true); break;
    case 'rollback': { const key = $('#history-select')?.value; if (!key) { toast('请先选择一个历史版本'); break; } confirm('恢复历史规则', '将替换当前规则来源和缓存。恢复后会重启 DNS 核心。', '恢复', () => perform('--rollback-history', key)); break; }
    case 'top-blocked-open': openTopBlockedModal(); break;
    case 'top-blocked-copy': {
      const domain = button.dataset.domain || '';
      if (domain) { copyText(domain).then(() => toast('已复制域名')).catch(() => toast('复制失败')); }
      break;
    }
    case 'top-blocked-allow': {
      const domain = button.dataset.domain || '';
      if (!domain) break;
      $('#modal')?.close?.();
      await savePersonalDomain('add-whitelist', domain, 'whitelist');
      break;
    }
    case 'sub-custom-kind': {
      state.customSourceKind = button.dataset.kind === 'rewrite' ? 'rewrite' : 'block';
      const addHost = $('#subscription-add-host');
      if (addHost) {
        const prevName = $('#source-form input[name="name"]')?.value || '';
        const prevUrl = $('#source-form input[name="url"]')?.value || '';
        addHost.innerHTML = subscriptionAddMarkup();
        const nameInput = $('#source-form input[name="name"]');
        const urlInput = $('#source-form input[name="url"]');
        if (nameInput && prevName) nameInput.value = prevName;
        if (urlInput && prevUrl) urlInput.value = prevUrl;
      }
      break;
    }
    case 'sub-add-menu-toggle': {
      state.subscriptionAddMode = state.subscriptionAddMode ? '' : 'catalog';
      if (state.subscriptionAddMode && state.rulesMoreTool) { state.rulesMoreTool = ''; updateRulesMorePanel(); }
      updateSourcesView();
      if (state.subscriptionAddMode === 'catalog') void openRuleCatalog();
      break;
    }
    case 'sub-add-mode': {
      state.subscriptionAddMode = button.dataset.mode || '';
      updateSourcesView();
      if (state.subscriptionAddMode === 'catalog') void openRuleCatalog();
      break;
    }
    case 'catalog-refresh': await loadRuleCatalog(true); break;
    case 'catalog-open-shared': {
      state.rulesView = 'shared';
      state.subscriptionAddMode = '';
      navigate('lists');
      loadSharedRules();
      break;
    }
    case 'catalog-add': {
      const id = button.dataset.catalogId;
      const item = (state.catalog?.items || []).find(entry => entry.id === id);
      if (!item || item.special === 'shared') break;
      if (buildUnifiedSubscriptions().knownUrls.has(item.url)) { toast('该订阅已在列表中'); break; }
      await withButtonPending(button, async () => {
        try {
          await runConfig('add-source', item.url, item.name);
          invalidateSources();
          await loadSources();
          toast('已添加到订阅列表；点击「全部更新」后生效');
        } catch (e) { toast(e.message); }
      });
      break;
    }
    case 'pending-cancel': {
      const url = button.dataset.url || '';
      if (!url) break;
      await withButtonPending(button, async () => {
        try {
          await runConfig('set-source', url, 'off');
          invalidateSources();
          await loadSources();
          toast('已取消待添加订阅');
        } catch (e) { toast(e.message); }
      });
      break;
    }
    case 'pending-remove-retry': {
      const key = button.dataset.subKey || '';
      const item = buildUnifiedSubscriptions().items.find(entry => entry.key === key);
      if (!item || !item.sourceUrl) break;
      await withButtonPending(button, async () => {
        try {
          await runConfig('subscription-cleanup', item.sourceUrl);
          await Promise.allSettled([refreshStatus(true, true), (invalidateSources(), loadSources())]);
          toast('已清理残留订阅记录');
        } catch (e) {
          invalidateSources();
          await Promise.allSettled([refreshStatus(true, true), loadSources()]);
          const queued = item.sourceUrl && state.pendingSourceRemoves.includes(item.sourceUrl);
          toast(queued ? `${e.message || '移除失败'}（已登记为待清理，可点「重试清理」或下次更新自动移除）` : (e.message || '移除失败'));
        }
      });
      break;
    }
    case 'rules-tool-open': {
      const tool = button.dataset.tool || '';
      state.rulesMoreTool = state.rulesMoreTool === tool ? '' : tool;
      if (state.rulesMoreTool && state.subscriptionAddMode) { state.subscriptionAddMode = ''; updateSourcesView(); }
      const more = button.closest('details.rules-more-menu');
      if (more) more.open = false;
      updateRulesMorePanel();
      break;
    }
    case 'rules-tool-close': state.rulesMoreTool = ''; updateRulesMorePanel(); break;
    case 'rules-open-autoupdate': {
      const more = button.closest('details.rules-more-menu');
      if (more) more.open = false;
      navigate('manage');
      break;
    }
    case 'sub-manage-toggle': {
      const key = button.dataset.subKey || '';
      if (!key) break;
      state.subscriptionManageKey = state.subscriptionManageKey === key ? '' : key;
      if (state.subscriptionManageKey !== key) {
        state.subscriptionDetailKey = '';
        state.subscriptionRenameKey = '';
        state.subscriptionEditKey = '';
      }
      updateExternalSubscriptionsView();
      break;
    }
    case 'sub-detail-toggle': {
      const key = button.dataset.subKey || '';
      state.subscriptionDetailKey = state.subscriptionDetailKey === key ? '' : key;
      updateExternalSubscriptionsView();
      break;
    }
    case 'sub-copy-url': {
      try { await copyText(button.dataset.url || ''); toast('原始地址已复制'); }
      catch (e) { toast(e.message || '复制失败'); }
      break;
    }
    case 'subscription-rename-open': {
      const key = button.dataset.subKey || `${button.dataset.list}:${button.dataset.url}`;
      const item = buildUnifiedSubscriptions().items.find(entry => entry.key === key);
      if (!item) break;
      openFormDialog(
        '重命名订阅',
        `当前名称：${item.name}`,
        'subscription-rename-form',
        item.key,
        `<input class="field" name="name" maxlength="64" value="${esc(item.name)}" aria-label="订阅名称" required>`,
        '保存'
      );
      break;
    }
    case 'subscription-edit-open': {
      const key = button.dataset.subKey || '';
      const item = buildUnifiedSubscriptions().items.find(entry => entry.key === key);
      if (!item || !item.sourceUrl) break;
      openFormDialog(
        '修改订阅链接',
        `修改「${item.name}」的 HTTPS 订阅地址，保存后点击「全部更新」生效。`,
        'subscription-edit-form',
        item.key,
        `<textarea class="field dialog-url-field" name="url" rows="3" aria-label="订阅 HTTPS 地址" placeholder="https://example.com/rules.txt" autocapitalize="none" spellcheck="false" required>${esc(item.pendingReplaceTo || item.rawAddress)}</textarea>`,
        '保存链接'
      );
      break;
    }
    case 'subscription-remove': {
      const key = button.dataset.subKey || `agh:${button.dataset.list}:${button.dataset.url}`;
      const item = buildUnifiedSubscriptions().items.find(entry => entry.key === key);
      if (!item) break;
      const detail = item.registered
        ? (item.sourceUrl ? '会立即从 AdBlockPro DNS 和模块订阅列表中删除，自动更新不会再恢复。' : '会立即从 AdBlockPro DNS 移除该外部订阅。')
        : '将取消该待更新订阅并从模块目录移除。';
      confirm(`删除订阅「${item.name}」？`, detail, '删除订阅', async () => {
        try {
          if (item.registered) {
            if (item.sourceUrl) await runConfig('subscription-remove', item.url, item.list, item.sourceUrl);
            else await runConfig('subscription-remove', item.url, item.list);
          } else if (item.sourceUrl) {
            await runConfig('remove-source', item.sourceUrl);
          }
          if (state.subscriptionManageKey === key) state.subscriptionManageKey = '';
          if (state.subscriptionDetailKey === key) state.subscriptionDetailKey = '';
          if (state.subscriptionRenameKey === key) state.subscriptionRenameKey = '';
          if (state.subscriptionEditKey === key) state.subscriptionEditKey = '';
          await refreshStatus(true, true);
          invalidateSources();
          await loadSources();
          toast('订阅已删除');
        } catch (e) {
          invalidateSources();
          await Promise.allSettled([refreshStatus(true, true), loadSources()]);
          const queued = item.sourceUrl && state.pendingSourceRemoves.includes(item.sourceUrl);
          toast(queued ? `${e.message || '移除失败'}（已登记为待清理，可点「重试清理」或下次更新自动移除）` : (e.message || '移除失败'));
        }
      });
      break;
    }
    case 'list-delete': { const kind = button.dataset.kind, domain = button.dataset.domain; try { await savePersonalDomain(`remove-${kind}`, domain, kind); } catch (e) { toast(e.message); } break; }
    case 'logs-copy-output': {
      const details = button.closest('.log-command-details');
      if (button.hidden || details.dataset.loaded !== 'true') break;
      const output = $('.log-command-output', details);
      try { await copyText(output.textContent); toast('命令输出已复制'); }
      catch (e) { toast(e.message); }
      break;
    }
    case 'job-retry': retryPendingJob(); break;
    case 'job-abandon': confirm('放弃等待后台任务？', '界面将立即解锁，但原任务可能仍在设备上运行；请稍后到运行日志确认最终结果。', '放弃等待并解锁', () => { forceAbandonPendingJob(); }); break;
    case 'logs-refresh': loadLogs(true).then(() => toast('日志已刷新')).catch(e => toast(e.message)); break;
    case 'logs-copy': try { await copyRecentLogs(); } catch (e) { toast(e.message || '复制日志失败'); } break;
    case 'logs-clear': confirm('清空操作日志？', '只删除本模块的操作记录，不会影响规则历史或当前过滤配置。', '清空日志', async () => { try { const r = await exec(`${JOB} clear`); if (Number(r.errno)) throw new Error(textOf(r)); logsGeneration += 1; state.logsLoadedAt = 0; lastLogsStdout = null; await loadLogs(true); toast('操作日志已清空'); } catch (e) { toast(e.message); } }); break;
    case 'logs-export': exportLogs().catch(e => toast(e.message || '日志导出失败')); break;
    case 'logs-page': state.logPage = Number(button.dataset.page); renderLogList(); break;
    case 'list-page': { const kind = button.dataset.kind; state.listPage[kind] = Math.max(0, Number(button.dataset.page) || 0); renderListResults(kind); break; }
    case 'observe-page': state.observationPage = Number(button.dataset.page); $('#observation-list').innerHTML = observationRows(); renderObservationSelection(); break;
  }
});


document.addEventListener('change', async event => {
  const input = event.target;
  if (input.matches('.switch input')) {
    haptic('tick');
    const sw = input.closest?.('.switch');
    if (sw?.classList) {
      sw.classList.add('is-toggling');
      setTimeout(() => sw.classList.remove('is-toggling'), 260);
    }
  }
  if (input.matches('#observation-filter')) { state.observationFilter = input.value === 'blocked' || input.value === 'allowed' ? input.value : 'all'; state.observationPage = 0; $('#observation-list').innerHTML = observationRows(); renderObservationSelection(); return; }
  if (input.matches('#ai-provider-preset')) {
    const providers = {
      deepseek: ['https://api.deepseek.com/chat/completions', 'deepseek-flash'],
      siliconflow: ['https://api.siliconflow.cn/v1/chat/completions', ''],
      openrouter: ['https://openrouter.ai/api/v1/chat/completions', ''],
      openai: ['https://api.openai.com/v1/chat/completions', ''],
      ollama: ['http://127.0.0.1:11434/v1/chat/completions', ''],
    };
    const preset = Object.prototype.hasOwnProperty.call(providers, input.value) ? providers[input.value] : null;
    const form = $('#ai-config-form');
    if (preset && form && !state.aiBusy) {
      if (form.elements.endpoint.value !== preset[0]) form.elements.key.value = '';
      form.elements.endpoint.value = preset[0];
      form.elements.model.value = preset[1];
    }
    return;
  }
  if (input.matches('[data-policy-field]')) {
    if (!state.dnsPolicyDraft || state.busy || state.dnsPolicyBusy) { renderDNSPolicy(); return; }
    const field = input.dataset.policyField;
    const allowed = field === 'block_mode'
      ? ['ip', 'nxdomain', 'refused']
      : field === 'aaaa_policy'
        ? ['off', 'ipv4_preferred', 'nodata_all']
        : null;
    if (!allowed || !allowed.includes(input.value)) { renderDNSPolicy(); return; }
    const previous = state.dnsPolicyDraft[field];
    state.dnsPolicyDraft[field] = input.value;
    try { await submitDNSPolicy(); toast('DNS 引擎策略已提交，正在重启解析服务'); }
    catch (error) { state.dnsPolicyDraft[field] = previous; renderDNSPolicy(); toast(error.message || 'DNS 引擎策略保存失败'); }
    return;
  }
  if (input.matches('[data-ipv6-mode]')) {
    if (state.busy || state.dnsPolicyBusy) { renderDNSPolicy(); return; }
    const next = input.value;
    if (!['off', 'redirect', 'block'].includes(next)) { renderDNSPolicy(); return; }
    input.disabled = true;
    try {
      await runConfig('ipv6-dns', next);
      await refreshStatus(true, true);
      toast('IPv6 DNS 接管模式已保存');
    } catch (error) {
      await refreshStatus(true, true);
      toast(error.message || 'IPv6 DNS 设置失败');
    } finally {
      input.disabled = false;
      renderDNSPolicy();
    }
    return;
  }
  if (input.matches('[data-app-filter]')) { await setAppFilter(input.dataset.appFilter, input.checked); return; }
  if (input.matches('[data-tproxy-toggle]')) { await setPerAppTproxy(input.checked); return; }
  if (input.matches('[data-ai-domain]')) {
    const domain = input.dataset.aiDomain;
    state.aiSelected = input.checked ? [...new Set([...selectedAIResults(), domain])] : selectedAIResults().filter(d => d !== domain);
    state.aiSelected = selectedAIResults(); renderAI(); return;
  }
  if (input.matches('[data-observation-domain]')) {
    const domain = input.dataset.observationDomain;
    const selected = selectedObservationDomains();
    state.selectedObservationDomains = input.checked ? [...new Set([...selected, domain])] : selected.filter(item => item !== domain);
    renderObservationSelection();
    return;
  }
  if (input.matches('#personal-rules-file')) {
    try { if (!state.busy) await importPersonalFile(input.files?.[0]); } catch (error) { toast(error.message); }
    finally { input.value = ''; }
    return;
  }
  if (input.matches('[data-sub-toggle]')) {
    const key = input.dataset.subToggle;
    const item = buildUnifiedSubscriptions().items.find(entry => entry.key === key);
    if (!item || !item.registered || state.busy) { input.checked = Boolean(item?.enabled); return; }
    const nextEnabled = input.checked;
    input.disabled = true;
    input.closest('.switch')?.classList.add('is-pending');
    try {
      if (item.sourceUrl) await runConfig('subscription-set', item.url, item.list, 'enabled', nextEnabled ? 'true' : 'false', item.sourceUrl);
      else await runConfig('subscription-set', item.url, item.list, 'enabled', nextEnabled ? 'true' : 'false');
      await refreshStatus(true, true);
      if (item.sourceUrl) { invalidateSources(); await loadSources(); }
      toast(nextEnabled ? '订阅已启用' : '订阅已停用');
    } catch (e) {
      input.checked = !nextEnabled;
      await refreshStatus(true, true);
      if (item.sourceUrl) invalidateSources();
      toast(e.message);
    } finally {
      input.closest('.switch')?.classList.remove('is-pending');
      if (state.busy) input.dataset.jobDisabled = '1';
      else input.disabled = false;
    }
    return;
  }
  if (input.matches('#observe-duration')) { state.observeDuration = input.value; return; }
  if (input.matches('#observe-sni')) {
    if (state.status?.sni_supported !== '1') { input.checked = false; return; }
    state.sniObserveChecked = input.checked; return;
  }
  if (!input.matches('[data-toggle]') || state.busy) return;
  const key = input.dataset.toggle;
  if (key === 'status-notification') {
    // Handled by the native host, not the module config: no busy state, and the
    // returned value is the real state (false while a permission dialog waits).
    const want = input.checked;
    let enabled = want;
    try { enabled = Boolean(window.ksu?.setStatusNotificationEnabled?.(want)); }
    catch { toast('通知设置失败'); }
    input.checked = enabled;
    toast(enabled ? '通知栏状态卡片已开启' : want ? '需要通知权限：请在系统弹窗中允许' : '通知栏状态卡片已关闭');
    return;
  }
  const value = key === 'policy-aaaa' ? (input.checked ? 'nodata_all' : 'off') : (input.checked ? 'on' : 'off');
  if (key.startsWith('policy-')) {
    const field = { 'policy-optimistic': 'optimistic_cache', 'policy-block-dot': 'block_dot_853', 'policy-canary': 'block_doh_canary', 'policy-aaaa': 'aaaa_policy', 'policy-block-doh': 'block_doh' }[key];
    if (!field || !state.dnsPolicyDraft || !state.dnsPolicyInfo?.available) { input.checked = !input.checked; return; }
    const previous = state.dnsPolicyDraft[field];
    state.dnsPolicyDraft[field] = value;
    input.disabled = true;
    try {
      input.closest('.switch')?.classList.add('is-pending');
      await submitDNSPolicy();
      toast('DNS 引擎策略已提交，正在重启解析服务');
    } catch (error) {
      state.dnsPolicyDraft[field] = previous;
      input.checked = field === 'aaaa_policy' ? previous === 'nodata_all' : previous === 'on';
      renderDNSPolicy();
      toast(error.message || 'DNS 引擎策略保存失败');
    } finally {
      input.closest('.switch')?.classList.remove('is-pending');
      if (!state.busy) input.disabled = false;
    }
    return;
  }
  input.disabled = true;
  try {
    input.closest('.switch')?.classList.add('is-pending');
    if (key === 'filtering') await startJob('--filtering', value);
    else if (key === 'takeover') await startJob('--takeover', value);
    else {
      await runConfig(key, value);
      await refreshStatus(true, true);
    }
    toast(key === 'filtering' || key === 'takeover' ? '操作已提交，完成状态会自动刷新' : '设置已保存');
  } catch (error) {
    await refreshStatus(true, true);
    toast(error.message || '设置失败');
  } finally {
    input.closest('.switch')?.classList.remove('is-pending');
    // A running background job owns this disabled input until setBusy(false).
    if (state.busy) input.dataset.jobDisabled = '1';
    else { input.disabled = false; syncStatusView(); }
  }
});

document.addEventListener('submit', async event => {
  if (state.busy) { event.preventDefault(); return; }
  const form = event.target;
  if (form.id === 'dns-settings-form') { event.preventDefault(); await saveDNS(); return; }
  if (form.id === 'ai-config-form') {
    event.preventDefault(); if (!state.aiBusy) { try { await saveAIConfig(form); } catch (e) { toast(e.message); } }
  } else if (form.id === 'source-form') {
    event.preventDefault(); const data = new FormData(form); const name = data.get('name')?.toString().trim(); const url = data.get('url')?.toString().trim(); const kind = data.get('kind')?.toString().trim() === 'rewrite' ? 'rewrite' : 'block';
    if (buildUnifiedSubscriptions().knownUrls.has(url)) { toast('该订阅地址已在列表中，请勿重复添加'); return; }
    try { await (kind === 'rewrite' ? runConfig('add-source', url, name, 'rewrite') : runConfig('add-source', url, name)); invalidateSources(); await loadSources(); form.reset(); state.subscriptionAddMode = ''; updateSourcesView(); toast('已添加到订阅列表；点击「全部更新」后生效'); } catch (e) { toast(e.message); }
  } else if (form.matches('.subscription-rename-form')) {
    event.preventDefault(); const key = form.dataset.subKey || `${form.dataset.list}:${form.dataset.url}`; const name = new FormData(form).get('name')?.toString().trim();
    const item = buildUnifiedSubscriptions().items.find(entry => entry.key === key);
    if (!item || !name) return;
    const submit = $('button[type="submit"]', form);
    if (submit) submit.disabled = true;
    try {
      if (item.registered) {
        if (item.sourceUrl) await runConfig('subscription-set', item.url, item.list, 'name', name, item.sourceUrl);
        else await runConfig('subscription-set', item.url, item.list, 'name', name);
      } else if (item.sourceUrl) {
        await runConfig('rename-source', item.sourceUrl, name);
      }
      $('#modal')?.close?.();
      await refreshStatus(true, true);
      invalidateSources();
      await loadSources();
      toast('订阅名称已保存');
    } catch (e) { await refreshStatus(true, true); toast(e.message); }
    finally { if (submit) submit.disabled = false; }
  } else if (form.matches('.subscription-edit-form')) {
    event.preventDefault(); const key = form.dataset.subKey || ''; const newUrl = new FormData(form).get('url')?.toString().trim();
    const item = buildUnifiedSubscriptions().items.find(entry => entry.key === key);
    if (!item || !item.sourceUrl || !newUrl) return;
    if (!/^https:\/\/[^\s]+$/.test(newUrl)) { toast('请输入有效的 HTTPS 订阅地址（不含空格或换行）'); return; }
    const currentTarget = item.pendingReplaceTo || item.sourceUrl;
    if (currentTarget === newUrl) { $('#modal')?.close?.(); toast('订阅链接未变化'); return; }
    const submit = $('button[type="submit"]', form);
    if (submit) submit.disabled = true;
    try {
      await runConfig('edit-source', currentTarget, newUrl);
      $('#modal')?.close?.();
      invalidateSources();
      await loadSources();
      toast('订阅链接已保存；点击「全部更新」后生效');
    } catch (e) { toast(e.message); }
    finally { if (submit) submit.disabled = false; }
  } else if (form.matches('.domain-form')) {
    event.preventDefault(); const kind = form.dataset.kind, domain = new FormData(form).get('domain')?.toString().trim();
    if (kind === 'whitelist' && domain) {
      const cleanPkg = domain.replace(/^\.+|\.+$/g, '');
      if (/^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*){2,}$/.test(cleanPkg) && (!Array.isArray(state.apps) || !state.apps.length) && typeof loadApplications === 'function') {
        await loadApplications().catch(() => {});
      }
      const matchedApp = findInstalledAppByPackageInput(cleanPkg);
      if (matchedApp) {
        confirm('包名需添加到分应用排除', `「${matchedApp.label || matchedApp.packageName}」（${matchedApp.packageName}）是已安装应用包名，写入域名放行名单不会生效。是否转到「分应用排除」并搜索该应用？`, '前往分应用排除', () => {
          closeOtherSettingsPanels('appFilterOpen');
          state.page = 'manage';
          state.appFilterOpen = true;
          state.appFilterQuery = matchedApp.packageName;
          state.appFilterPage = 0;
          pageFragments.delete('manage');
          render(true);
          void Promise.allSettled([loadAppFilter(), loadApplications()]);
        });
        return;
      }
    }
    try { await savePersonalDomain(`add-${kind}`, domain, kind); form.reset(); } catch (e) { toast(e.message); }
  } else if (form.id === 'domain-form') {
    event.preventDefault(); await checkDomain(new FormData(form).get('domain'));
  }
});
document.addEventListener('input', event => {
  if (event.target.matches('#trusted-wifi-input')) { state.trustedWifiInput = event.target.value; return; }
  if (event.target.matches('#observation-search')) { state.observationSearch = event.target.value; state.observationPage = 0; $('#observation-list').innerHTML = observationRows(); renderObservationSelection(); }
  if (event.target.matches('#app-filter-search')) { state.appFilterQuery = event.target.value; state.appFilterPage = 0; renderAppFilterResults(); }
  if (event.target.matches('[data-dns-field]') && state.dnsDraft && !state.dnsLoading && !state.dnsBusy && !state.busy) {
    const key = event.target.dataset.dnsField;
    if (['upstream_dns','bootstrap_dns','fallback_dns','upstream_mode'].includes(key)) {
      state.dnsDraft[key] = key === 'upstream_mode' ? event.target.value : event.target.value.split(/\r?\n/).map(s => s.trim()).filter(Boolean);
      state.dnsResults = []; state.dnsMessage = ''; state.dnsError = '';
      const feedback = $('#dns-feedback'); if (feedback) feedback.innerHTML = dnsFeedbackMarkup();
    }
  }
  if (event.target.matches('#check-domain')) state.domainCheckInput = event.target.value;
  if (event.target.matches('#log-search')) filterLogs();
  if (event.target.matches('.list-search')) filterLists(event.target);
  if (event.target.matches('#shared-search')) { state.sharedSearch = event.target.value; state.sharedPage = 0; renderSharedResults(); }
  if (event.target.matches('#observe-app')) { state.appQuery = event.target.value; resolveApplication(); updateApplicationResults(); void loadApplications(); }
  if (event.target.matches('#feedback-text')) {
    state.feedbackText = event.target.value;
    const counter = $('#feedback-counter');
    if (counter) counter.textContent = `${String(event.target.value ?? '').length} / 2000`;
    invalidateFeedbackPreview();
  }
  if (event.target.matches('#feedback-contact')) { state.feedbackContact = event.target.value; invalidateFeedbackPreview(); }
  if (event.target.matches('#feedback-diag')) { state.feedbackIncludeDiag = event.target.checked; invalidateFeedbackPreview(); }
  if (event.target.matches('[data-feedback-followup]')) {
    const id = event.target.dataset.feedbackFollowup || '';
    if (id) state.feedbackFollowupDrafts = { ...(state.feedbackFollowupDrafts || {}), [id]: event.target.value };
  }
});
document.addEventListener('toggle', async event => {
  const details = event.target;
  if (details.open && details.classList) {
    details.classList.remove('details-opening');
    void details.offsetWidth;
    details.classList.add('details-opening');
    setTimeout(() => details.classList.remove('details-opening'), 220);
  }
  if (details.matches('#backup-disclosure')) { state.backupDisclosureOpen = details.open; return; }
  if (details.matches('#rule-directory')) { state.sourceDirectoryOpen = details.open; return; }
  if (details.matches('#observe-results')) { state.observationResultsOpen = details.open; return; }
  if (details.matches('.paste-import')) { state.personalImportOpen = details.open; return; }
  if (!details.matches('.log-command-details') || !details.open || details.dataset.loaded === 'true' || details.dataset.loading === 'true') return;
  details.dataset.loading = 'true';
  const output = $('.log-command-output', details);
  output.textContent = '正在读取命令输出…';
  try {
    const result = await exec(`${JOB} detail ${details.dataset.logId}`);
    if (Number(result.errno)) throw new Error(textOf(result));
    output.textContent = result.stdout || '该操作没有额外输出';
    details.dataset.loaded = 'true';
    $('[data-action="logs-copy-output"]', details).hidden = !result.stdout;
  } catch (e) {
    output.textContent = `读取失败：${e.message}`;
  } finally {
    delete details.dataset.loading;
  }
}, true);

document.addEventListener('keydown', event => {
  if (activeSelect) {
    if (event.key === 'Escape') {
      const prev = activeSelect;
      closeSelectMenu();
      prev.focus?.();
      return;
    }
    if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) {
      const buttons = $$('[data-select-menu] [data-select-option]:not(:disabled)');
      if (buttons.length) {
        event.preventDefault();
        const cur = buttons.indexOf(document.activeElement);
        let next = 0;
        if (event.key === 'ArrowDown') next = cur >= 0 ? (cur + 1) % buttons.length : 0;
        else if (event.key === 'ArrowUp') next = cur >= 0 ? (cur - 1 + buttons.length) % buttons.length : buttons.length - 1;
        else if (event.key === 'End') next = buttons.length - 1;
        buttons[next]?.focus?.();
      }
      return;
    }
    if (event.key === 'Tab') { closeSelectMenu(); return; }
  }
  if (['Enter', ' ', 'ArrowDown', 'ArrowUp'].includes(event.key)) {
    const fieldSelect = event.target?.matches?.('select.field') ? event.target : null;
    if (fieldSelect && !fieldSelect.disabled && !state.busy) {
      event.preventDefault();
      openSelectMenu(fieldSelect);
      return;
    }
  }
  if ((event.key === 'Enter' || event.key === ' ') && event.target?.matches?.('[role="button"][data-action]')) {
    event.preventDefault();
    event.target.click?.();
    return;
  }
  if (!state.openAppearanceMenu) return;
  if (event.key === 'Escape') {
    const trigger = $(`[data-appearance-trigger="${state.openAppearanceMenu}"]`);
    closeAppearanceMenu();
    trigger?.focus?.();
    return;
  }
  if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) {
    const buttons = $$('[data-appearance-menu] [data-appearance-option]:not(:disabled)');
    if (buttons.length) {
      event.preventDefault();
      const cur = buttons.indexOf(document.activeElement);
      let next = 0;
      if (event.key === 'ArrowDown') next = cur >= 0 ? (cur + 1) % buttons.length : 0;
      else if (event.key === 'ArrowUp') next = cur >= 0 ? (cur - 1 + buttons.length) % buttons.length : buttons.length - 1;
      else if (event.key === 'End') next = buttons.length - 1;
      buttons[next]?.focus?.();
    }
    return;
  }
  if (event.key === 'Tab') closeAppearanceMenu();
});

document.addEventListener('close', event => {
  const modal = event.target;
  restoreToastToBody();
  syncModalOpenClass();
  if (!isTextInputElement(document.activeElement)) setKeyboardOpen(false);
  if (modal.id === 'feedback-sheet') {
    if (!modal.open) state.feedbackOpen = false;
    return;
  }
  if (modal.id !== 'modal' || modal.open) return;
  modal.callback = null;
  modal.replaceChildren();
}, true);

// Feedback #11: hide the bottom navigation while a text field is being edited
// so the fixed bar is not lifted above the soft keyboard. Dual-signal, Android 10
// WebView compatible: focus events primary, visualViewport as dismiss fallback.
const NON_TEXT_INPUT_TYPES = new Set(['checkbox', 'radio', 'button', 'submit', 'reset', 'range', 'color', 'file', 'hidden', 'image']);
function isTextInputElement(el) {
  if (!el || typeof el !== 'object') return false;
  const tag = typeof el.tagName === 'string' ? el.tagName.toLowerCase() : '';
  if (tag === 'textarea') return true;
  const editable = el.getAttribute?.('contenteditable');
  if (el.isContentEditable === true || (editable !== null && editable !== undefined && editable !== 'false')) return true;
  if (tag !== 'input') return false;
  const type = (el.getAttribute?.('type') || el.type || 'text').toLowerCase();
  return !NON_TEXT_INPUT_TYPES.has(type);
}
let keyboardBlurTimer = 0;
let keyboardSawViewportShrink = false;
function setKeyboardOpen(open) {
  const body = document.body;
  if (!body?.classList) return;
  body.classList.toggle('keyboard-open', Boolean(open));
  if (!open) keyboardSawViewportShrink = false;
}
function isVisualViewportFullHeight() {
  const viewportHeight = window.visualViewport?.height;
  const fullHeight = window.innerHeight || 0;
  if (!viewportHeight || !fullHeight) return false;
  return viewportHeight >= fullHeight - 2;
}
document.addEventListener('focusin', event => {
  if (!isTextInputElement(event.target)) return;
  if (keyboardBlurTimer) { clearTimeout(keyboardBlurTimer); keyboardBlurTimer = 0; }
  if (!document.body?.classList?.contains?.('keyboard-open')) keyboardSawViewportShrink = false;
  setKeyboardOpen(true);
});
document.addEventListener('focusout', () => {
  if (keyboardBlurTimer) clearTimeout(keyboardBlurTimer);
  keyboardBlurTimer = setTimeout(() => {
    keyboardBlurTimer = 0;
    if (!isTextInputElement(document.activeElement)) setKeyboardOpen(false);
  }, 120);
});
if (window.visualViewport) {
  window.visualViewport.addEventListener('resize', () => {
    const body = document.body;
    if (!body?.classList?.contains?.('keyboard-open')) return;
    const viewportHeight = window.visualViewport.height;
    const fullHeight = window.innerHeight || 0;
    if (!viewportHeight || !fullHeight) return;
    if (viewportHeight < fullHeight - 80) { keyboardSawViewportShrink = true; return; }
    if (keyboardSawViewportShrink && viewportHeight >= fullHeight - 2) setKeyboardOpen(false);
  });
}
document.addEventListener('visibilitychange', () => {
  if (document.hidden) return;
  const body = document.body;
  if (!body?.classList?.contains?.('keyboard-open')) return;
  if (isVisualViewportFullHeight()) setKeyboardOpen(false);
});

watchSystemTheme();
async function init() {
  render();
  if (typeof document !== 'undefined') {
    document.querySelector('#notice-modal')?.addEventListener?.('close', () => { state.noticeOpen = false; state.noticeIndex = 0; });
    document.querySelector('#feedback-sheet')?.addEventListener?.('cancel', event => {
      if (state.feedbackBusy || state.feedbackExportBusy || state.feedbackFollowupSending) event.preventDefault();
    });
    document.querySelector('#modal')?.addEventListener?.('cancel', event => {
      if (state.busy) event.preventDefault();
    });
  }
  const aiPending = localStorage.getItem(AI_PENDING_KEY);
  if (/^\d{1,20}$/.test(aiPending || '')) { state.aiOpen = true; void monitorAI(aiPending); }
  else localStorage.removeItem(AI_PENDING_KEY);
  await Promise.allSettled([refreshStatus(true), loadNotices(), detectCompanionApp()]);
  syncStatusView();
  if ((state.feedbackTickets || []).some(t => t.replyToken && t.issueState !== 'closed')) {
    setTimeout(() => {
      if (!state.busy && !document.hidden) void refreshFeedbackHistory(false);
    }, 2500);
  }
  const pending = localStorage.getItem('abp-pending-job');
  if (pending) {
    const [id, action] = pending.split(':');
    if (/^\d{1,20}$/.test(id) && ['--update','--sync-shared','--apply-personal','--pause','--resume','--rollback','--rollback-history','--filtering','--takeover','--set-per-app-tproxy','--restart','--factory-reset','--diagnose','--observe','--dns-save','--dns-restore','--dns-policy','--backup-export','--backup-restore','clear-app-cache'].includes(action)) {
      if (action === '--observe') {
        try { state.observation = JSON.parse(localStorage.getItem(OBSERVE_SESSION_KEY) || 'null'); } catch { state.observation = null; }
        if (!state.observation || state.observation.id !== id) state.observation = { id, startedAt: Date.now(), duration: 60, appLabel: '', active: true };
      }
      state.job = { id, action };
      if (action === '--update') { state.page = 'rules'; void loadSources(); }
      else if (action === '--observe') { void loadList('whitelist'); void loadList('blacklist'); }
      render(); setBusy(true); void monitorJob(id, action);
    } else localStorage.removeItem('abp-pending-job');
  }
}
init();
setInterval(() => { if (!state.busy && !document.hidden) void refreshStatus(true); }, 30000);
document.addEventListener('visibilitychange', () => {
  if (document.hidden || state.busy) return;
  statusRetryCount = 0;
  void refreshStatus(true);
  if (state.page === 'lists' && state.rulesView === 'local' && (state.appsLoaded || state.appQuery.trim())) void loadApplications(true);
});
window.addEventListener?.('resize', () => {
  if (activeSelect) closeSelectMenu();
  if (state.openAppearanceMenu) closeAppearanceMenu();
});
let subLongPressTimer = 0;
let subLongPressStart = null;
const clearSubLongPress = () => { clearTimeout(subLongPressTimer); subLongPressTimer = 0; subLongPressStart = null; };
document.addEventListener('pointerdown', event => {
  if (state.busy || state.page !== 'rules') return;
  const copy = event.target?.closest?.('.sub-copy');
  if (!copy || event.button > 0) return;
  const key = copy.dataset?.subKey;
  if (!key) return;
  clearSubLongPress();
  subLongPressStart = { x: event.clientX || 0, y: event.clientY || 0 };
  subLongPressTimer = setTimeout(() => {
    subLongPressTimer = 0;
    state.subscriptionManageKey = state.subscriptionManageKey === key ? '' : key;
    if (state.subscriptionManageKey !== key) { state.subscriptionDetailKey = ''; state.subscriptionRenameKey = ''; }
    updateExternalSubscriptionsView();
  }, 450);
});
document.addEventListener('pointermove', event => {
  if (!subLongPressTimer || !subLongPressStart) return;
  if (Math.hypot((event.clientX || 0) - subLongPressStart.x, (event.clientY || 0) - subLongPressStart.y) > 10) clearSubLongPress();
});
document.addEventListener('pointerup', clearSubLongPress);
document.addEventListener('pointercancel', clearSubLongPress);

// The standalone app watches the system Private DNS setting only while its page
// is in the foreground; other hosts never send this event.
window.addEventListener?.('abp:private-dns', event => {
  const detail = event?.detail;
  if (!detail || !state.status) return;
  const mode = detail.active ? (detail.server ? 'hostname' : 'opportunistic') : 'off';
  if (state.status.private_dns_mode === mode) return;
  state.status.private_dns_mode = mode;
  if (state.page === 'home') render();
});

// Android 13+ answers the POST_NOTIFICATIONS dialog after the toggle returned
// false; keep the switch in step with the grant result.
window.addEventListener?.('abp:status-notification', event => {
  const input = $('[data-toggle="status-notification"]');
  if (!input) return;
  const enabled = Boolean(event?.detail?.enabled);
  input.checked = enabled;
  if (enabled) toast('通知栏状态卡片已开启');
});

// Swipe the dialog's top edge down to dismiss it. The drag only transforms and
// fades the sheet; reduced-motion users still get the close gesture.
let sheetDrag = null;
const resetSheet = modal => {
  if (!modal?.style) return;
  modal.style.transition = '';
  modal.style.transform = '';
  modal.style.opacity = '';
};
document.addEventListener('pointerdown', event => {
  const modal = event.target?.closest?.('#modal, #feedback-sheet');
  if (!modal?.open || event.button > 0) return;
  if (modal.id === 'feedback-sheet' && (state.feedbackBusy || state.feedbackExportBusy || state.feedbackFollowupSending)) return;
  if (modal.id === 'modal' && state.busy) return;
  if ((modal.scrollTop || 0) > 4 || ($('.dialog-body', modal)?.scrollTop || 0) > 4) return;
  if (event.target?.closest?.('input, textarea, select, button, a, label, summary')) return;
  const rect = modal.getBoundingClientRect?.();
  if (!rect || (event.clientY || 0) - rect.top > 72) return;
  sheetDrag = { modal, id: event.pointerId, startY: event.clientY || 0, dy: 0 };
  if (modal.style) modal.style.transition = 'none';
});
document.addEventListener('pointermove', event => {
  if (!sheetDrag || event.pointerId !== sheetDrag.id) return;
  sheetDrag.dy = Math.max(0, (event.clientY || 0) - sheetDrag.startY);
  if (prefersReducedMotion() || !sheetDrag.modal.style) return;
  sheetDrag.modal.style.transform = `translateY(${sheetDrag.dy}px)`;
  sheetDrag.modal.style.opacity = String(Math.max(0.45, 1 - sheetDrag.dy / 320));
});
document.addEventListener('pointerup', event => {
  if (!sheetDrag || event.pointerId !== sheetDrag.id) return;
  const { modal, dy } = sheetDrag;
  sheetDrag = null;
  resetSheet(modal);
  if (dy > 90) {
    if (modal.id === 'feedback-sheet') closeFeedbackSheet();
    else modal.close();
  }
});
document.addEventListener('pointercancel', () => {
  if (!sheetDrag) return;
  resetSheet(sheetDrag.modal);
  sheetDrag = null;
});
