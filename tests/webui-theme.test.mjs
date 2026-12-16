import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');
const indexHtml = readFileSync(new URL('../webroot/index.html', import.meta.url), 'utf8');

function runThemeBootstrap({ stored = {}, dark = false, storageThrows = false, matchMediaThrows = false } = {}) {
  const inline = indexHtml.match(/<script>([\s\S]*?)<\/script>/)?.[1];
  if (!inline) throw new Error('inline theme bootstrap missing');
  const dataset = {};
  const meta = { content: '', setAttribute(name, value) { if (name === 'content') this.content = value; } };
  const storage = new Map(Object.entries(stored));
  const context = vm.createContext({
    window: {
      localStorage: storageThrows
        ? { getItem() { throw new Error('storage denied'); } }
        : { getItem(key) { return storage.has(key) ? storage.get(key) : null; } },
      matchMedia(query) {
        if (matchMediaThrows) throw new Error('media denied');
        return { matches: query === '(prefers-color-scheme: dark)' ? dark : false };
      },
    },
    document: {
      documentElement: { dataset },
      querySelector(selector) { return selector === 'meta[name="theme-color"]' ? meta : null; },
    },
  });
  vm.runInContext(inline, context);
  return { dataset, meta };
}

function createMedia(initialDark) {
  return {
    matches: initialDark,
    handlers: [],
    addEventListener(type, handler) { if (type === 'change') this.handlers.push(handler); },
    dispatch(dark) {
      this.matches = dark;
      this.handlers.forEach(handler => handler({ matches: dark }));
    },
  };
}

function harness({ storedTheme, storedUiStyle, storedAccent, storedFontScale, media, withMatchMedia = true } = {}) {
  const storage = new Map();
  if (storedTheme !== undefined) storage.set('abp-theme', storedTheme);
  if (storedUiStyle !== undefined) storage.set('abp-ui-style', storedUiStyle);
  if (storedAccent !== undefined) storage.set('abp-accent', storedAccent);
  if (storedFontScale !== undefined) storage.set('abp-font-scale', storedFontScale);
  const handlers = {};
  const meta = {
    content: '',
    setAttribute(name, value) { if (name === 'content') this.content = value; },
  };
  const shortcut = {
    attributes: {},
    title: '',
    setAttribute(name, value) { this.attributes[name] = value; },
  };
  const overlay = { innerHTML: '' };
  const accentDot = { dataset: {} };
  const appearanceValues = Object.fromEntries(['uiStyle', 'themeMode', 'accent', 'fontScale'].map(key => [key, { dataset: { appearanceValue: key }, textContent: '' }]));
  const triggers = ['uiStyle', 'themeMode', 'accent', 'fontScale'].map(key => ({
    dataset: { appearanceTrigger: key },
    attributes: {},
    setAttribute(name, value) { this.attributes[name] = value; },
  }));
  const document = {
    documentElement: { dataset: {} },
    body: {},
    hidden: false,
    addEventListener(type, handler) { (handlers[type] ||= []).push(handler); },
    querySelector(selector) {
      if (selector === 'meta[name="theme-color"]') return meta;
      if (selector === '.theme-btn') return shortcut;
      if (selector === '[data-appearance-overlay]') return overlay;
      if (selector === '[data-appearance-trigger="accent"] .dropdown-dot') return accentDot;
      return null;
    },
    querySelectorAll(selector) {
      if (selector === '[data-appearance-value]') return Object.values(appearanceValues);
      if (selector === '[data-appearance-trigger]') return triggers;
      return [];
    },
  };
  const window = {};
  if (withMatchMedia) window.matchMedia = () => media;
  const context = vm.createContext({
    Event,
    document,
    window,
    localStorage: {
      getItem(key) { return storage.has(key) ? storage.get(key) : null; },
      setItem(key, value) { storage.set(key, String(value)); },
      removeItem(key) { storage.delete(key); },
    },
    requestAnimationFrame() { return 1; },
    cancelAnimationFrame() {},
    setTimeout() { return 1; },
    clearTimeout() {},
    setInterval() {},
  });
  vm.runInContext(source, context);
  const api = vm.runInContext('({ state, applyTheme, setThemeMode, setUiStyle, setAccent, setFontScale, watchSystemTheme, managePage, themeShortcutLabel, openAppearanceMenu, closeAppearanceMenu, toggleAppearanceMenu, selectAppearanceOption, appearanceMenuMarkup })', context);
  return { ...api, context, document, meta, shortcut, overlay, accentDot, appearanceValues, triggers, storage, handlers, media };
}

function triggerClick(h, action) {
  const button = { dataset: { action } };
  return h.handlers.click[0]({
    target: {
      closest: selector => selector === '[data-action], [data-filter]' ? button : null,
    },
  });
}

