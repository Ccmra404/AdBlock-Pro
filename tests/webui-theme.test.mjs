import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const source = readFileSync(new URL('../webroot/app.js', import.meta.url), 'utf8')
  .replace(/^import[^\n]*\n/, '')
  .replace(/\ninit\(\);[\s\S]*$/, '\n');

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
  const themeOptions = ['light', 'dark', 'system'].map(value => ({ value, checked: false }));
  const uiStyleOptions = ['material', 'miuix'].map(value => ({ value, checked: false }));
  const accentOptions = ['purple', 'blue', 'green'].map(value => ({ value, checked: false }));
  const fontScaleOptions = ['13', '14', '16', '18'].map(value => ({ value, checked: false }));
  const meta = {
    content: '',
    setAttribute(name, value) { if (name === 'content') this.content = value; },
  };
  const shortcut = {
    attributes: {},
    title: '',
    setAttribute(name, value) { this.attributes[name] = value; },
  };
  const appearanceSummaryEl = { textContent: '' };
  const document = {
    documentElement: { dataset: {} },
    body: {},
    hidden: false,
    addEventListener(type, handler) { (handlers[type] ||= []).push(handler); },
    querySelector(selector) {
      if (selector === 'meta[name="theme-color"]') return meta;
      if (selector === '.theme-btn') return shortcut;
      if (selector === '[data-appearance-summary]') return appearanceSummaryEl;
      return null;
    },
    querySelectorAll(selector) {
      if (selector === '[data-theme-option]') return themeOptions;
      if (selector === '[data-ui-style-option]') return uiStyleOptions;
      if (selector === '[data-accent-option]') return accentOptions;
      if (selector === '[data-font-scale-option]') return fontScaleOptions;
      return [];
    },
  };
  const window = {};
  if (withMatchMedia) window.matchMedia = () => media;
  const context = vm.createContext({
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
  const api = vm.runInContext('({ state, applyTheme, setThemeMode, setUiStyle, setAccent, setFontScale, watchSystemTheme, managePage, themeShortcutLabel })', context);
  return { ...api, context, document, meta, shortcut, appearanceSummaryEl, storage, themeOptions, uiStyleOptions, accentOptions, fontScaleOptions, handlers, media };
}

function triggerClick(h, action) {
  const button = { dataset: { action } };
  return h.handlers.click[0]({
    target: { closest: selector => selector === '[data-action], [data-filter]' ? button : null },
  });
}

function triggerThemeChange(h, value) {
  const input = { value, checked: true, matches: selector => selector === '[data-theme-option]' };
  return h.handlers.change[0]({ target: input });
}

test('unset abp-theme defaults to system and settings expose three appearance choices', () => {
  const h = harness({ media: createMedia(true) });
  assert.equal(h.state.themeMode, 'system');
  assert.equal(h.state.theme, 'dark');
  h.applyTheme();
  assert.equal(h.document.documentElement.dataset.theme, 'dark');
  assert.equal(h.meta.content, '#141318');

  const html = vm.runInContext('managePage()', h.context);
  assert.match(html, /<legend[^>]*>外观模式<\/legend>/);
  assert.equal((html.match(/name="theme-mode"/g) || []).length, 3);
  assert.match(html, /name="theme-mode" value="light"[^>]*>.*?浅色/);
  assert.match(html, /name="theme-mode" value="dark"[^>]*>.*?深色/);
  assert.match(html, /name="theme-mode" value="system"[^>]* checked>.*?跟随系统/);
  assert.match(html, /name="theme-accent" value="purple"/);
});

test('mock VM without matchMedia falls back to light for system mode', () => {
  const h = harness({ withMatchMedia: false });
  assert.equal(h.state.themeMode, 'system');
  assert.equal(h.state.theme, 'light');
  h.applyTheme();
  assert.equal(h.document.documentElement.dataset.theme, 'light');
  assert.doesNotThrow(() => h.setThemeMode('system'));
  assert.equal(h.state.theme, 'light');
});

test('existing explicit light and dark preferences are preserved even when system media differs', () => {
  const light = harness({ storedTheme: 'light', media: createMedia(true) });
  assert.equal(light.state.themeMode, 'light');
  assert.equal(light.state.theme, 'light');
  assert.equal(light.storage.get('abp-theme'), 'light');

  const dark = harness({ storedTheme: 'dark', media: createMedia(false) });
  assert.equal(dark.state.themeMode, 'dark');
  assert.equal(dark.state.theme, 'dark');
  assert.equal(dark.storage.get('abp-theme'), 'dark');
});

test('invalid stored abp-theme falls back to system', () => {
  const h = harness({ storedTheme: 'sepia', media: createMedia(true) });
  assert.equal(h.state.themeMode, 'system');
  assert.equal(h.state.theme, 'dark');
});

test('system mode follows live prefers-color-scheme changes', () => {
  const media = createMedia(false);
  const h = harness({ media });
  h.watchSystemTheme();
  h.applyTheme();
  assert.equal(h.document.documentElement.dataset.theme, 'light');
  assert.equal(h.shortcut.attributes['aria-label'], '切换为深色主题');
  assert.equal(h.shortcut.title, '切换为深色主题');

  media.dispatch(true);
  assert.equal(h.state.theme, 'dark');
  assert.equal(h.document.documentElement.dataset.theme, 'dark');
  assert.equal(h.meta.content, '#141318');
  assert.equal(h.shortcut.attributes['aria-label'], '切换为浅色主题');
  assert.equal(h.themeOptions.find(option => option.value === 'system').checked, true);

  media.dispatch(false);
  assert.equal(h.state.theme, 'light');
  assert.equal(h.document.documentElement.dataset.theme, 'light');
  assert.equal(h.meta.content, '#f9f7fc');
});

test('top bar shortcut makes the alternate resolved theme an explicit choice', async () => {
  const media = createMedia(true);
  const h = harness({ media });
  h.watchSystemTheme();
  h.applyTheme();
  assert.equal(h.state.themeMode, 'system');
  assert.equal(h.state.theme, 'dark');

  await triggerClick(h, 'theme');
  assert.equal(h.state.themeMode, 'light');
  assert.equal(h.state.theme, 'light');
  assert.equal(h.storage.get('abp-theme'), 'light');
  assert.equal(h.document.documentElement.dataset.theme, 'light');
  assert.equal(h.themeOptions.find(option => option.value === 'light').checked, true);
  assert.equal(h.shortcut.attributes['aria-label'], '切换为深色主题');

  media.dispatch(true);
  assert.equal(h.state.theme, 'light', 'explicit choice must ignore later system changes');
  assert.equal(h.document.documentElement.dataset.theme, 'light');
});

test('manual override can be reverted to system from the settings radio group', async () => {
  const media = createMedia(true);
  const h = harness({ storedTheme: 'light', media });
  h.watchSystemTheme();
  h.applyTheme();
  assert.equal(h.state.themeMode, 'light');
  assert.equal(h.themeOptions.find(option => option.value === 'light').checked, true);

  await triggerThemeChange(h, 'system');
  assert.equal(h.state.themeMode, 'system');
  assert.equal(h.state.theme, 'dark');
  assert.equal(h.storage.has('abp-theme'), false);
  assert.equal(h.document.documentElement.dataset.theme, 'dark');
  assert.equal(h.themeOptions.find(option => option.value === 'system').checked, true);

  media.dispatch(false);
  assert.equal(h.state.theme, 'light');
  assert.equal(h.document.documentElement.dataset.theme, 'light');
});

test('index declares light and dark color schemes for WebView', () => {
  const html = readFileSync(new URL('../webroot/index.html', import.meta.url), 'utf8');
  assert.match(html, /<meta name="color-scheme" content="light dark">/);
});

test('global font scale defaults to 14, migrates legacy values, persists changes, and exposes Material/Miuix UI style switcher', async () => {
  const unset = harness();
  unset.applyTheme();
  assert.equal(unset.state.fontScale, '14');
  assert.equal(unset.document.documentElement.dataset.fontScale, '14');
  assert.equal(unset.storage.has('abp-font-scale'), false);
  assert.equal(unset.state.uiStyle, 'material');
  assert.equal(unset.document.documentElement.dataset.uiStyle, 'material');

  assert.equal(harness({ storedFontScale: 'compact' }).state.fontScale, '14');
  assert.equal(harness({ storedFontScale: 'standard' }).state.fontScale, '16');
  assert.equal(harness({ storedFontScale: 'large' }).state.fontScale, '18');
  assert.equal(harness({ storedFontScale: 'xlarge' }).state.fontScale, '18');

  const h = harness({ storedFontScale: 'huge', storedUiStyle: 'unknown', media: createMedia(true) });
  h.applyTheme();
  assert.equal(h.state.fontScale, '14');
  assert.equal(h.state.uiStyle, 'material');
  assert.equal(h.fontScaleOptions.find(o => o.value === '14').checked, true);

  const page = h.managePage();
  assert.match(page, /<details id="appearance-disclosure"[^>]*>/);
  assert.match(page, /data-appearance-summary>Material · 跟随系统 · 紫色 · 14</);
  for (const scale of ['13', '14', '16', '18']) {
    assert.match(page, new RegExp(`data-font-scale-choice="${scale}"`));
  }
  for (const style of ['material', 'miuix']) {
    assert.match(page, new RegExp(`data-ui-style-choice="${style}"`));
  }

  for (const scale of ['13', '16', '18']) {
    for (const handler of h.handlers.change || []) {
      await handler({ target: { value: scale, checked: true, matches: sel => sel === '[data-font-scale-option]' } });
    }
    assert.equal(h.state.fontScale, scale);
    assert.equal(h.storage.get('abp-font-scale'), scale);
    assert.equal(h.document.documentElement.dataset.fontScale, scale);
    assert.equal(h.fontScaleOptions.find(o => o.value === scale).checked, true);
  }
  assert.equal(h.appearanceSummaryEl.textContent, 'Material · 跟随系统 · 紫色 · 18');

  h.setFontScale('14');
  assert.equal(h.state.fontScale, '14');
  assert.equal(h.storage.has('abp-font-scale'), false);
  h.setAccent('blue');
  h.setThemeMode('dark');
  for (const handler of h.handlers.change || []) {
    await handler({ target: { value: 'miuix', checked: true, matches: sel => sel === '[data-ui-style-option]' } });
  }
  assert.equal(h.appearanceSummaryEl.textContent, 'Miuix · 深色 · 蓝色 · 14');
  assert.equal(h.state.uiStyle, 'miuix');
  assert.equal(h.storage.get('abp-ui-style'), 'miuix');
  assert.equal(h.document.documentElement.dataset.uiStyle, 'miuix');
  assert.equal(h.meta.content, '#000000');

  h.setUiStyle('material');
  assert.equal(h.state.uiStyle, 'material');
  assert.equal(h.storage.has('abp-ui-style'), false);
  assert.equal(h.meta.content, '#141318');

  const css = readFileSync(new URL('../webroot/app.css', import.meta.url), 'utf8');
  assert.doesNotMatch(css, /min-height:\s*31px/);
  assert.doesNotMatch(css, /font-size:\s*\d+(?:\.\d+)?px/);
  assert.doesNotMatch(css, /font:\s*\d+(?:\.\d+)?px/);
  assert.match(css, /\.font-scale-choices\{grid-template-columns:repeat\(4,minmax\(0,1fr\)\)\}/);
  assert.match(css, /@media\(max-width:420px\)\{\.font-scale-choices\{grid-template-columns:repeat\(2,minmax\(0,1fr\)\)\}\}/);
  assert.match(css, /\.font-scale-choices\s+\.accent-chip\{min-height:var\(--touch\)/);
  assert.match(css, /\.rules-toolbar>\.btn\{[^}]*width:auto/);
  assert.match(css, /\.logs-pagination>:last-child\{justify-self:end\}/);
});