function triggerAppearanceClick(h, key) {
  const trigger = { dataset: { appearanceTrigger: key } };
  return h.handlers.click[0]({
    target: {
      closest: selector => selector === '[data-appearance-trigger]' ? trigger : null,
    },
  });
}

function triggerOptionClick(h, key, value) {
  const option = { dataset: { appearanceOption: key, value } };
  return h.handlers.click[0]({
    target: {
      closest: selector => selector === '[data-appearance-option]' ? option : null,
    },
  });
}

test('inline head bootstrap applies stored appearance before stylesheets without network access', () => {
  const inline = indexHtml.match(/<script>([\s\S]*?)<\/script>/);
  assert.ok(inline, 'inline theme bootstrap exists');
  assert.ok(indexHtml.indexOf(inline[0]) < indexHtml.indexOf('<link rel="stylesheet" href="./style.css">'));
  assert.doesNotMatch(inline[1], /\b(fetch|XMLHttpRequest|WebSocket|sendBeacon)\b/);
  assert.match(indexHtml, /<meta name="theme-color" content="#f4f5f7">/);

  const light = runThemeBootstrap();
  assert.deepEqual({ ...light.dataset }, { theme: 'light', uiStyle: 'material', accent: 'mono', fontScale: '14' });
  assert.equal(light.meta.content, '#f4f5f7');

  const dark = runThemeBootstrap({ dark: true });
  assert.equal(dark.dataset.theme, 'dark');
  assert.equal(dark.meta.content, '#0e0e10');

  const miuixDark = runThemeBootstrap({ stored: { 'abp-theme': 'dark', 'abp-ui-style': 'miuix', 'abp-accent': 'purple' } });
  assert.equal(miuixDark.dataset.uiStyle, 'miuix');
  assert.equal(miuixDark.dataset.accent, 'purple');
  assert.equal(miuixDark.meta.content, '#000000');
  assert.equal(runThemeBootstrap({ stored: { 'abp-theme': 'light', 'abp-ui-style': 'miuix', 'abp-accent': 'purple' } }).meta.content, '#f7f7f7');
  assert.equal(runThemeBootstrap({ stored: { 'abp-theme': 'dark', 'abp-accent': 'blue' } }).meta.content, '#141318');
  assert.equal(runThemeBootstrap({ stored: { 'abp-theme': 'dark', 'abp-ui-style': 'miuix', 'abp-accent': 'mono' } }).meta.content, '#0e0e10');

  const invalid = runThemeBootstrap({ stored: { 'abp-theme': 'neon', 'abp-ui-style': 'x', 'abp-accent': 'sepia', 'abp-font-scale': 'huge' }, dark: true });
  assert.deepEqual({ ...invalid.dataset }, { theme: 'dark', uiStyle: 'material', accent: 'mono', fontScale: '14' });
  assert.equal(invalid.meta.content, '#0e0e10');
  assert.equal(runThemeBootstrap({ stored: { 'abp-font-scale': 'standard' } }).dataset.fontScale, '16');
  const legacy = runThemeBootstrap({ stored: { 'abp-font-scale': 'compact', 'abp-ui-style': 'miuix', 'abp-accent': 'purple' } });
  assert.equal(legacy.dataset.fontScale, '14');
  assert.equal(legacy.meta.content, '#f7f7f7');

  const denied = runThemeBootstrap({ storageThrows: true, dark: true });
  assert.deepEqual({ ...denied.dataset }, { theme: 'dark', uiStyle: 'material', accent: 'mono', fontScale: '14' });
  assert.equal(denied.meta.content, '#0e0e10');
  assert.equal(runThemeBootstrap({ matchMediaThrows: true }).dataset.theme, 'light');
});

test('shell uses restrained rounded rectangles and neutral hero styling without legacy hidden title', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  const app = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8');
  assert.match(style, /--radius:16px;/);
  assert.match(style, /--radius-hero:20px;/);
  assert.match(style, /--radius-group:16px;/);
  assert.match(style, /\.nav-btn\{[^}]*border-radius:12px/);
  assert.match(style, /\.mobile-item svg\{[^}]*border-radius:10px/);
  assert.match(style, /\.theme-btn\{[^}]*border-radius:12px/);
  assert.match(style, /\.hero\{[^}]*background:var\(--surface\)/);
  assert.doesNotMatch(style, /\.hero\{[^}]*radial-gradient/);
  assert.doesNotMatch(style, /radial-gradient/);
  assert.doesNotMatch(style, /hero-title-sr/);
  assert.doesNotMatch(app, /hero-title-sr/);
  assert.match(style, /\.tag\{[^}]*border-radius:999px/);
  assert.match(style, /\.segmented\{[^}]*border-radius:999px/);
});

test('defaults are system theme, Material style, mono white accent and 14px font scale', () => {
  const h = harness({ media: createMedia(true) });
  assert.equal(h.state.themeMode, 'system');
  assert.equal(h.state.theme, 'dark');
  assert.equal(h.state.uiStyle, 'material');
  assert.equal(h.state.accent, 'mono');
  assert.equal(h.state.fontScale, '14');
  assert.equal(h.state.openAppearanceMenu, '');
  h.applyTheme();
  assert.equal(h.document.documentElement.dataset.theme, 'dark');
  assert.equal(h.document.documentElement.dataset.uiStyle, 'material');
  assert.equal(h.document.documentElement.dataset.accent, 'mono');
  assert.equal(h.document.documentElement.dataset.fontScale, '14');
  assert.equal(h.meta.content, '#0e0e10');
  assert.equal(h.appearanceValues.uiStyle.textContent, 'Material');
  assert.equal(h.appearanceValues.themeMode.textContent, '跟随系统');
  assert.equal(h.appearanceValues.accent.textContent, '极简白');
  assert.equal(h.appearanceValues.fontScale.textContent, '14');
  assert.equal(h.accentDot.dataset.swatch, 'mono');
});

test('legacy and invalid stored appearance values migrate to supported defaults', () => {
  assert.equal(harness({ storedFontScale: 'compact' }).state.fontScale, '14');
  assert.equal(harness({ storedFontScale: 'standard' }).state.fontScale, '16');
  assert.equal(harness({ storedFontScale: 'large' }).state.fontScale, '16');
  assert.equal(harness({ storedFontScale: 'xlarge' }).state.fontScale, '16');
  assert.equal(harness({ storedFontScale: '18' }).state.fontScale, '16');
  assert.equal(harness({ storedFontScale: 'huge' }).state.fontScale, '14');
  assert.equal(harness({ storedUiStyle: 'unknown' }).state.uiStyle, 'material');
  assert.equal(harness({ storedAccent: 'sepia' }).state.accent, 'mono');
  assert.equal(harness({ storedAccent: 'purple' }).state.accent, 'purple');
  assert.equal(harness({ storedAccent: 'mono' }).state.accent, 'mono');
});

test('settings page renders four single-line dropdown triggers with current values', () => {
  const h = harness({ storedAccent: 'blue', storedFontScale: '16', media: createMedia(false) });
  h.applyTheme();
  const html = h.managePage();
  assert.match(html, /<h2 class="section-title group-title">外观与个性化<\/h2>/);
  assert.match(html, /<div class="action-list m3-group">/);
  assert.equal((html.match(/data-appearance-trigger="/g) || []).length, 4);
  for (const key of ['uiStyle', 'themeMode', 'accent', 'fontScale']) {
    assert.match(html, new RegExp(`class="action-row dropdown-row" data-appearance-trigger="${key}" aria-haspopup="listbox" aria-expanded="false"`));
  }
  assert.match(html, /data-appearance-trigger="uiStyle"[\s\S]*?<strong>界面风格<\/strong><small>选择应用的界面风格<\/small>/);
  assert.match(html, /data-appearance-trigger="themeMode"[\s\S]*?<strong>外观模式<\/strong><small>浅色、深色或跟随系统<\/small>/);
  assert.match(html, /data-appearance-trigger="accent"[\s\S]*?<strong>主题色<\/strong><small>自定义界面强调色<\/small>/);
  assert.match(html, /data-appearance-trigger="fontScale"[\s\S]*?<strong>字号大小<\/strong><small>调整界面文字显示尺寸<\/small>/);
  assert.match(html, /data-appearance-trigger="accent"[\s\S]*?<span class="dropdown-dot" data-swatch="blue"><\/span><span class="dropdown-val" data-appearance-value="accent">蓝色<\/span>/);
  assert.match(html, /data-appearance-value="fontScale">16<\/span>/);
  assert.doesNotMatch(html, /appearance-disclosure|data-appearance-summary|name="theme-accent"/);
});

test('mono accent uses the light page tone and near-black theme-color and wins over UI style', () => {
  const h = harness({ storedAccent: 'mono', media: createMedia(false) });
  h.applyTheme();
  assert.equal(h.state.accent, 'mono');
  assert.equal(h.meta.content, '#f4f5f7');
  assert.equal(h.accentDot.dataset.swatch, 'mono');

  h.setThemeMode('dark');
  assert.equal(h.meta.content, '#0e0e10');

  h.setUiStyle('miuix');
  assert.equal(h.meta.content, '#0e0e10', 'mono accent overrides Miuix chrome colour');
  h.setThemeMode('light');
  assert.equal(h.meta.content, '#f4f5f7');

  h.setAccent('purple');
  assert.equal(h.meta.content, '#f7f7f7', 'Miuix light chrome colour applies after leaving mono');
  h.setThemeMode('dark');
  assert.equal(h.meta.content, '#000000');
  h.setUiStyle('material');
  assert.equal(h.meta.content, '#141318');
  h.setThemeMode('light');
  assert.equal(h.meta.content, '#f4f5f7');
});

test('top bar shortcut still toggles an explicit theme and reflects it in the dropdown value', async () => {
  const media = createMedia(true);
  const h = harness({ media });
  h.watchSystemTheme();
  h.applyTheme();
  assert.equal(h.state.themeMode, 'system');
  assert.equal(h.state.theme, 'dark');
  assert.equal(h.shortcut.attributes['aria-label'], '切换为浅色主题');

  await triggerClick(h, 'theme');
  assert.equal(h.state.themeMode, 'light');
  assert.equal(h.state.theme, 'light');
  assert.equal(h.storage.get('abp-theme'), 'light');
  assert.equal(h.document.documentElement.dataset.theme, 'light');
  assert.equal(h.appearanceValues.themeMode.textContent, '浅色');
  assert.equal(h.meta.content, '#f4f5f7');

  media.dispatch(true);
  assert.equal(h.state.theme, 'light', 'explicit choice must ignore later system changes');
  assert.equal(h.appearanceValues.themeMode.textContent, '浅色');

  h.setThemeMode('system');
  assert.equal(h.storage.has('abp-theme'), false);
  assert.equal(h.state.theme, 'dark');
  assert.equal(h.appearanceValues.themeMode.textContent, '跟随系统');
  media.dispatch(false);
  assert.equal(h.state.theme, 'light');
  assert.equal(h.document.documentElement.dataset.theme, 'light');
});

test('dropdown triggers open menus, options apply values, close the menu, and update row values', () => {
  const h = harness({ media: createMedia(false) });
  h.applyTheme();

  h.openAppearanceMenu('themeMode');
  assert.equal(h.state.openAppearanceMenu, 'themeMode');
  assert.equal(h.triggers.find(item => item.dataset.appearanceTrigger === 'themeMode').attributes['aria-expanded'], 'true');
  assert.equal(h.triggers.find(item => item.dataset.appearanceTrigger === 'accent').attributes['aria-expanded'], 'false');
  const themeMenu = h.appearanceMenuMarkup();
  assert.match(themeMenu, /role="listbox"[^>]*data-appearance-menu="themeMode"/);
  assert.equal((themeMenu.match(/data-appearance-option="themeMode"/g) || []).length, 3);
  assert.match(themeMenu, /aria-selected="true"[^>]*data-value="system"/);
  assert.match(themeMenu, /dropdown-option selected/);
  assert.match(themeMenu, /dropdown-check/);

  h.selectAppearanceOption('themeMode', 'dark');
  assert.equal(h.state.openAppearanceMenu, '');
  assert.equal(h.state.themeMode, 'dark');
  assert.equal(h.storage.get('abp-theme'), 'dark');
  assert.equal(h.appearanceValues.themeMode.textContent, '深色');
  assert.equal(h.meta.content, '#0e0e10');
  assert.equal(h.overlay.innerHTML, '');

  h.toggleAppearanceMenu('accent');
  assert.equal(h.state.openAppearanceMenu, 'accent');
  h.toggleAppearanceMenu('accent');
  assert.equal(h.state.openAppearanceMenu, '', 'clicking the same trigger again closes the menu');

  h.toggleAppearanceMenu('accent');
  const accentMenu = h.appearanceMenuMarkup();
  assert.equal((accentMenu.match(/data-appearance-option="accent"/g) || []).length, 4);
  assert.match(accentMenu, /data-value="mono"/);
  assert.match(accentMenu, /data-value="mono"[\s\S]*?极简白/);
  assert.match(accentMenu, /<span class="dropdown-dot" data-swatch="purple"><\/span>/);

  h.selectAppearanceOption('accent', 'mono');
  assert.equal(h.state.accent, 'mono');
  assert.equal(h.storage.get('abp-accent'), 'mono');
  assert.equal(h.appearanceValues.accent.textContent, '极简白');
  assert.equal(h.accentDot.dataset.swatch, 'mono');
  assert.equal(h.meta.content, '#0e0e10', 'menu selection keeps the resolved dark theme');

  h.openAppearanceMenu('uiStyle');
  const styleMenu = h.appearanceMenuMarkup();
  assert.match(styleMenu, /aria-selected="true"[^>]*data-value="material"/);
  assert.match(styleMenu, /data-value="miuix"/);
  h.selectAppearanceOption('uiStyle', 'miuix');
  assert.equal(h.state.uiStyle, 'miuix');
  assert.equal(h.storage.get('abp-ui-style'), 'miuix');
  assert.equal(h.appearanceValues.uiStyle.textContent, 'Miuix');
  assert.equal(h.meta.content, '#0e0e10', 'mono still controls theme-color with Miuix');

  h.openAppearanceMenu('fontScale');
  const sizeMenu = h.appearanceMenuMarkup();
  assert.equal((sizeMenu.match(/data-appearance-option="fontScale"/g) || []).length, 5);
  assert.match(sizeMenu, /data-value="11"/);
  assert.match(sizeMenu, /data-value="12"/);
  assert.match(sizeMenu, /aria-selected="true"[^>]*data-value="14"/);
  h.selectAppearanceOption('fontScale', '11');
  assert.equal(h.state.fontScale, '11');
  assert.equal(h.storage.get('abp-font-scale'), '11');
  assert.equal(h.document.documentElement.dataset.fontScale, '11');
  h.selectAppearanceOption('fontScale', '16');
  assert.equal(h.state.fontScale, '16');
  assert.equal(h.storage.get('abp-font-scale'), '16');
  assert.equal(h.appearanceValues.fontScale.textContent, '16');
  assert.equal(h.document.documentElement.dataset.fontScale, '16');

  h.selectAppearanceOption('fontScale', '14');
  assert.equal(h.storage.has('abp-font-scale'), false);
});

test('clicking triggers and options through delegated events opens and selects menus, scrim and Escape close them', async () => {
  const h = harness({ media: createMedia(false) });
  h.applyTheme();

  await triggerAppearanceClick(h, 'accent');
  assert.equal(h.state.openAppearanceMenu, 'accent');

  await triggerOptionClick(h, 'accent', 'green');
  assert.equal(h.state.accent, 'green');
  assert.equal(h.state.openAppearanceMenu, '');
  assert.equal(h.appearanceValues.accent.textContent, '绿色');
  assert.equal(h.accentDot.dataset.swatch, 'green');

  h.openAppearanceMenu('uiStyle');
  const scrim = { dataset: {} };
  await h.handlers.click[0]({ target: { closest: selector => selector === '[data-appearance-scrim]' ? scrim : null } });
  assert.equal(h.state.openAppearanceMenu, '', 'scrim click closes the menu');

  h.openAppearanceMenu('themeMode');
  h.handlers.keydown[0]({ key: 'Escape' });
  assert.equal(h.state.openAppearanceMenu, '', 'Escape closes the menu');

  assert.equal(typeof h.closeAppearanceMenu, 'function');
  h.openAppearanceMenu('fontScale');
  h.closeAppearanceMenu();
  assert.equal(h.state.openAppearanceMenu, '');
});

test('mono accent tokens and dropdown styles exist in shipped CSS', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  const app = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');
  assert.match(style, /:root\[data-accent="mono"\]\{[^}]*--bg:#F4F5F7/);
  assert.match(style, /:root\[data-accent="mono"\]\{[^}]*--primary:#202124/);
  assert.match(style, /:root\[data-accent="mono"\]\{[^}]*--icon-well:#F2F2F5/);
  assert.match(style, /:root\[data-theme="dark"\]\[data-accent="mono"\]\{[^}]*--bg:#0E0E10/);
  assert.match(style, /:root\[data-theme="dark"\]\[data-accent="mono"\]\{[^}]*--primary:#E8EAED/);
  assert.match(style, /:root\[data-ui-style="miuix"\] \.dropdown-val\{[^}]*background:transparent/);
  assert.match(app, /\.dropdown-row\{/);
  assert.match(app, /\.dropdown-val\{[^}]*background:color-mix\(in srgb,var\(--primary-container\)/);
  assert.match(app, /\.dropdown-scrim\{[^}]*position:fixed/);
  assert.match(app, /\.dropdown-menu\{[^}]*position:fixed/);
  assert.match(app, /\.dropdown-option\.selected\{/);
  assert.match(style, /:root\[data-font-scale="11"\]\{font-size:75%\}/);
  assert.match(style, /:root\[data-font-scale="12"\]\{font-size:81\.25%\}/);
  assert.match(style, /:root\[data-ui-style="miuix"\] \.btn\{border-radius:14px\}/);
  assert.match(app, /:root\[data-ui-style="miuix"\] \.search-field \.field,/);
  assert.match(app, /\.dropdown-check\{[^}]*opacity:0/);
});

test('select.field intercepts mousedown/click to render themed dropdown menu and dispatches change', async () => {
  const h = harness({ media: createMedia(false) });
  const selectOverlay = { innerHTML: '', querySelector() { return null; } };
  const origQS = h.document.querySelector;
  h.document.querySelector = sel => sel === '[data-select-overlay]' ? selectOverlay : origQS(sel);
  const events = [];
  const select = {
    disabled: false,
    value: '10',
    options: [
      { value: '5', textContent: '5 秒', disabled: false },
      { value: '10', textContent: '10 秒', disabled: false },
      { value: '30', textContent: '30 秒', disabled: false },
    ],
    closest: sel => sel === 'select.field' ? select : null,
    getAttribute: () => '观察时长',
    dispatchEvent(ev) { events.push(ev.type); },
  };
  let preventedDown = false;
  h.handlers.mousedown[0]({ target: select, preventDefault() { preventedDown = true; } });
  assert.equal(preventedDown, true, 'mousedown suppresses native Android WebView select dialog');

  let preventedClick = false;
  await h.handlers.click[0]({ target: select, preventDefault() { preventedClick = true; } });
  assert.equal(preventedClick, true);
  assert.match(selectOverlay.innerHTML, /data-select-menu/);
  assert.match(selectOverlay.innerHTML, /aria-selected="true"[^>]*data-select-option="1"/);

  const optionBtn = { dataset: { selectOption: '2' } };
  await h.handlers.click[0]({ target: { closest: sel => sel === '[data-select-option]' ? optionBtn : null } });
  assert.equal(select.value, '30');
  assert.deepEqual(events, ['change', 'input']);
  assert.equal(selectOverlay.innerHTML, '', 'menu closes after selection');
});

test('select.field keyboard opens menu with focus on selected option and navigates with arrows', () => {
  const h = harness({ media: createMedia(false) });
  let focused = null;
  const opt0 = { focus() { focused = opt0; h.document.activeElement = opt0; } };
  const opt1 = { focus() { focused = opt1; h.document.activeElement = opt1; } };
  const opt2 = { focus() { focused = opt2; h.document.activeElement = opt2; } };
  const menu = {
    style: {},
    getBoundingClientRect: () => ({ width: 180, height: 120 }),
    querySelector: sel => sel.includes('.selected') ? opt1 : opt0,
  };
  const selectOverlay = { innerHTML: '', querySelector: sel => sel === '[data-select-menu]' ? menu : null };
  const origQS = h.document.querySelector;
  const origQSA = h.document.querySelectorAll;
  h.document.querySelector = sel => sel === '[data-select-overlay]' ? selectOverlay : origQS(sel);
  h.document.querySelectorAll = sel => sel === '[data-select-menu] [data-select-option]:not(:disabled)' ? [opt0, opt1, opt2] : origQSA(sel);
  let selectFocused = false;
  const select = {
    disabled: false,
    value: '10',
    options: [
      { value: '5', textContent: '5 秒', disabled: false },
      { value: '10', textContent: '10 秒', disabled: false },
      { value: '30', textContent: '30 秒', disabled: false },
    ],
    matches: sel => sel === 'select.field',
    getAttribute: () => '观察时长',
    getBoundingClientRect: () => ({ left: 10, right: 190, top: 20, bottom: 60, width: 180, height: 40 }),
    focus() { selectFocused = true; },
  };
  h.handlers.keydown[0]({ key: 'ArrowDown', target: select, preventDefault() {} });
  assert.equal(focused, opt1, 'opening menu focuses currently selected option');
  h.handlers.keydown[0]({ key: 'ArrowDown', target: opt1, preventDefault() {} });
  assert.equal(focused, opt2, 'ArrowDown moves focus to next option instead of closing menu');
  assert.match(selectOverlay.innerHTML, /data-select-menu/);
  h.handlers.keydown[0]({ key: 'ArrowUp', target: opt2, preventDefault() {} });
  assert.equal(focused, opt1, 'ArrowUp moves focus back');
  h.handlers.keydown[0]({ key: 'Escape', target: opt1, preventDefault() {} });
  assert.equal(selectOverlay.innerHTML, '', 'Escape closes select menu');
  assert.equal(selectFocused, true, 'Escape restores focus to native select');
});

test('blue and green accents override every tinted surface in both themes', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  const cases = [
    ['blue', /--bg:#F4F7FB/, /--surface-high:#E7EDF6/, /--outline-variant:#C7D0DC/],
    ['green', /--bg:#F4F7F4/, /--surface-high:#E6EFE8/, /--outline-variant:#C7D3C9/],
  ];
  for (const [accent, bg, surfaceHigh, outline] of cases) {
    const light = style.match(new RegExp(`:root\\[data-accent="${accent}"\\]\\{([^}]*)\\}`))?.[1] || '';
    assert.match(light, bg, accent + ' light bg');
    assert.match(light, surfaceHigh, accent + ' light surface-high');
    assert.match(light, outline, accent + ' light outline');
    const dark = style.match(new RegExp(`:root\\[data-theme="dark"\\]\\[data-accent="${accent}"\\]\\{([^}]*)\\}`))?.[1] || '';
    assert.match(dark, /--bg:#11161E|--bg:#111712/, accent + ' dark bg');
    assert.match(dark, /--surface:#1A2029|--surface:#19201B/, accent + ' dark surface');
    assert.match(dark, /--surface-high:#232B37|--surface-high:#222C25/, accent + ' dark surface-high');
  }
  assert.match(style, /:root\[data-ui-style="miuix"\]\[data-accent="green"\]\{[^}]*--primary:#2F8F57/);
});

test('keyboard-open hides the mobile bottom nav and drops its bottom padding', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  assert.match(style, /body\.keyboard-open \.mobile-nav\{display:none\}/);
  assert.match(style, /body\.keyboard-open \.container\{padding-bottom:var\(--space-4\)\}/);
  assert.match(style, /\.mobile-nav\{position:fixed;inset:auto 0 0;[^}]*display:grid/);
});

test('legacy WebView focus reset avoids :is() and color-mix has static fallbacks', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  const app = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');
  assert.doesNotMatch(style, /:is\(button,a,summary,select,\[tabindex\]\):focus/);
  assert.match(style, /button:focus,a:focus,summary:focus,select:focus,\[tabindex\]:focus\{outline:none\}/);
  assert.match(style, /button:focus-visible,a:focus-visible,select:focus-visible,summary:focus-visible,\[tabindex\]:focus-visible\{outline:2px solid var\(--primary\)/);
  assert.match(style, /:root\[data-theme="dark"\]\{[^}]*--card-border:rgba\(255,255,255,\.08\);\s*--card-border:color-mix/);
  assert.match(style, /input\.field:focus,textarea\.field:focus\{border-color:var\(--primary\);border-color:color-mix/);
  assert.match(app, /\.dropdown-val\{[^}]*background:var\(--primary-container\);background:color-mix/);
  assert.match(app, /\.dropdown-option\.selected\{background:var\(--primary-container\);background:color-mix/);
});

test('prism FlClash style option persists dataset, labels menus and maps theme-color', () => {
  const h = harness({ storedAccent: 'purple', media: createMedia(false) });
  h.applyTheme();
  h.openAppearanceMenu('uiStyle');
  const styleMenu = h.appearanceMenuMarkup();
  assert.match(styleMenu, /data-value="material"/);
  assert.match(styleMenu, /data-value="miuix"/);
  assert.match(styleMenu, /data-value="prism"[\s\S]*?FlClash/);
  h.selectAppearanceOption('uiStyle', 'prism');
  assert.equal(h.state.uiStyle, 'prism');
  assert.equal(h.storage.get('abp-ui-style'), 'prism');
  assert.equal(h.document.documentElement.dataset.uiStyle, 'prism');
  assert.equal(h.appearanceValues.uiStyle.textContent, 'FlClash');
  assert.equal(h.meta.content, '#f4f5f7', 'prism light theme-color matches its page background');
  h.setThemeMode('dark');
  assert.equal(h.document.documentElement.dataset.theme, 'dark');
  assert.equal(h.meta.content, '#0e0e10', 'prism dark theme-color matches its page background');

  const stored = harness({ storedTheme: 'dark', storedUiStyle: 'prism', storedAccent: 'purple', media: createMedia(true) });
  stored.applyTheme();
  assert.equal(stored.state.uiStyle, 'prism');
  assert.equal(stored.document.documentElement.dataset.uiStyle, 'prism');
  assert.equal(stored.appearanceValues.uiStyle.textContent, 'FlClash');
  assert.equal(stored.meta.content, '#0e0e10');

  const mono = harness({ storedTheme: 'light', storedUiStyle: 'prism', storedAccent: 'mono', media: createMedia(false) });
  mono.applyTheme();
  assert.equal(mono.meta.content, '#f4f5f7');
  mono.setThemeMode('dark');
  assert.equal(mono.meta.content, '#0e0e10');
  mono.setUiStyle('miuix');
  assert.equal(mono.meta.content, '#0e0e10', 'mono accent still overrides prism and Miuix chrome');
  mono.setAccent('purple');
  assert.equal(mono.meta.content, '#000000', 'Miuix keeps its dark chrome colour after leaving mono');

  const h2 = harness({ storedAccent: 'purple', media: createMedia(false) });
  h2.applyTheme();
  h2.setUiStyle('prism');
  h2.setUiStyle('material');
  assert.equal(h2.state.uiStyle, 'material');
  assert.equal(h2.storage.has('abp-ui-style'), false);
  h2.setThemeMode('dark');
  assert.equal(h2.meta.content, '#141318', 'Material dark chrome colour is unchanged');
});

test('invalid or mis-cased prism values fall back to material and the inline bootstrap accepts prism', () => {
  assert.equal(harness({ storedUiStyle: 'prism-unknown' }).state.uiStyle, 'material');
  assert.equal(harness({ storedUiStyle: 'Prism' }).state.uiStyle, 'material');
  const prismDark = runThemeBootstrap({ stored: { 'abp-theme': 'dark', 'abp-ui-style': 'prism', 'abp-accent': 'purple' } });
  assert.equal(prismDark.dataset.uiStyle, 'prism');
  assert.equal(prismDark.dataset.accent, 'purple');
  assert.equal(prismDark.meta.content, '#0e0e10');
  const prismLight = runThemeBootstrap({ stored: { 'abp-theme': 'light', 'abp-ui-style': 'prism', 'abp-accent': 'blue' } });
  assert.equal(prismLight.dataset.uiStyle, 'prism');
  assert.equal(prismLight.meta.content, '#f4f5f7');
  assert.equal(runThemeBootstrap({ stored: { 'abp-theme': 'dark', 'abp-ui-style': 'prism', 'abp-accent': 'mono' } }).meta.content, '#0e0e10');
});

test('prism style ships a scoped CSS block with key tokens, legacy-safe syntax and color-mix fallbacks', () => {
  const style = readFileSync(new URL('../webroot/style.css', import.meta.url), 'utf8');
  const marker = '/* FlClash/Prism-inspired optional interface style';
  const start = style.indexOf(marker);
  assert.ok(start >= 0, 'prism CSS block exists');
  const prism = style.slice(start);
  assert.match(prism, /:root\[data-ui-style="prism"\]\{[^}]*--bg:#F4F5F7/);
  assert.match(prism, /:root\[data-ui-style="prism"\]\{[^}]*--surface:#FFFFFF/);
  assert.match(prism, /:root\[data-ui-style="prism"\]\{[^}]*--radius-group:26px/);
  assert.match(prism, /:root\[data-ui-style="prism"\]\{[^}]*--nav-height:80px/);
  assert.match(prism, /:root\[data-ui-style="prism"\]\{[^}]*--motion-ease:cubic-bezier\(\.05,\.7,\.1,1\)/);
  assert.match(prism, /:root\[data-ui-style="prism"\]\[data-theme="dark"\]\{[^}]*--bg:#0E0E10/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.m3-group,[\s\S]*?\{background:var\(--surface\);border:1px solid var\(--card-border\);border-radius:var\(--radius-group\);box-shadow:none;overflow:hidden\}/);
  assert.match(prism, /\.source-list>\.source-row\+\.source-row,[\s\S]{0,700}?\{border-top:1px solid var\(--outline-variant\)\}/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.switch \.track\{width:52px;height:32px;border:0;background:var\(--surface-high\)/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.switch input:checked\+\.track::before\{width:24px;height:24px;background:var\(--on-primary\);transform:translate\(20px,-50%\)\}/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.segmented\{[^}]*min-height:44px;padding:4px/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.segment\{[^}]*min-height:36px/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.segment\.selected\{background:var\(--primary\);color:var\(--on-primary\)\}/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.btn\{[^}]*border-radius:999px;background:var\(--surface-high\)/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.btn-primary\{background:var\(--primary\);color:var\(--on-primary\)/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.mobile-nav\{[^}]*min-height:calc\(var\(--nav-height\) \+ var\(--safe-bottom\)\)/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.mobile-item svg\{width:24px;height:24px;padding:4px 20px;border-radius:999px/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.mobile-item\.selected svg\{background:var\(--surface-high\);color:var\(--primary\)\}/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.dialog-backdrop\{border-radius:34px/);
  assert.match(prism, /:root\[data-ui-style="prism"\] \.feedback-sheet\{border-radius:38px 38px 0 0/);
  assert.doesNotMatch(prism, /:is\(|:where\(|:has\(|@container|dvh|radial-gradient/);

  for (const match of prism.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    const selector = match[1].trim();
    const seen = new Set();
    for (const part of match[2].split(';')) {
      const index = part.indexOf(':');
      if (index < 0) continue;
      const prop = part.slice(0, index).trim().toLowerCase();
      const value = part.slice(index + 1).trim();
      if (!prop) continue;
      if (value.includes('color-mix(')) {
        assert.ok(seen.has(prop), `${selector} uses color-mix() for ${prop} without a static fallback`);
      } else {
        seen.add(prop);
      }
    }
  }
});
